# Changelog

## 0.1.0

First release, on the same payload contract and fixtures as the web and Java Android SDKs.

- `onOtherInitialMessage`: the launch tap of another sender's push goes back to the app. iOS
  foreground presentation is left as the app set it.
- Draws OptiKPI pushes in the foreground and data-only pushes in the background: title, body,
  picture, banner and up to 3 action buttons (Android).
- Push styles, from the fields OptiKPI's push composer sends: timer (Android: live countdown,
  removed at the end), progress (Android: progress bar), carousel (arrows,
  dots, auto-flip) and banner overlay (Android).
  On iOS the timer's end time and a text progress bar go under the body.
- Routes taps and buttons (`appLinks`, `customActionRoutes`, `onOpen`), also the tap that
  launched the app, and taps on pushes the OS drew.
- `reportFields`: push data keys (such as `environment`) copied into each report's body, and kept
  with reports that wait for a resend.
- Reports impression and click once per push, keeps failed reports and sends them again.
- `requestPermission`, `getToken`, `logout` (deletes the FCM token) and `showTest`.
- Draws a push once when FCM delivers it twice, and draws nothing (and reports no impression) while notifications are off.
- Never opens a target that starts with `//` or uses an unsafe scheme such as `javascript:` or `intent:`.
- Acts only on OptiKPI's pushes (a tracking id or `optikpiKey`): `handleMessage` and
  `handleBackgroundMessage` return false for other messages, and taps on other notifications
  are passed to `onOtherNotificationResponse`.
- Takes over nothing unasked: the background handler is registered only with
  `registerBackgroundHandler: true`, and an app that initializes flutter_local_notifications
  itself passes `initializeLocalNotifications: false` and forwards responses to
  `handleNotificationResponse`.
- Opens a tap's target before its reports are sent; handles the launch tap once.
- Reads OptiKPI's field names: `notification_type` (`timer`, `progress_bar`), `timer_end_at`
  (epoch or ISO 8601), `dismiss_on_expire`, `progress_current`, `progress_max`. The earlier
  names still work.
- Kept reports hold only the tracking id, status and attempts. Image downloads stop once over
  5 MB. Notification ids are random, so two pushes at once never replace each other. Deep-link
  targets pass the same safety check as every other link. Drops the unused `firebase_core`
  dependency.
