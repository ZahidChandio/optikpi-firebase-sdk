# OptiKPI push payload

What OptiKPI sends through Firebase Cloud Messaging (FCM), and what every OptiKPI push SDK
(web, Java Android, Flutter, React Native and the iOS extension) reads. FCM `data` values are always **strings**:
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

A target the SDKs never open, from a tap or a button, is skipped (a tap then tries the next
field): one starting with `//` or `\`, or with the scheme `javascript`, `data`, `vbscript`,
`file`, `blob`, `about`, `intent` or `content`. On the web only an http(s) page opens; any other
scheme opens `defaultPath`.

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

## Push styles

> **Proposed field names.** OptiKPI's sender doesn't define these fields yet. The SDKs read them
> as written here; OptiKPI's push composer has to send the same names before these styles reach
> players. Until then every push is drawn as a plain push, as before.

| Field | Meaning |
|---|---|
| `style` | `timer`, `progress`, `carousel` or `bannerOverlay` (any letter case). Absent or unknown: `carousel` when `carousel` has 2 or more images, else a plain push. |
| `timerEndsAt` | When the offer ends: epoch milliseconds, or epoch seconds (fewer than 12 digits). Digits only, at most 13. |
| `timerLabel` | Optional text with `{time}`, e.g. `Ends at {time}`. `{time}` becomes the end's local clock time. Added under the body where the platform can't show a live countdown. |
| `progressValue`, `progressMax` | Numbers; `progressMax` defaults to 100. The value is clamped to `0…progressMax`. |
| `carousel` | As above, plus an optional `intervalMs` (default 3000, kept within 1000…10000). |

What each style needs, and what it becomes when that's missing:

| `style` | Needs | Missing → |
|---|---|---|
| `timer` | a valid `timerEndsAt` | plain push |
| `progress` | a numeric `progressValue` and a `progressMax` above 0 | plain push |
| `carousel` | 2 or more http(s) images (the first 5 are used) | plain push; the first image is the banner, as before |
| `bannerOverlay` | a banner (`bannerImageUrl`, else the first carousel image) | plain push |

A timer push that arrives after `timerEndsAt` isn't shown, and no impression is sent.

How each platform draws them:

| Style | Android (Java, Flutter, React Native) | Web | iOS (Flutter, React Native) |
|---|---|---|---|
| `timer` | Live countdown in the header; the notification is removed at the end. | `timerLabel` under the body; notification `timestamp` set to the end. | `timerLabel` under the body. |
| `progress` | Progress bar. | A text bar under the body, e.g. `▰▰▰▰▰▰▱▱▱▱ 60%`. | The same text bar. |
| `carousel` | Java: the images flip in the expanded notification. Flutter and React Native: the first image as the banner. | The first image as the banner. | The first image as the attachment. |
| `bannerOverlay` | Java: title and body drawn over the banner. Flutter and React Native: banner with the text above it. | Banner with the text above it. | The banner as the attachment. |

The text bar is 10 cells: `round(value / max × 10)` filled (`▰`), the rest empty (`▱`), then the
percentage, rounded.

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

The SDKs add `x-sdk-version: optikpi_push-{platform}/{version}`, with platform `web`,
`java-android`, `flutter`, `react-native` or `ios-extension`. The web SDK adds it only when
`trackUrl` is on the site's own origin, because a custom header on a cross-origin request must be
allowed by the endpoint's CORS response. A report that fails is kept and sent again later: the apps send
kept reports after the next report that gets through, the web SDK with the next report, and all
stop at the first kept report that fails, so a down endpoint isn't hit with every kept report at
once. The endpoint may get the same report more than once.

`trackUrl` is the **operator's** server, which forwards the body to OptiKPI's ingest URL with its
ingest token (`Authorization: Bearer …`). The token must stay server-side, so the SDK never calls
OptiKPI directly. OptiKPI counts each `trackingId` + `status` once, so retries are safe.

## Shared test data

[`fixtures/payload-cases.json`](fixtures/payload-cases.json) has the cases every SDK's tests run:
buttons, button targets, tap target, whether a tap counts as a click, tracking id, carousel
image and push style. A change to this contract updates them too.
