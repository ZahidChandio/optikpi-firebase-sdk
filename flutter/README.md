# OptiKPI push SDK: Flutter

Draws OptiKPI pushes (text, picture, banner, up to 3 action buttons on Android, timer and
progress styles), opens their target on tap, and reports impression and click. Android and iOS.
Payload: [`../contract/push-payload.md`](../contract/push-payload.md). Flutter web isn't
supported: use the [web SDK](../js) there.

Package `optikpi_push`, Flutter 3.44 or later (Dart 3.12). Built on `firebase_messaging` and
`flutter_local_notifications`, so the app needs Firebase set up
([FlutterFire](https://firebase.google.com/docs/flutter/setup)).

## Add it

Pinned to a release tag `flutter-v{version}` (see [`CHANGELOG.md`](CHANGELOG.md)):

```yaml
dependencies:
  optikpi_push:
    git:
      url: https://github.com/gamingcrafts/optikpi-firebase-sdk.git
      path: flutter
      ref: flutter-v0.1.0
```

**Android** (minSdk 24): `flutter_local_notifications` 23 needs compileSdk 37 (Flutter's default
is 36) and core library desugaring in `android/app/build.gradle(.kts)`:

```kotlin
android {
  compileSdk = 37
  compileOptions { isCoreLibraryDesugaringEnabled = true }
}
dependencies { coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4") }
```

and, for the action buttons, this receiver inside `<application>` in
`android/app/src/main/AndroidManifest.xml`:

```xml
<receiver android:exported="false"
    android:name="com.dexterous.flutterlocalnotifications.ActionBroadcastReceiver" />
```

**iOS**: enable the Push Notifications capability and Background Modes → Remote notifications,
and upload your APNs key to Firebase. For pictures, the timer and progress lines and impression
reports on pushes iOS draws itself, add the
[Notification Service Extension](../ios-notification-service).

## Integrate

**1. At app start**, after Firebase:

```dart
Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  await Firebase.initializeApp(options: DefaultFirebaseOptions.currentPlatform);
  await OptikpiPush.init(
    trackUrl: 'https://your-site.example/api/push/track', // your server, step 5
    appLinks: {'deposit': '/wallet/deposit'},             // app://deposit button links
    customActionRoutes: {'wallet': '/wallet'},            // custom button actions
    onOpen: (target) => router.go(target),                // a path or an http(s) URL
    onNewToken: sendTokenToYourServer,
    androidIcon: '@drawable/ic_stat_notification',        // white on transparent
    registerBackgroundHandler: true,                      // see below
  );
  runApp(const MyApp());
}
```

Without `onOpen`, http(s) targets open in the browser and paths do nothing. A tap that launched
the app reaches `onOpen` after the first frame, so the router is ready.

**The SDK only acts on OptiKPI's pushes** (those with a tracking id or `optikpiKey`). Other
messages, and taps on other notifications, are left to the app. It takes over nothing of the
app's unless asked:

- **Background messages.** Firebase keeps one background handler per app. With
  `registerBackgroundHandler: true`, `init` registers the SDK's, which draws OptiKPI's data-only
  pushes and ignores the rest. If your app has its own, leave it false (the default) and call
  `OptikpiPush.handleBackgroundMessage(message)` from it; it returns false for messages that
  aren't OptiKPI's. Without either, data-only pushes aren't drawn in the background.

  ```dart
  @pragma('vm:entry-point')
  Future<void> onBackgroundMessage(RemoteMessage message) async {
    if (await OptikpiPush.handleBackgroundMessage(message)) return;
    // your own messages
  }
  ```

- **The launch tap.** Firebase hands out `getInitialMessage()` only once, and `init` reads it.
  When another sender's push launched the app, `init` passes it to `onOtherInitialMessage`.
- **iOS foreground presentation** stays as your app set it. Keep Firebase's default (no alert,
  sound or badge): the SDK draws foreground OptiKPI pushes itself, so iOS would show them twice.
- **Foreground messages.** `init` listens to `FirebaseMessaging.onMessage`, which allows many
  listeners; your own listener keeps working and can skip `OptikpiPush.isOptikpiPush(message.data)`.
- **flutter_local_notifications**, which keeps one tap callback per app. By default the SDK
  initializes it; taps on your app's own notifications go to `onOtherNotificationResponse`. If
  your app initializes the plugin itself, pass `initializeLocalNotifications: false` and forward
  responses (use the same `androidIcon` as your own initialization):

  ```dart
  await plugin.initialize(
    settings: settings,
    onDidReceiveNotificationResponse: (response) {
      if (OptikpiPush.handleNotificationResponse(response)) return;
      // your own notifications
    },
  );
  final launch = await plugin.getNotificationAppLaunchDetails();
  final response = launch?.notificationResponse;
  if (launch?.didNotificationLaunchApp == true && response != null) {
    OptikpiPush.handleNotificationResponse(response, isLaunch: true);
  }
  ```

On a tap, the SDK opens the target first and sends the impression and click alongside, so a
slow network never holds up the tap. The tap that launched the app is handled once, even if
`init` runs again.

**2. After login**, ask for permission, then send the token to your server:

```dart
if (await OptikpiPush.requestPermission()) {
  final token = await OptikpiPush.getToken();
  if (token != null) await sendTokenToYourServer(token);
}
```

**3. On logout**, delete the token, and have your server clear it:

```dart
await OptikpiPush.logout();
```

Firebase later makes a new token and passes it to `onNewToken`: send it to your server only
while a player is logged in.

**4. Your server** saves the token as the player's push token in the customer profile it sends
OptiKPI (and clears it on logout).

**5. Your server** serves `trackUrl`: it forwards the JSON body to OptiKPI's ingest URL with
`Authorization: Bearer <ingest token>`. The token stays on the server. `trackingHeaders` adds
headers your endpoint needs; `reportFields` copies push data keys (such as `environment`) into
the report's body, also when it's resent. Every report carries `x-sdk-version: optikpi_push-flutter/{version}`.
A report that fails (no network, server down) is kept and sent again after the next report that
gets through, or at the next `init`, so the endpoint may get the same report more than once;
OptiKPI counts it once.

## What draws what

| The push arrives… | Android | iOS |
|---|---|---|
| App in the foreground | The SDK draws it, with buttons and styles. | The SDK draws it (no buttons; style text under the body). |
| In the background, data-only | The SDK draws it. | The SDK draws it, if iOS wakes the app (not guaranteed). |
| In the background, with a `notification` block | Android draws it: no buttons or styles, impression reported on tap. | iOS draws it; the [extension](../ios-notification-service) adds the image and style text and reports the impression. |

So OptiKPI should send **data-only pushes to Android** (buttons, styles, impressions) and pushes
**with a `notification` block and `mutable-content` to iOS**.

On Android a carousel shows one image at a time with arrows and dots (`transition: auto` also
flips every 3 seconds), and a banner overlay draws the title and body over the banner. Both come
from the SDK's Android part, shared with the Java SDK ([android-rich](../android-rich)); rebuild
the app after adding or updating the SDK. The timer counts down in the header and the push
is removed at the end, unless `dismiss_on_expire` is `false`; a timer push that arrives after its
end isn't shown. Images over 5 MB are dropped as soon as the download passes that size.

## Debug and test

- `OptikpiPush.debug = true` logs pushes, taps and reports with the `[OptikpiPush]` prefix.
- `OptikpiPush.showTest(data)` draws a push from sample FCM data, without Firebase or OptiKPI,
  to check how it looks and where its tap and buttons go. Nothing is reported:

```dart
await OptikpiPush.showTest({
  'title': 'Welcome bonus',
  'body': 'Deposit today for 50 free spins',
  'bannerImageUrl': 'https://picsum.photos/720/360',
  'url': '/promotions',
  'notification_type': 'progress_bar',
  'progress_current': '60',
  'progress_max': '100',
  'buttons': '[{"label":"Deposit","action":{"type":"deeplink","value":"app://deposit"}}]',
});
```

## Build and test

```bash
flutter pub get
dart format --output=none --set-exit-if-changed lib test
flutter analyze
flutter test
```

The tests include the payload cases every push SDK shares
([`../contract/fixtures/payload-cases.json`](../contract/fixtures/payload-cases.json)).
