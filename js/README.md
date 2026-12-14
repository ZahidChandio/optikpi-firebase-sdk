# OptiKPI web push SDK

Shows OptiKPI pushes in the browser through Firebase Cloud Messaging: background and foreground,
with action buttons and banner image, and reports impression and click to OptiKPI.

It acts only on OptiKPI's pushes (those with a tracking id or `optikpiKey`): the page forwards
only those to the service worker, and the service worker draws and tracks only those. Your site's
own pushes stay with Firebase and your own `onMessage` handler.

## Files

| File | Runs in | |
|---|---|---|
| `optikpi-push.js` | the page (ES module, needs the `firebase` npm package) | Permission, service worker, FCM token, foreground pushes, tap navigation, logout. |
| `optikpi-push-sw.js` | the service worker (classic script) | Draws pushes, handles taps and buttons, tracking. |

## Get the files

The SDK isn't on npm. Take both files from a release tag, `js-v{version}` (see
[`CHANGELOG.md`](CHANGELOG.md)), for example:

```bash
TAG=js-v0.1.0
curl -LO https://raw.githubusercontent.com/gamingcrafts/optikpi-firebase-sdk/$TAG/js/optikpi-push.js
curl -LO https://raw.githubusercontent.com/gamingcrafts/optikpi-firebase-sdk/$TAG/js/optikpi-push-sw.js
```

- `optikpi-push.js` goes into your app's source, next to the code that imports it. Your bundler
  (Vite, webpack, Next.js…) resolves its `firebase/app` and `firebase/messaging` imports:
  `npm install firebase` (version 10 or later).
- `optikpi-push-sw.js` goes in your site's root (the folder served at `/`, e.g. `public/`).

To update, take both files from the newer tag.

## Integration

You need: your Firebase web config and VAPID key (Firebase console → Project settings → Cloud
Messaging), and the Firebase project's server key set up in OptiKPI.

**1. Service worker.** With `optikpi-push-sw.js` in your site's root, create
`/firebase-messaging-sw.js`:

```js
importScripts("/optikpi-push-sw.js");
OptikpiPushSW.init({
  firebaseConfig: { apiKey: "…", projectId: "…", messagingSenderId: "…", appId: "…" },
  trackUrl: "/api/push/track",               // your server: step 5
  defaultPath: "/",                          // where a push without a link opens
  appLinks: { deposit: "/wallet/deposit" },  // app://deposit button links
  customActionRoutes: { wallet: "/wallet" }, // custom button actions
  // debug: true,                            // logs to the worker's console
});
```

**2. After login**, get the token and send it to your server:

```js
import { initOptikpiPush } from "./optikpi-push.js";

const token = await initOptikpiPush({ firebaseConfig, vapidKey });
await fetch("/api/push-token", { method: "POST", body: JSON.stringify({ token }) });
```

It rejects when the browser has no push support or the player declines; catch it and carry on.
Safari and iOS only show the permission prompt from a tap, so there call it from a button.

**3. On every page load**, before login too, install the page listener. While a page is open,
Firebase delivers pushes to it instead of drawing them: without the listener those pushes aren't
shown. It also lets a tapped push navigate an open tab with your router (without a router, the
SDK does a full page load):

```js
import { listenForNotificationClicks } from "./optikpi-push.js";
listenForNotificationClicks((url) => router.push(url));
```

**4. On logout**, end the browser's push subscription, and have your server clear the token:

```js
import { logoutOptikpiPush } from "./optikpi-push.js";
await logoutOptikpiPush();
```

The next `initOptikpiPush` (at the next login) returns a token to send again.

**5. Your server** does two things the browser can't do safely:

- **Token**: save it as the player's `push_token` in the customer profile you send OptiKPI. On
  logout, clear it.
- **Tracking** (`trackUrl`): forward the JSON body to your OptiKPI ingest URL with
  `Authorization: Bearer <ingest token>`. Keep the token on the server. The body's fields are in
  [`../contract/push-payload.md`](../contract/push-payload.md#tracking). A report that fails is
  tried again (twice right away, then with the next push or tap), so the endpoint may get the
  same report more than once; OptiKPI counts it once.

## Options

| Where | Option | |
|---|---|---|
| `OptikpiPushSW.init` | `firebaseConfig` | Required. Your Firebase web config. |
| | `trackUrl` | Your tracking endpoint. Without it nothing is reported. |
| | `defaultPath` | Where a push without a link opens. Default `/`. |
| | `appLinks`, `customActionRoutes` | Button targets, see [`../contract/push-payload.md`](../contract/push-payload.md#buttons). |
| | `debug` | Logs pushes, taps and reports with the `[OptikpiPush]` prefix. |
| | `firebaseVersion` | The Firebase scripts the worker loads. Default `12.18.0`. |
| `initOptikpiPush` | `firebaseConfig`, `vapidKey` | Required. |
| | `serviceWorkerPath` | Default `/firebase-messaging-sw.js`. Pass the same to `logoutOptikpiPush` and `showTestPush`. |

Reports to a `trackUrl` on your site's own origin carry `x-sdk-version: optikpi_push-web/{version}`.
A `trackUrl` on another origin gets no extra header, so no CORS preflight is needed.

## Try it without OptiKPI

After `initOptikpiPush` has run once, draw a sample push to check how it looks and where its tap
and buttons go. Nothing is reported:

```js
import { showTestPush } from "./optikpi-push.js";
await showTestPush({
  data: {
    title: "Welcome bonus",
    body: "Deposit today for 50 free spins",
    bannerImageUrl: "https://picsum.photos/720/360",
    url: "/promotions",
    buttons: JSON.stringify([{ label: "Deposit", action: { type: "deeplink", value: "app://deposit" } }]),
  },
});
```

## Test

```bash
npm test
```

Runs the SDK's tests and the payload cases every push SDK shares
([`../contract/fixtures/payload-cases.json`](../contract/fixtures/payload-cases.json)).
