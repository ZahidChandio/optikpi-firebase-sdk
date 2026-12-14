# Changelog

## 0.1.0

First release, on the same payload contract and fixtures as the web, Java Android and Flutter
SDKs. Built on React Native Firebase messaging and Notifee.

- `onOtherInitialNotification` / `onOtherInitialMessage` in `start`: a launch by the app's own
  notification or another sender's push goes back to the app.
- Draws OptiKPI pushes in the foreground and data-only pushes in the background: title, body,
  picture, banner and up to 3 action buttons (Android).
- Push styles, from the fields OptiKPI's push composer sends: timer (Android: live countdown,
  removed at the end), progress (Android: progress bar), carousel (arrows,
  dots, auto-flip) and banner overlay (Android, from a small autolinked native module). On iOS the timer's end time and a text progress bar go under the body.
- Routes taps and buttons (`appLinks`, `customActionRoutes`, `onOpen`), also the tap that
  launched the app, and taps on pushes the OS drew.
- `reportFields`: push data keys (such as `environment`) copied into each report's body, and kept
  with reports that wait for a resend.
- Reports impression and click once per push, keeps failed reports and sends them again.
- Draws a push once when FCM delivers it twice, and draws nothing (and reports no impression) while notifications are off.
- Never opens a target that starts with `//` or uses an unsafe scheme such as `javascript:` or `intent:`.
- Acts only on OptiKPI's pushes (a tracking id or `optikpiKey`): `handleMessage`,
  `handleBackgroundMessage` and `handleBackgroundEvent` resolve to false for anything else.
- Registers its background handlers only with `registerBackgroundHandlers: true`.
- Opens a tap's target before its reports are sent. A `start` that fails stops its listeners.
- Reads OptiKPI's field names: `notification_type` (`timer`, `progress_bar`), `timer_end_at`
  (epoch or ISO 8601), `dismiss_on_expire`, `progress_current`, `progress_max`. The earlier
  names still work.
- Kept reports hold only the tracking id, status and attempts. Storage is read in batches
  (`multiGet`). Deep-link targets pass the same safety check as every other link. Peer
  dependencies have upper bounds.
