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
| `optikpiKey` | Sent by OptiKPI's provider on every push. |

**Only OptiKPI pushes.** The SDKs draw, track and route the taps of a push only when it carries a
tracking ID or `optikpiKey`. Any other push (the operator's own backend, another CRM) is left to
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

Timer and progress pushes use the names OptiKPI's composer and Firebase provider already send.
The carousel and banner overlay use `style`: the provider doesn't send them (nor `buttons`,
`bannerImageUrl` or `url`) yet, so those have nothing to show until it does.

| Field | Meaning |
|---|---|
| `notification_type` | `timer` or `progress_bar` (any letter case). Anything else: `style` decides. |
| `style` | `timer`, `progress`, `carousel` or `bannerOverlay` (any letter case). Absent or unknown: `carousel` when `carousel` has 2 or more images, else a plain push. |
| `timer_end_at` (or `timerEndsAt`) | When the offer ends: epoch milliseconds, epoch seconds (fewer than 12 digits; digits only, at most 13), or an ISO 8601 time with `Z` or an offset, e.g. `2026-01-01T05:00:00+05:00`. |
| `dismiss_on_expire` | `false` or `0` keeps a timer push up after its end on Android; anything else (or absent) removes it. |
| `timerLabel` | Optional text with `{time}`, e.g. `Ends at {time}`. `{time}` becomes the end's local clock time. Added under the body where the platform can't show a live countdown. |
| `progress_current`, `progress_max` (or `progressValue`, `progressMax`) | Numbers; the max defaults to 100. The value is clamped to `0…max`. |
| `carousel` | As above, plus an optional `intervalMs` (default 3000, kept within 1000…10000). |

`timer_format` and `progress_direction` are read by the casino app but not yet by the SDKs: what
their values mean is for OptiKPI to confirm against `RichPushPayloadParser.kt`.

What each style needs, and what it becomes when that's missing:

| Style | Needs | Missing → |
|---|---|---|
| timer | a valid `timer_end_at` | plain push |
| progress | a numeric `progress_current` and a max above 0 | plain push |
| `carousel` | 2 or more http(s) images (the first 5 are used) | plain push; the first image is the banner, as before |
| `bannerOverlay` | a banner (`bannerImageUrl`, else the first carousel image) | plain push |

A timer push that arrives after its end isn't shown, and no impression is sent.

How each platform draws them:

| Style | Android (Java, Flutter, React Native) | Web | iOS (Flutter, React Native) |
|---|---|---|---|
| timer | Live countdown in the header; the notification is removed at the end (unless `dismiss_on_expire` is `false`). | `timerLabel` under the body; notification `timestamp` set to the end. | `timerLabel` under the body. |
| progress | Progress bar. | A text bar under the body, e.g. `▰▰▰▰▰▰▱▱▱▱ 60%`. | The same text bar. |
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
buttons, button targets, tap target, whether a tap counts as a click, tracking id, whether a
push is OptiKPI's, carousel image and push style. A change to this contract updates them too.
