# OptiKPI Push SDK

Client SDKs that show OptiKPI push notifications, sent through Firebase Cloud Messaging, and
report impression and click back to OptiKPI. Every SDK reads the same payload, so a push looks and
behaves the same everywhere.

| Platform | Folder | Status |
|---|---|---|
| Web (JS) | [`js/`](js/) | Available (0.1.0) |
| Flutter | `flutter/` | Planned |
| Java Android | [`java-android/`](java-android/) | Available (0.1.0) |

| Path | |
|---|---|
| [`contract/push-payload.md`](contract/push-payload.md) | The FCM payload, button actions and tracking call every SDK follows. |
| [`js/`](js/) | The web SDK and its integration guide. |
| [`java-android/`](java-android/) | The Java Android library (`com.optikpi.push`) and its guide. |

The earlier VAPID SDK (`optikpi-push-sdk.js`, `push.optikpi.com`) is replaced by this one. It is
in the git history before this version.
