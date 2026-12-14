# OptiKPI push SDK: React Native

Draws OptiKPI pushes (text, picture, banner, up to 3 action buttons on Android, timer and
progress styles), opens their target on tap, and reports impression and click. Android and iOS.
Payload: [`../contract/push-payload.md`](../contract/push-payload.md).

Package `@optikpi/push-react-native`, plain JavaScript with TypeScript types. It works with the
app's own copies of these (peer dependencies):

| Package | Version | For |
|---|---|---|
| `@react-native-firebase/app`, `@react-native-firebase/messaging` | 22 or later (built on 27) | FCM token and messages |
| `@notifee/react-native` | 9.1.8 or later | Drawing the push, buttons, taps |
| `@react-native-async-storage/async-storage` | 2 or later | Remembering reports across restarts |

Notifee's last release is 9.1.8 (December 2024). It works with current React Native, but check
its issues before a React Native upgrade.

## Add it

The SDK isn't on npm, and npm can't install a folder of a git repository. From a release tag,
`react-native-v{version}` (see [`CHANGELOG.md`](CHANGELOG.md)), copy the `react-native` folder
into the app, for example as `vendor/optikpi-push`, and the repo's `android-rich` folder into it
(the carousel and banner overlay on Android, shared with the Java SDK), then:

```bash
cp -R optikpi-firebase-sdk/react-native vendor/optikpi-push
cp -R optikpi-firebase-sdk/android-rich vendor/optikpi-push/android-rich
npm install ./vendor/optikpi-push
npm install @react-native-firebase/app @react-native-firebase/messaging @notifee/react-native @react-native-async-storage/async-storage
```

To update, replace both folders with the ones from the newer tag. Without `android-rich` the
Android build stops with "android-rich not found". (Installing straight from git, for example
with pnpm's `path:/react-native`, leaves `android-rich` out, so it doesn't work.)

Set up React Native Firebase first ([rnfirebase.io](https://rnfirebase.io)).

**Android** (minSdk 24): add a small notification icon (a white, transparent drawable) and pass
its name as `androidSmallIcon`; the default `ic_launcher` shows as a grey square on most phones.

**iOS**: enable the Push Notifications capability and Background Modes → Remote notifications,
and upload your APNs key to Firebase. Leave `messaging_ios_foreground_presentation_options` out
of `firebase.json`: the SDK draws foreground pushes itself, and iOS would show them twice. For
pictures, the timer and progress lines and impression reports on pushes iOS draws itself, add the
[Notification Service Extension](../ios-notification-service).

## Integrate

At the top of `index.js`, before `AppRegistry.registerComponent`, because a push can arrive in
the background with no screen mounted:

```js
import { OptikpiPush } from "@optikpi/push-react-native";

OptikpiPush.configure({
  trackUrl: "https://api.example.com/push/track", // your endpoint that forwards to OptiKPI
  appLinks: { deposit: "/wallet/deposit" },        // deeplink button value "app://deposit"
  customActionRoutes: { wallet: "/wallet" },       // button action { type: "custom" }
  trackingHeaders: { "x-api-key": "…" },
  reportFields: ["environment"],                   // push data keys sent with each report
  androidSmallIcon: "ic_notification",
  registerBackgroundHandlers: true,                // see below
});
```

Once navigation is ready, start it and ask for permission at a moment that suits your app:

```js
useEffect(() => {
  const started = OptikpiPush.start({
    onOpen: (target) => navigate(target),       // "/wallet" or a web URL
    onNewToken: (token) => api.saveFcmToken(token),
    // The launch tap is handed out once and start() reads it; your own goes back to you:
    onOtherInitialNotification: (initial) => handleMyLaunch(initial), // Notifee's
    onOtherInitialMessage: (message) => handleMyLaunch(message),      // Firebase's
  });
  return () => { started.then((stop) => stop()); };
}, []);

// e.g. after login
if (await OptikpiPush.requestPermission()) {
  const token = await OptikpiPush.getToken();
  if (token) await api.saveFcmToken(token);
}

// on logout
await OptikpiPush.logout();
```

Taps that arrive before `start`, such as the tap that launched the app, wait and open once
`start` has run and the app is in the foreground. Without `onOpen`, web URLs open in the browser
and app paths are logged.

**The SDK only acts on OptiKPI's pushes** (those with a tracking id or `optikpiKey`); other
messages and notifications are left to the app. A tap opens its target first, and the impression
and click are sent alongside, so a slow network never holds up the tap.

It takes over nothing of the app's unless asked. FCM and Notifee keep one background handler
each per app. With `registerBackgroundHandlers: true`, `configure` registers the SDK's (they
ignore everything that isn't OptiKPI's). If the app has its own, leave it false (the default)
and call the SDK from them; each resolves to false for what isn't OptiKPI's:

```js
setBackgroundMessageHandler(getMessaging(), async (message) => {
  if (await OptikpiPush.handleBackgroundMessage(message)) return;
  // your own messages
});
notifee.onBackgroundEvent(async (event) => {
  if (await OptikpiPush.handleBackgroundEvent(event)) return;
  // your own notifications
});
```

Without either, data-only pushes aren't drawn in the background. Foreground listeners
(`onMessage`, `notifee.onForegroundEvent`) allow many, so the app's own keep working.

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
end isn't shown. A progress push shows
a progress bar.

## Debug and test

- `OptikpiPush.debug = true` logs pushes, taps and reports with the `[OptikpiPush]` prefix.
- `OptikpiPush.showTest(data)` draws a push from sample FCM data, without Firebase or OptiKPI,
  to check how it looks and where its tap and buttons go. Nothing is reported:

```js
await OptikpiPush.showTest({
  title: "Welcome bonus",
  body: "Deposit today for 50 free spins",
  bannerImageUrl: "https://picsum.photos/720/360",
  url: "/promotions",
  notification_type: "progress_bar",
  progress_current: "60",
  progress_max: "100",
  buttons: '[{"label":"Deposit","action":{"type":"deeplink","value":"app://deposit"}}]',
});
```

## Build and test

```bash
npm test
```

No install is needed: the tests cover the modules without native code (payload, tracker, taps,
notification builder), including the payload cases every push SDK shares
([`../contract/fixtures/payload-cases.json`](../contract/fixtures/payload-cases.json)). The
facade in `src/index.js` needs a device or simulator.
