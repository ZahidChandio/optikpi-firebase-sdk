# Changelog

## 0.1.0

First Java Android release.
- Draws OptiKPI pushes from FCM: title, body, picture (large icon), banner, and up to 3 action buttons. Push styles, from the fields OptiKPI's push composer sends: timer (live countdown, removed at the end), progress bar, carousel (arrows, dots, auto-flip) and banner overlay.
- Opens a tap's or button's target through the app's `onOpen` listener (paths) or the browser (http(s) URLs), with `appLinks` and `customActionRoutes` for button actions.
- `Config.Builder.reportFields(keys)`: push data keys (such as `environment`) copied into each report's body, and kept with reports that wait for a resend.
- Reports impression and click to the app's `trackUrl`, once per push and status. A failed report is kept and sent again after the next report that gets through, or at the next `init`.
- `OptikpiPush.logout(callback)` deletes the FCM token.
- `OptikpiPush.showTest(context, data)` draws a sample push without Firebase or OptiKPI; nothing is reported.
- `OptikpiPush.setDebug(true)` logs with the `OptikpiPush` tag.
- Sends `x-sdk-version: optikpi_push-java-android/0.1.0` with every report.
- Tests run the shared payload cases in `contract/fixtures/payload-cases.json`.
- Published from `gamingcrafts/optikpi-firebase-sdk` (`java-android/`, tag `java-android-v0.1.0`). Package `com.optikpi.push`, minSdk 24.
- Draws a push once when FCM delivers it twice, and draws nothing (and reports no impression) while notifications are off.
- Never opens a target that starts with `//` or uses an unsafe scheme such as `javascript:` or `intent:`.
