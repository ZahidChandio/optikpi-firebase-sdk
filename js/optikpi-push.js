/*
 * OptiKPI web push: page side (ES module; needs the `firebase` npm package).
 *
 *   import { initOptikpiPush } from "@optikpi/push-web";
 *   const token = await initOptikpiPush({ firebaseConfig, vapidKey });
 *   // Send `token` to your server, which adds it to the player's OptiKPI profile.
 *
 * Asks for notification permission, registers the service worker (see optikpi-push-sw.js),
 * returns the player's FCM token, and hands foreground pushes to the service worker so they look
 * the same as background ones.
 */
import { getApps, initializeApp } from "firebase/app";
import { getMessaging, getToken, isSupported, onMessage } from "firebase/messaging";

const FIREBASE_APP_NAME = "optikpi-push";
let initPromise = null;
let isClickListenerAdded = false;
let navigateOnClick = defaultNavigate;

function defaultNavigate(url) {
  window.focus();
  window.location.assign(url);
}

/**
 * Lets a tap on a push navigate an already-open tab. Call it on every page load (also for
 * logged-out players), not only where you call initOptikpiPush.
 * @param {(url: string, trackingId: string | null) => void} [navigate] e.g. your router's push.
 */
export function listenForNotificationClicks(navigate) {
  if (navigate) navigateOnClick = navigate;
  if (isClickListenerAdded || typeof navigator === "undefined" || !("serviceWorker" in navigator)) {
    return;
  }
  isClickListenerAdded = true;
  navigator.serviceWorker.addEventListener("message", (event) => {
    if (event.data?.type === "OPTIKPI_NOTIFICATION_CLICK" && event.data.url) {
      navigateOnClick(event.data.url, event.data.trackingId ?? null);
    }
  });
}

/** Registers the worker and, when an update is waiting, activates it (the page then reloads). */
async function registerServiceWorker(path) {
  const registration = await navigator.serviceWorker.register(path);

  if (registration.waiting && navigator.serviceWorker.controller) {
    navigator.serviceWorker.addEventListener("controllerchange", () => window.location.reload(), {
      once: true,
    });
    registration.waiting.postMessage({ type: "SKIP_WAITING" });
  }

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

async function initialize({ firebaseConfig, vapidKey, serviceWorkerPath }) {
  if (!(await isSupported())) {
    throw new Error("This browser does not support web push.");
  }
  if ((await Notification.requestPermission()) !== "granted") {
    throw new Error("Notification permission was not granted.");
  }

  // Its own app: a page's own Firebase app may belong to another project, whose token OptiKPI
  // couldn't send to.
  const app =
    getApps().find((existing) => existing.name === FIREBASE_APP_NAME) ??
    initializeApp(firebaseConfig, FIREBASE_APP_NAME);
  const messaging = getMessaging(app);
  const registration = await registerServiceWorker(serviceWorkerPath);

  const token = await getToken(messaging, { vapidKey, serviceWorkerRegistration: registration });
  if (!token) {
    throw new Error("No FCM token returned. Check the Firebase config and VAPID key.");
  }

  // Only the service worker's notifications can have action buttons, so it draws foreground
  // pushes too, and its click handler covers both.
  onMessage(messaging, (payload) => {
    registration.active?.postMessage({ type: "OPTIKPI_SHOW_PUSH", payload });
  });

  return token;
}

/**
 * Call after login. Resolves with the FCM token; rejects when push is unsupported or the player
 * declines. Safe to call more than once: later calls reuse the first result.
 * @param {{ firebaseConfig: object, vapidKey: string, serviceWorkerPath?: string }} options
 * @returns {Promise<string>}
 */
export function initOptikpiPush({
  firebaseConfig,
  vapidKey,
  serviceWorkerPath = "/firebase-messaging-sw.js",
}) {
  listenForNotificationClicks();
  if (!initPromise) {
    initPromise = initialize({ firebaseConfig, vapidKey, serviceWorkerPath }).catch((error) => {
      initPromise = null;
      throw error;
    });
  }
  return initPromise;
}
