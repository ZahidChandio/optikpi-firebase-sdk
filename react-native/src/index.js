// OptiKPI push for React Native: draws pushes with Notifee, routes taps, reports impression and
// click. See README.md. Call OptikpiPush.configure in index.js (also runs for background
// messages) and OptikpiPush.start in your app once navigation is ready.

import { AppState, Linking, Platform } from "react-native";
import {
  deleteToken,
  getInitialNotification,
  getMessaging,
  getToken as getFcmToken,
  onMessage,
  onNotificationOpenedApp,
  onTokenRefresh,
  setBackgroundMessageHandler,
} from "@react-native-firebase/messaging";
import notifee, {
  AndroidImportance,
  AndroidStyle,
  AuthorizationStatus,
  EventType,
} from "@notifee/react-native";
import AsyncStorage from "@react-native-async-storage/async-storage";

import * as payload from "./payload.js";
import { createTracker, IMPRESSION } from "./tracker.js";
import { isFirstDelivery } from "./seen.js";
import { buttonIndexOf, handleTap } from "./taps.js";
import {
  buildNotification,
  CHANNEL_DESCRIPTION,
  CHANNEL_ID,
  CHANNEL_NAME,
  readNotificationData,
} from "./notification.js";
import { debug, getDebug, setDebug, warn } from "./log.js";
import { VERSION } from "./version.js";

export * as PushPayload from "./payload.js";
export { VERSION } from "./version.js";

const DEFAULT_CONFIG = Object.freeze({
  trackUrl: null,
  appLinks: {},
  customActionRoutes: {},
  trackingHeaders: {},
  androidSmallIcon: "ic_launcher",
});

let config = DEFAULT_CONFIG;
let tracker = null;
let onOpen = null;
let isStarted = false;
/** Stops the listeners of the running `start`. */
let stopCurrent = null;
/** Targets of taps that arrived before `start` (background events, the launching tap). */
let pendingTargets = [];
/** Taps already handled ("notificationId:actionId"), since one tap can arrive twice. */
const handledTaps = new Set();
let nextId = 0;
/** Tells this JS runtime's ids apart from a background (headless) runtime's. */
const runId = Math.random().toString(36).slice(2, 8);

function getTracker() {
  if (!tracker) {
    tracker = createTracker({ config, platform: Platform.OS, storage: AsyncStorage });
  }
  return tracker;
}

/**
 * Call at the top of your index.js, before AppRegistry.registerComponent: a push can arrive in
 * the background with no screen mounted. Registers the background handlers, unless
 * `registerBackgroundHandlers` is false (then call handleBackgroundMessage and
 * handleBackgroundEvent from yours).
 */
function configure({
  trackUrl = null,
  appLinks = {},
  customActionRoutes = {},
  trackingHeaders = {},
  androidSmallIcon = DEFAULT_CONFIG.androidSmallIcon,
  registerBackgroundHandlers = true,
} = {}) {
  config = Object.freeze({ trackUrl, appLinks, customActionRoutes, trackingHeaders, androidSmallIcon });
  tracker = null;
  if (registerBackgroundHandlers) {
    setBackgroundMessageHandler(getMessaging(), handleBackgroundMessage);
    notifee.onBackgroundEvent(handleBackgroundEvent);
  }
  debug(`configure ${VERSION}, trackUrl ${trackUrl}`);
}

/**
 * Call once navigation is ready (e.g. in your root component's effect). Draws foreground pushes,
 * opens taps (also the one that launched the app) with `onOpen`, passes new tokens to
 * `onNewToken`, and sends reports that failed earlier. Returns a function that stops listening.
 */
async function start({ onOpen: openHandler = null, onNewToken = null } = {}) {
  // A second start replaces the first, so pushes aren't drawn and taps opened twice.
  stopCurrent?.();
  onOpen = openHandler;
  const fcm = getMessaging();
  const appState = AppState.addEventListener("change", (state) => {
    if (state === "active") openPending();
  });
  const unsubscribers = [
    onMessage(fcm, handleMessage),
    onNotificationOpenedApp(fcm, (message) => systemTap(message)),
    // OptiKPI sends to FCM registration tokens; register()/onRegistered give an installation id.
    onTokenRefresh(fcm, (token) => token && onNewToken?.(token)),
    notifee.onForegroundEvent(handleForegroundEvent),
    () => appState.remove(),
  ];
  const stop = () => {
    if (stopCurrent !== stop) return;
    stopCurrent = null;
    isStarted = false;
    for (const unsubscribe of unsubscribers) unsubscribe?.();
  };
  stopCurrent = stop;
  isStarted = true;
  await ensureChannel();

  const initialNotification = await notifee.getInitialNotification();
  if (initialNotification) {
    await sdkTap(initialNotification.notification, initialNotification.pressAction?.id);
  }
  const initialMessage = await getInitialNotification(fcm);
  if (initialMessage) await systemTap(initialMessage);
  openPending();
  getTracker().flush();
  return stop;
}

async function ensureChannel() {
  if (Platform.OS !== "android") return;
  await notifee.createChannel({
    id: CHANNEL_ID,
    name: CHANNEL_NAME,
    description: CHANNEL_DESCRIPTION,
    importance: AndroidImportance.HIGH,
  });
}

/** Asks the player to allow notifications (iOS, Android 13+). True when allowed. */
async function requestPermission() {
  try {
    // Notifee asks on iOS and on Android 13+ (Firebase's own request is iOS-only and deprecated).
    const { authorizationStatus } = await notifee.requestPermission();
    return (
      authorizationStatus === AuthorizationStatus.AUTHORIZED ||
      authorizationStatus === AuthorizationStatus.PROVISIONAL
    );
  } catch (error) {
    warn(`Permission not requested: ${error?.message ?? error}`);
    return false;
  }
}

/** The player's FCM token, or null when Firebase isn't set up or has no token yet. */
async function getToken() {
  try {
    return (await getFcmToken(getMessaging())) || null;
  } catch (error) {
    warn(`FCM token unavailable: ${error?.message ?? error}`);
    return null;
  }
}

/** Call on logout: deletes the player's FCM token, so it stops receiving pushes. */
async function logout() {
  try {
    await deleteToken(getMessaging());
    debug("logout: token deleted");
    return true;
  } catch (error) {
    warn(`FCM token not deleted: ${error?.message ?? error}`);
    return false;
  }
}

/** Draws a push from sample FCM data, without Firebase or OptiKPI. Nothing is reported. */
async function showTest(data) {
  const testData = payload.withoutTrackingIds(payload.toStringMap(data));
  const isShown = await draw(testData, payload.title(testData), payload.body(testData), payload.imageUrl(testData));
  if (!isShown) warn("Test push not shown: it has no text, or its timer has ended");
  return isShown;
}

/** False when the player turned notifications off (or denied them). Unknown counts as allowed. */
async function canShow() {
  try {
    const { authorizationStatus } = await notifee.getNotificationSettings();
    if (authorizationStatus === AuthorizationStatus.DENIED) return false;
    return Platform.OS !== "android" || !(await notifee.isChannelBlocked(CHANNEL_ID));
  } catch (error) {
    debug(`notification permission unknown: ${error?.message ?? error}`);
    return true;
  }
}

async function draw(data, title, body, imageUrl) {
  await ensureChannel();
  // Nothing posted means no impression either.
  if (!(await canShow())) {
    debug("notifications are off for this app or its channel; push not shown");
    return false;
  }
  const notification = buildNotification({
    id: `optikpi_${runId}_${nextId++}`,
    data,
    title,
    body,
    imageUrl,
    config,
    platform: Platform.OS,
    now: Date.now(),
    notifee: { AndroidImportance, AndroidStyle },
  });
  if (!notification) {
    debug("push not shown: no text, or its timer has ended");
    return false;
  }
  await notifee.displayNotification(notification);
  return true;
}

async function drawMessage(message) {
  const data = payload.toStringMap(message.data);
  const notification = message.notification;
  debug(`push received, trackingId ${payload.trackingId(data)}`);
  if (!(await isFirstDelivery(AsyncStorage, message.messageId))) {
    debug(`push ${message.messageId} already drawn: FCM delivered it twice`);
    return false;
  }
  const isShown = await draw(
    data,
    notification?.title ?? payload.title(data),
    notification?.body ?? payload.body(data),
    payload.imageUrl(data) ?? notification?.android?.imageUrl ?? notification?.ios?.imageUrl ?? null
  );
  // Only a push the player can see counts as an impression.
  if (isShown) await getTracker().track(data, IMPRESSION);
  return isShown;
}

/** A push that arrived in the foreground: the SDK draws it. */
function handleMessage(message) {
  return drawMessage(message);
}

/**
 * A push that arrived in the background. A push with a `notification` block is drawn by the OS
 * (its impression is reported when tapped); a data-only push is drawn by the SDK.
 */
async function handleBackgroundMessage(message) {
  if (message.notification) return;
  await drawMessage(message);
}

function handleForegroundEvent({ type, detail }) {
  if (type === EventType.PRESS || type === EventType.ACTION_PRESS) {
    return sdkTap(detail.notification, detail.pressAction?.id);
  }
  return undefined;
}

/** Notifee events while the app is in the background (a button, or a tap that opens the app). */
function handleBackgroundEvent({ type, detail }) {
  if (type === EventType.PRESS || type === EventType.ACTION_PRESS) {
    return sdkTap(detail.notification, detail.pressAction?.id);
  }
  return Promise.resolve();
}

/** A tap on a push the SDK drew. */
async function sdkTap(notification, actionId) {
  const data = readNotificationData(notification);
  if (!data) return;
  const tapKey = `${notification.id}:${actionId}`;
  if (handledTaps.has(tapKey)) return;
  handledTaps.add(tapKey);
  const buttonIndex = buttonIndexOf(actionId);
  // Android leaves a notification up when one of its buttons is pressed.
  if (buttonIndex != null && notification.id) await notifee.cancelNotification(notification.id);
  const target = await handleTap({ data, config, tracker: getTracker(), buttonIndex });
  open(target);
}

/** A tap on a push the OS drew (the app was in the background). */
async function systemTap(message) {
  const tapKey = `fcm:${message.messageId}`;
  if (message.messageId && handledTaps.has(tapKey)) return;
  handledTaps.add(tapKey);
  const target = await handleTap({
    data: payload.toStringMap(message.data),
    config,
    tracker: getTracker(),
  });
  open(target);
}

function open(target) {
  if (!target) return;
  pendingTargets.push(target);
  openPending();
}

/** Opens waiting targets once `start` has run and the app is in the foreground. */
function openPending() {
  if (!isStarted || AppState.currentState !== "active") return;
  const targets = pendingTargets;
  pendingTargets = [];
  for (const target of targets) openNow(target);
}

async function openNow(target) {
  try {
    if (onOpen) {
      await onOpen(target);
    } else if (payload.isWebUrl(target)) {
      await Linking.openURL(target);
    } else {
      warn(`No onOpen handler for app path ${target}`);
    }
  } catch (error) {
    warn(`Unable to open ${target}: ${error?.message ?? error}`);
  }
}

export const OptikpiPush = Object.freeze({
  VERSION,
  configure,
  start,
  requestPermission,
  getToken,
  logout,
  showTest,
  handleMessage,
  handleBackgroundMessage,
  handleBackgroundEvent,
  get debug() {
    return getDebug();
  },
  set debug(value) {
    setDebug(value);
  },
});

export default OptikpiPush;
