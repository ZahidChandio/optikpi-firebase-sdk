# OptiKPI Push SDK

Client SDKs that show OptiKPI push notifications, sent through Firebase Cloud Messaging, and
report impression and click back to OptiKPI. Every SDK reads the same payload, so a push looks and
behaves the same everywhere.

## Platforms

| Platform | Folder | Status | Release tag |
|---|---|---|---|
| Web (JS) | [`js/`](js/) | Available | `js-v0.1.0` |
| Java Android | [`java-android/`](java-android/) | Available | `java-android-v0.1.0` |
| Flutter (Android, iOS) | [`flutter/`](flutter/) | Available | `flutter-v0.1.0` |
| React Native (Android, iOS) | [`react-native/`](react-native/) | Available | `react-native-v0.1.0` |
| iOS Notification Service Extension | [`ios-notification-service/`](ios-notification-service/) | Available, for Flutter and React Native apps | |

## What's in the repo

| Path | |
|---|---|
| [`contract/push-payload.md`](contract/push-payload.md) | The FCM payload, button actions and tracking call every SDK follows. |
| [`contract/fixtures/payload-cases.json`](contract/fixtures/payload-cases.json) | Shared test data: how every SDK must read buttons, tap targets, tracking ids, carousels and push styles. Each SDK's tests run it. |
| [`js/`](js/) | The web SDK and its integration guide. |
| [`java-android/`](java-android/) | The Java Android library (`com.optikpi.push`) and its guide. |
| [`flutter/`](flutter/) | The Flutter package (`optikpi_push`) and its guide. |
| [`react-native/`](react-native/) | The React Native package and its guide. |
| [`android-rich/`](android-rich/) | Carousel and banner-overlay drawing on Android, compiled into the Java, Flutter and React Native SDKs. |
| [`ios-notification-service/`](ios-notification-service/) | A Notification Service Extension for iOS apps: pictures, style text and impressions on pushes iOS draws. |
| [`CONTEXT.md`](CONTEXT.md) | Why this repo exists, where push already runs, and the known limits. Read first. |

## Quick start

### Web

Copy `js/optikpi-push.js` and `js/optikpi-push-sw.js` from the release tag into your site, then:

```js
// /firebase-messaging-sw.js
importScripts("/optikpi-push-sw.js");
OptikpiPushSW.init({ firebaseConfig, trackUrl: "/api/push/track" });
```

```js
import { initOptikpiPush, listenForNotificationClicks, logoutOptikpiPush } from "./optikpi-push.js";

listenForNotificationClicks((url) => router.push(url));        // every page load
const token = await initOptikpiPush({ firebaseConfig, vapidKey }); // after login: send to your server
await logoutOptikpiPush();                                       // on logout
```

All steps and options are in [`js/README.md`](js/README.md).

### Java Android

Include the Gradle module under `java-android/library`, pinned to the release tag (for example as a
git submodule), then:

```java
OptikpiPush.init(this, new OptikpiPush.Config.Builder()
    .trackUrl("https://your-site.example/api/push/track")
    .onOpen((activity, target) -> router.open(activity, target))
    .build());                                                   // Application.onCreate

OptikpiPush.getToken(token -> sendTokenToYourServer(token));     // after login
OptikpiPush.logout(null);                                        // on logout
```

All steps and options are in [`java-android/README.md`](java-android/README.md).

### Flutter and React Native

```dart
await OptikpiPush.init(trackUrl: 'https://your-site.example/api/push/track',
    onOpen: (target) => router.go(target));                     // after Firebase.initializeApp
final token = await OptikpiPush.getToken();                      // after login
await OptikpiPush.logout();                                      // on logout
```

React Native is the same shape: `OptikpiPush.configure(...)` in `index.js`, `OptikpiPush.start({ onOpen })`
once navigation is ready. See [`flutter/README.md`](flutter/README.md) and
[`react-native/README.md`](react-native/README.md); iOS apps also add the
[Notification Service Extension](ios-notification-service/).

### Your server

For every platform, your server stores the player's push token in the customer profile it sends
OptiKPI (clearing it on logout), and serves `trackUrl`, forwarding each report to OptiKPI's ingest
URL with your ingest token. See [`contract/push-payload.md`](contract/push-payload.md#tracking).

## Releases

Each SDK is versioned and tagged on its own, as `{platform}-v{version}`: `js-v0.1.0`,
`java-android-v0.1.0`, `flutter-v0.1.0`, `react-native-v0.1.0`. Apps pin the tag. Every SDK has its own `CHANGELOG.md`
in its folder.

A release means: bump the version (`js/package.json`, plus the `SDK_VERSION` / `OPTIKPI_PUSH_VERSION`
constants in both `js/` scripts; `OptikpiPush.VERSION` for Java Android; `pubspec.yaml` and
`lib/src/version.dart` for Flutter; `package.json` and `src/version.js` for React Native), add the
`CHANGELOG.md` entry, merge, then tag the merge commit. The tests check the version matches the
changelog. Nothing is published to npm, pub.dev or Maven Central: apps take the files or the
package folder from the tag.

A change to `contract/` affects every SDK. Make it backward compatible (new optional fields, new
button types), and update the fixtures with it.

The old web push SDK (`optikpi-push-sdk.js`, which sent subscriptions to `push.optikpi.com`) is
replaced by this one. It is in the git history before this version.

## License

MIT, see [`LICENSE`](LICENSE).
