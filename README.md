# OptiKPI Push SDK

Client SDKs that show OptiKPI push notifications, sent through Firebase Cloud Messaging, and
report impression and click back to OptiKPI. Every SDK reads the same payload, so a push looks and
behaves the same everywhere.

## Platforms

| Platform | Folder | Status | Release tag |
|---|---|---|---|
| Web (JS) | [`js/`](js/) | Available | `js-v0.1.0` |
| Java Android | [`java-android/`](java-android/) | Available | `java-android-v0.1.0` |
| Flutter (Android, iOS) | `flutter/` | Planned | |
| React Native | `react-native/` | Planned | |

## What's in the repo

| Path | |
|---|---|
| [`contract/push-payload.md`](contract/push-payload.md) | The FCM payload, button actions and tracking call every SDK follows. |
| [`contract/fixtures/payload-cases.json`](contract/fixtures/payload-cases.json) | Shared test data: how every SDK must read buttons, tap targets, tracking ids and carousels. Each SDK's tests run it. |
| [`js/`](js/) | The web SDK and its integration guide. |
| [`java-android/`](java-android/) | The Java Android library (`com.optikpi.push`) and its guide. |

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

### Your server

For every platform, your server stores the player's push token in the customer profile it sends
OptiKPI (clearing it on logout), and serves `trackUrl`, forwarding each report to OptiKPI's ingest
URL with your ingest token. See [`contract/push-payload.md`](contract/push-payload.md#tracking).

## Releases

Each SDK is versioned and tagged on its own, as `{platform}-v{version}`: `js-v0.1.0`,
`java-android-v0.1.0`, later `flutter-v…`. Apps pin the tag. Every SDK has its own `CHANGELOG.md`
in its folder.

A release means: bump the version (`js/package.json`, plus the `SDK_VERSION` / `OPTIKPI_PUSH_VERSION`
constants in both `js/` scripts; `OptikpiPush.VERSION` for Java Android), add the `CHANGELOG.md`
entry, merge, then tag the merge commit. The tests check the version matches the changelog. Nothing
is published to npm or Maven Central: apps take the files (web) or the module (Android) from the
tag.

A change to `contract/` affects every SDK. Make it backward compatible (new optional fields, new
button types), and update the fixtures with it.

The earlier VAPID SDK (`optikpi-push-sdk.js`, `push.optikpi.com`) is replaced by this one. It is in
the git history before this version.

## License

MIT, see [`LICENSE`](LICENSE).
