/*
 * OptiKPI web push: page side (ES module; needs the `firebase` npm package).
 *
 *   import { initOptikpiPush } from "./optikpi-push.js";
 *   const token = await initOptikpiPush({ firebaseConfig, vapidKey });
 *   // Send `token` to your server, which adds it to the player's OptiKPI profile.
 *
 * Asks for notification permission, registers the service worker (see optikpi-push-sw.js),
 * returns the player's FCM token, and hands foreground pushes to the service worker so they look
 * the same as background ones.
 */
import { getApps, initializeApp } from "firebase/app";
import { deleteToken, getMessaging, getToken, isSupported } from "firebase/messaging";

/** Kept equal to optikpi-push-sw.js, package.json, CHANGELOG.md and the release tag (`js-v…`). */
export const OPTIKPI_PUSH_VERSION = "0.1.0";
const FIREBASE_APP_NAME = "optikpi-push";
const DEFAULT_SERVICE_WORKER_PATH = "/firebase-messaging-sw.js";
let setUpPromise = null;
let isClickListenerAdded = false;
let navigateOnClick = defaultNavigate;

function defaultNavigate(url) {
  window.focus();
  window.location.assign(url);
}

/** Keys that mark a push as OptiKPI's: its tracking id under any name, or `optikpiKey`. */
const OPTIKPI_KEYS = [
  "analyticsLabel",
  "analytics_label",
  "google.analytics.label",
  "gcm.analytics_label",
  "trackingId",
  "notification_id",
  "optikpiKey",
];

/** True for an FCM push's data that OptiKPI sent. */
export function isOptikpiPush(data) {
  if (data?.optikpiKey != null) return true; // OptiKPI sends it on every push, blank on a send test
  return OPTIKPI_KEYS.some((key) => data?.[key] != null && String(data[key]).trim() !== "");
}

/**
 * Call on every page load (also for logged-out players and before initOptikpiPush). It shows
 * pushes that arrive while the page is open, and lets a tap on a push navigate an open tab.
 * @param {(url: string, trackingId: string | null) => void} [navigate] e.g. your router's push.
 */
export function listenForNotificationClicks(navigate) {
  if (navigate) navigateOnClick = navigate;
  if (isClickListenerAdded || typeof navigator === "undefined" || !("serviceWorker" in navigator)) {
    return;
  }
  isClickListenerAdded = true;
  navigator.serviceWorker.addEventListener("message", (event) => {
    // While a page is visible, Firebase's worker hands it the push instead of drawing it. Send it
    // back to that worker to draw: only its notifications can have buttons, and its click handler
    // covers them. Done here, not with Firebase's onMessage, so it works before initOptikpiPush.
    if (event.data?.isFirebaseMessaging && event.data.messageType === "push-received") {
      // Only OptiKPI's pushes: the site's own stay with its Firebase onMessage handler.
      if (!isOptikpiPush(event.data.data)) return;
      const payload = { ...event.data, messageId: event.data.fcmMessageId };
      event.source?.postMessage({ type: "OPTIKPI_SHOW_PUSH", payload });
      return;
    }
    if (event.data?.type === "OPTIKPI_NOTIFICATION_CLICK" && event.data.url) {
      navigateOnClick(event.data.url, event.data.trackingId ?? null);
      // Tells the service worker this tab handled it; otherwise it navigates the tab itself.
      event.ports[0]?.postMessage("handled");
    }
  });
}

/**
 * Registers the worker and, when an update is waiting, activates it. The page isn't reloaded:
 * the new worker takes over open pages itself (clients.claim), and a reload could cut into the
 * host's own flow, such as a login.
 */
async function registerServiceWorker(path) {
  const registration = await navigator.serviceWorker.register(path);
  registration.waiting?.postMessage({ type: "SKIP_WAITING" });

  // Wait for this registration, not navigator.serviceWorker.ready: `ready` only resolves for a
  // worker whose scope covers the current page, so a worker at a nested path would never count.
  const installingWorker = registration.installing || registration.waiting;
  if (installingWorker && installingWorker.state !== "activated") {
    await new Promise((resolve, reject) => {
      installingWorker.addEventListener("statechange", function onStateChange() {
        if (installingWorker.state === "activated") resolve();
        else if (installingWorker.state === "redundant") reject(new Error("Service worker failed to install."));
        else return;
        installingWorker.removeEventListener("statechange", onStateChange);
      });
    });
  }
  return registration;
}

function urlBase64ToBytes(value) {
  const base64 = (value + "=".repeat((4 - (value.length % 4)) % 4)).replace(/-/g, "+").replace(/_/g, "/");
  return Uint8Array.from(atob(base64), (char) => char.charCodeAt(0));
}

/**
 * Firebase's getToken reuses the browser's push subscription as it is. One made with another key
 * (e.g. by the old web push SDK, optikpi-push-sdk.js, at the same scope) can't receive Firebase's pushes, so it's
 * removed and getToken makes a new one.
 */
async function dropSubscriptionWithOtherKey(registration, vapidKey) {
  const subscription = await registration.pushManager.getSubscription();
  const currentKey = subscription?.options?.applicationServerKey;
  if (!currentKey) return;
  const current = new Uint8Array(currentKey);
  const wanted = urlBase64ToBytes(vapidKey);
  const isSameKey =
    current.length === wanted.length && current.every((byte, index) => byte === wanted[index]);
  if (!isSameKey) await subscription.unsubscribe();
}

/** One-time setup: Firebase app, service worker, foreground handling. */
async function setUp({ firebaseConfig, serviceWorkerPath }) {
  if (!(await isSupported())) {
    throw new Error("This browser does not support web push.");
  }

  // Its own app: a page's own Firebase app may belong to another project, whose token OptiKPI
  // couldn't send to.
  const app =
    getApps().find((existing) => existing.name === FIREBASE_APP_NAME) ??
    initializeApp(firebaseConfig, FIREBASE_APP_NAME);
  const messaging = getMessaging(app);
  const registration = await registerServiceWorker(serviceWorkerPath);
  return { messaging, registration };
}

/**
 * Call after login, or from a tap on an "enable notifications" button (Safari and iOS only
 * show the permission prompt during a tap). Resolves with the player's current FCM token; rejects when push is
 * unsupported or the player declines. Setup runs once; every call asks Firebase for the token
 * again, so a token the browser rotated (e.g. permission revoked and granted again) is replaced.
 * @param {{ firebaseConfig: object, vapidKey: string, serviceWorkerPath?: string }} options
 * @returns {Promise<string>}
 */
export async function initOptikpiPush({
  firebaseConfig,
  vapidKey,
  serviceWorkerPath = DEFAULT_SERVICE_WORKER_PATH,
}) {
  if (typeof Notification === "undefined" || typeof navigator === "undefined" || !("serviceWorker" in navigator)) {
    throw new Error("This browser does not support web push.");
  }
  // Ask before any await: Safari and iOS only show the prompt during the player's tap, and setup
  // (downloads, worker install) can outlast it.
  const permission = Notification.requestPermission();
  listenForNotificationClicks();
  if (!setUpPromise) {
    setUpPromise = setUp({ firebaseConfig, serviceWorkerPath }).catch((error) => {
      setUpPromise = null;
      throw error;
    });
    // A denied prompt returns before awaiting setup: keep its failure from going unhandled.
    setUpPromise.catch(() => {});
  }
  if ((await permission) !== "granted") {
    throw new Error("Notification permission was not granted.");
  }
  const { messaging, registration } = await setUpPromise;
  await dropSubscriptionWithOtherKey(registration, vapidKey);
  const token = await getToken(messaging, { vapidKey, serviceWorkerRegistration: registration });
  if (!token) {
    throw new Error("No FCM token returned. Check the Firebase config and VAPID key.");
  }
  return token;
}

/** The registration of the SDK's worker, or undefined when it was never registered. */
async function findRegistration(serviceWorkerPath) {
  if (typeof navigator === "undefined" || !("serviceWorker" in navigator)) return undefined;
  const scriptUrl = new URL(serviceWorkerPath, window.location.href).href;
  const registrations = await navigator.serviceWorker.getRegistrations();
  return registrations.find((registration) =>
    [registration.active, registration.waiting, registration.installing].some(
      (worker) => worker?.scriptURL === scriptUrl
    )
  );
}

/**
 * Call on logout. Deletes the player's FCM token, so it stops receiving pushes; your server should
 * clear the stored token too. After the next login, initOptikpiPush returns a new token. Resolves
 * with true when a token or subscription was ended.
 *
 * When initOptikpiPush ran on this page, the token is deleted at Firebase as well. Otherwise (a
 * fresh page load) the browser's push subscription is ended, which stops the token working too.
 * @param {{ serviceWorkerPath?: string }} [options]
 * @returns {Promise<boolean>}
 */
export async function logoutOptikpiPush({ serviceWorkerPath = DEFAULT_SERVICE_WORKER_PATH } = {}) {
  const setUp = await setUpPromise?.catch(() => null);
  if (setUp) {
    try {
      return await deleteToken(setUp.messaging);
    } catch {
      // Firebase couldn't be reached: end the subscription below, which stops the token anyway.
    }
  }
  const registration = await findRegistration(serviceWorkerPath);
  const subscription = await registration?.pushManager.getSubscription();
  if (!subscription) return false;
  return subscription.unsubscribe();
}

/**
 * Draws a push from a sample payload (`{ notification?, data }`, as in
 * contract/push-payload.md) without Firebase or OptiKPI, to check how it looks and where its tap
 * and buttons go. Nothing is reported. Needs notification permission and the worker registered.
 * @param {{ notification?: object, data?: Record<string, string> }} payload
 * @param {{ serviceWorkerPath?: string }} [options]
 */
export async function showTestPush(payload, { serviceWorkerPath = DEFAULT_SERVICE_WORKER_PATH } = {}) {
  if (typeof Notification === "undefined" || Notification.permission !== "granted") {
    throw new Error("Notification permission is not granted.");
  }
  const registration = await findRegistration(serviceWorkerPath);
  const worker = registration?.active;
  if (!worker) throw new Error("The OptiKPI service worker isn't registered yet: call initOptikpiPush first.");
  worker.postMessage({ type: "OPTIKPI_SHOW_TEST_PUSH", payload });
}
