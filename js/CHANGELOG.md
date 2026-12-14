# Changelog

## 0.1.0

First web release, on Firebase Cloud Messaging. Replaces the old web push SDK (`optikpi-push-sdk.js`).
- Draws background and foreground pushes the same way, with action buttons (up to the browser's `Notification.maxActions`) and banner image. A carousel shows its first image. Timer and progress pushes add a text line under the body, from the fields OptiKPI's push composer sends.
- Opens a tap's or button's target in an open tab with the site's router (`listenForNotificationClicks`), else in a new tab.
- Reports impression and click to the operator's `trackUrl`, once per push and status, retrying twice and then keeping the report in IndexedDB; kept reports are sent with the next report, stopping at the first that fails.
- `logoutOptikpiPush()` ends the browser's push subscription on logout.
- `showTestPush(payload)` draws a sample push without Firebase or OptiKPI; nothing is reported.
- `debug: true` in `OptikpiPushSW.init` logs with the `[OptikpiPush]` prefix.
- Sends `x-sdk-version: optikpi_push-web/0.1.0` to a same-origin `trackUrl`.
- Tests run the shared payload cases in `contract/fixtures/payload-cases.json`.
- Published from `gamingcrafts/optikpi-firebase-sdk` (`js/`, tag `js-v0.1.0`).
- Opens only http(s) pages from a push; a target with another scheme opens `defaultPath`.
- Acts only on OptiKPI's pushes (a tracking id or `optikpiKey`): the page forwards only those to
  the service worker, which draws and tracks only those.
- Reads OptiKPI's field names: `notification_type` (`timer`, `progress_bar`), `timer_end_at`
  (epoch or ISO 8601), `progress_current`, `progress_max`. The earlier names still work.
