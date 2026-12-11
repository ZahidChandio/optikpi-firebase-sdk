# OptiKPI web push SDK

Shows OptiKPI pushes in the browser through Firebase Cloud Messaging: background and foreground,
with action buttons and banner image, and reports impression and click to OptiKPI.

## Files

| File | Runs in | |
|---|---|---|
| `optikpi-push.js` | the page (ES module, needs the `firebase` npm package) | Permission, service worker, FCM token, foreground pushes, tap navigation. |
| `optikpi-push-sw.js` | the service worker (classic script) | Draws pushes, handles taps and buttons, tracking. |

## Integration

You need: your Firebase web config and VAPID key (Firebase console → Project settings → Cloud
Messaging), and the Firebase project's server key set up in OptiKPI.

**1. Service worker.** Copy `optikpi-push-sw.js` to your site's root and create
`/firebase-messaging-sw.js`:

```js
importScripts("/optikpi-push-sw.js");
OptikpiPushSW.init({
  firebaseConfig: { apiKey: "…", projectId: "…", messagingSenderId: "…", appId: "…" },
  trackUrl: "/api/push/track",               // your server: step 4
  defaultPath: "/",                          // where a push without a link opens
  appLinks: { deposit: "/wallet/deposit" },  // app://deposit button links
  customActionRoutes: { wallet: "/wallet" }, // custom button actions
});
```

**2. After login**, get the token and send it to your server:

```js
import { initOptikpiPush } from "@optikpi/push-web";

const token = await initOptikpiPush({ firebaseConfig, vapidKey });
await fetch("/api/push-token", { method: "POST", body: JSON.stringify({ token }) });
```

It rejects when the browser has no push support or the player declines; catch it and carry on.

**3. On every page load**, before login too, install the page listener. While a page is open,
Firebase delivers pushes to it instead of drawing them: without the listener those pushes aren't
shown. It also lets a tapped push navigate an open tab with your router (without a router, the
SDK does a full page load):

```js
import { listenForNotificationClicks } from "@optikpi/push-web";
listenForNotificationClicks((url) => router.push(url));
```

**4. Your server** does two things the browser can't do safely:

- **Token**: save it as the player's `push_token` in the customer profile you send OptiKPI. On
  logout, clear it.
- **Tracking** (`trackUrl`): forward the JSON body to your OptiKPI ingest URL with
  `Authorization: Bearer <ingest token>`. Keep the token on the server. The body's fields are in
  [`../contract/push-payload.md`](../contract/push-payload.md#tracking).

## Test

```bash
npm test
```
