# Changelog

## 0.1.0

First release, on the same payload contract and fixtures as the web and Java Android SDKs.

- Draws OptiKPI pushes in the foreground and data-only pushes in the background: title, body,
  picture, banner and up to 3 action buttons (Android).
- Push styles (field names proposed, for OptiKPI to confirm): timer (Android: live countdown,
  removed at the end), progress (Android: progress bar), carousel and banner overlay (the banner).
  On iOS the timer label and a text progress bar go under the body.
- Routes taps and buttons (`appLinks`, `customActionRoutes`, `onOpen`), also the tap that
  launched the app, and taps on pushes the OS drew.
- Reports impression and click once per push, keeps failed reports and sends them again.
- `requestPermission`, `getToken`, `logout` (deletes the FCM token) and `showTest`.
- Draws a push once when FCM delivers it twice, and draws nothing (and reports no impression) while notifications are off.
- Never opens a target that starts with `//` or uses an unsafe scheme such as `javascript:` or `intent:`.
