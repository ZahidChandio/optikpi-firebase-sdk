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
| `optikpiKey` | Sent by OptiKPI's provider on every push (blank on a Library "Send test"). |

**Only OptiKPI pushes.** The SDKs draw, track and route the taps of a push only when it carries a
tracking ID or an `optikpiKey` field (even a blank one: send tests have no tracking ID). Any other push (the operator's own backend, another CRM) is left to
the app, so it isn't drawn twice.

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

The fields OptiKPI's push composer sends (`optikpi_app_next`, `firebasePushNotification.utils.ts`).
A push without them is drawn as a plain push.

| Field | Meaning |
|---|---|
| `notification_type` | `timer` or `progress_bar` (any letter case). Absent or anything else: the picture styles below. |
| `timer_end_at` | When the offer ends: epoch milliseconds, epoch seconds (fewer than 12 digits; digits only, at most 13), or an ISO 8601 time with `Z` or an offset, e.g. `2026-01-01T05:00:00+05:00`. |
| `dismiss_on_expire` | `true`, `1` or `yes` (any case) removes the timer push at its end; anything else keeps it. Default `true`. |
| `timer_format` | `ss`, `mm:ss`, `HH:mm:ss` or `dd:HH:mm:ss`. Not read: see *Not drawn yet*. |
| `progress_current`, `progress_max` | Numbers. `progress_max` defaults to 100 and is at least 1; `progress_current` defaults to 0 and is clamped to `0…progress_max`. |
| `progress_direction` | `increment`, `decrement`, `static` or `indeterminate` (any case); anything else is `static`. |
| `carousel` | JSON string `{"transition": "auto" \| "manual", "images": ["https://…", …]}`. |
| `bannerTextOverlay` | `true`, `1` or `yes` (any case): title and body drawn over the banner. |
| `bannerTextPosition` | `top`, `center` or `bottom` (any case); anything else is `bottom`. |

Which style a push gets, first match:

| Style | When |
|---|---|
| `timer` | `notification_type: timer` and a valid `timer_end_at` (without one: plain push) |
| `progress` | `notification_type: progress_bar` |
| `carousel` | 2 or more http(s) carousel images (the first 5 are used) |
| `bannerOverlay` | `bannerTextOverlay` on, and a banner (`bannerImageUrl`, else the first carousel image) |
| `plain` | anything else; a one-image carousel shows that image as the banner, as before |

A timer push that arrives after `timer_end_at` isn't shown, and no impression is sent, unless
`dismiss_on_expire` is off.

How each platform draws them:

| Style | Android (Java, Flutter, React Native) | Web | iOS (Flutter, React Native) |
|---|---|---|---|
| `timer` | Live countdown in the header; removed at the end when `dismiss_on_expire`. | `⏱` and the end's local time under the body; notification `timestamp` set to the end. | The same `⏱` line. |
| `progress` | Progress bar; `indeterminate` is a moving bar. | A text bar under the body, e.g. `▰▰▰▰▰▰▱▱▱▱ 60%` (none for `indeterminate`). | The same text bar. |
| `carousel` | Java: the images flip in the expanded notification. Flutter and React Native: the first image as the banner. | The first image as the banner. | The first image as the attachment. |
| `bannerOverlay` | Java: title and body drawn over the banner at `bannerTextPosition`. Flutter and React Native: banner with the text above it. | Banner with the text above it. | The banner as the attachment. |

The text bar is 10 cells: `round(value / max × 10)` filled (`▰`), the rest empty (`▱`), then the
percentage, rounded.

**Not drawn yet** (the OptiKPI casino app's own Android code does these; the SDKs read the fields
where noted, so a later version can add them):
- `timer_format`: Android shows the system countdown (`m:ss`, `h:mm:ss`) whatever the format.
- `progress_direction` `increment` / `decrement`: the bar stays at `progress_current`; it doesn't
  step through `update_thresholds` over time.
- `carousel.transition: manual`: Java flips the images on its own too; there are no arrows.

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
buttons, button targets, tap target, whether a tap counts as a click, tracking id, whether a
push is OptiKPI's, carousel image and push style. A change to this contract updates them too.
