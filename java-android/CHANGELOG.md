# Changelog

## 0.1.0

First Java Android release.
- Draws OptiKPI pushes from FCM: title, body, picture (large icon), banner, and up to 3 action buttons. A carousel shows its first image as the banner. Timer, progress-bar and banner-overlay pushes are drawn as plain pushes.
- Opens a tap's or button's target through the app's `onOpen` listener (paths) or the browser (http(s) URLs), with `appLinks` and `customActionRoutes` for button actions.
- Reports impression and click to the app's `trackUrl`, once per push and status. A failed report is kept and sent again with the next report or at the next `init`.
- `OptikpiPush.logout(callback)` deletes the FCM token.
- `OptikpiPush.showTest(context, data)` draws a sample push without Firebase or OptiKPI; nothing is reported.
- `OptikpiPush.setDebug(true)` logs with the `OptikpiPush` tag.
- Sends `x-sdk-version: optikpi_push-java-android/0.1.0` with every report.
- Tests run the shared payload cases in `contract/fixtures/payload-cases.json`.
- Published from `gamingcrafts/optikpi-firebase-sdk` (`java-android/`, tag `java-android-v0.1.0`). Package `com.optikpi.push`, minSdk 24.
