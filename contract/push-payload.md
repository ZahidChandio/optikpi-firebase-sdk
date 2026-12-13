# OptiKPI push payload

What OptiKPI sends through Firebase Cloud Messaging (FCM), and what every OptiKPI push SDK
(web and Java Android; Flutter to follow) reads. FCM `data` values are always **strings**:
arrays and objects arrive JSON-encoded.

## Message shape

- **Normal push**: a `notification` block (`title`, `body`, `image`) plus `data`. In the background
  the browser or Android draws it itself, so it can't have action buttons.
- **Data-only push**: no `notification` block; `title` and `body` are in `data`. OptiKPI sends this
  when the push needs custom drawing (action buttons, carousel), so the SDK draws it.

## `data` fields

| Field | Meaning |
|---|---|
| `title`, `body` | Text, on data-only pushes. Android also reads `message` (before `body`). |
| `supplemental` | Android: an extra line under the body, except on `type: betting` pushes (there it's a page path). |
| `imageUrl` (or `image`) | The push's picture, shown as the notification **icon**. |
| `bannerImageUrl` | The large banner image (Chrome/Edge show it expanded; Safari ignores it). |
| `carousel` | JSON string `{"transition": …, "images": ["https://…", …]}`. Web shows the first http(s) image. |
| `buttons` | JSON string, array of buttons (below). Browsers show at most `Notification.maxActions` (often 2; Safari 0). |
| `url` | Where a tap goes. A path on the operator's site or an http(s) URL. |
| `clickLink` | OptiKPI's campaign redirect link (data-only pushes). It records the click itself. |
| `ctaLink` | Older name of `clickLink` (Android). |
| `analyticsLabel` (or `analytics_label`, `trackingId`; Android also `notification_id`) | The tracking ID sent with impression and click. |

`fcmOptions.link` (web) is the same campaign redirect as `clickLink`, on normal pushes.

**Tap target**, first one present: `data.url`, `data.click_action`, `fcmOptions.link` (web),
`data.clickLink`, `data.ctaLink` (Android). Web then tries the first URL in the body, else its
`defaultPath`, and fixes sender typos like `https//host`; Android just opens the app.

## Buttons

```json
[
  { "label": "Deposit", "action": { "type": "deeplink", "value": "app://deposit" } },
  { "label": "Open", "action": { "type": "url", "value": "https://example.com" } },
  { "label": "Later", "action": { "type": "dismiss" } },
  { "label": "Wallet", "action": { "type": "custom", "customData": [{ "key": "type", "value": "wallet" }] } }
]
```

Same action contract as in-app pop-up buttons. Entries without a label or with an unknown `type`
are dropped. Android shows at most 3.

| `type` | Target |
|---|---|
| `deeplink` | A `/path`, an http(s) URL, or `app://<name>` mapped through the operator's `appLinks`. |
| `url` | An http(s) URL; anything else does nothing. |
| `custom` | `customData.type` mapped through the operator's `customActionRoutes`; `openHtmlLink` opens the http(s) URL in `customData.supplemental`. |
| `dismiss` | Only closes. Not a click. |

## Tracking

The SDK reports each push once per status:

```
POST <trackUrl>
{ "trackingId": "<analyticsLabel>", "status": "impression" | "click", "platform": "web" | "android" | "ios" }
```

- **impression**: when the push is shown.
- **click**: on a tap or a non-dismiss button, **except** when the tap opens the campaign redirect
  link (`clickLink`, `ctaLink`, `fcmOptions.link`): OptiKPI already counted that click. A button
  other than `dismiss` always counts as a click.
- Android also sends the impression when a push it didn't draw (Android drew it in the
  background) is tapped.

The SDKs add `x-sdk-version: optikpi_push-{platform}/{version}` (web: only when `trackUrl` is on
the site's own origin, so no CORS preflight is needed). A report that fails is sent again later,
so the endpoint may get the same report more than once.

`trackUrl` is the **operator's** server, which forwards the body to OptiKPI's ingest URL with its
ingest token (`Authorization: Bearer …`). The token must stay server-side, so the SDK never calls
OptiKPI directly. OptiKPI counts each `trackingId` + `status` once, so retries are safe.

## Shared test data

[`fixtures/payload-cases.json`](fixtures/payload-cases.json) has the cases every SDK's tests run:
buttons, button targets, tap target, whether a tap counts as a click, tracking id and carousel
image. A change to this contract updates them too.
