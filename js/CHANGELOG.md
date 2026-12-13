# Changelog

## 0.1.0

First web release, on Firebase Cloud Messaging. Replaces the earlier VAPID SDK (`optikpi-push-sdk.js`).
- Draws background and foreground pushes the same way, with action buttons (up to the browser's `Notification.maxActions`) and banner image. A carousel shows its first image.
- Opens a tap's or button's target in an open tab with the site's router (`listenForNotificationClicks`), else in a new tab.
- Reports impression and click to the operator's `trackUrl`, once per push and status, retrying twice and then keeping the report in IndexedDB until the next push, tap or worker start.
- `logoutOptikpiPush()` ends the browser's push subscription on logout.
- `showTestPush(payload)` draws a sample push without Firebase or OptiKPI; nothing is reported.
- `debug: true` in `OptikpiPushSW.init` logs with the `[OptikpiPush]` prefix.
- Sends `x-sdk-version: optikpi_push-web/0.1.0` to a same-origin `trackUrl`.
- Tests run the shared payload cases in `contract/fixtures/payload-cases.json`.
- Published from `gamingcrafts/optikpi-firebase-sdk` (`js/`, tag `js-v0.1.0`).
