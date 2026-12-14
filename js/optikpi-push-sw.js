/*
 * OptiKPI web push: service-worker side.
 *
 * Host it on your site, then make your Firebase messaging service worker (by default
 * /firebase-messaging-sw.js) two lines:
 *
 *   importScripts("/optikpi-push-sw.js");
 *   OptikpiPushSW.init({ firebaseConfig: {...}, trackUrl: "/api/push/track" });
 *
 * It draws every OptiKPI push (background and, via the page SDK, foreground), with action
 * buttons and banner image, opens the push's target on tap, and reports impression and click
 * to `trackUrl`. Payload fields: ../contract/push-payload.md.
 */
(function (root) {
  "use strict";

  /** Kept equal to package.json, CHANGELOG.md and the release tag (`js-v…`). */
  const SDK_VERSION = "0.1.0";
  const FIREBASE_VERSION = "12.18.0";
  const BUTTON_ACTION_PREFIX = "optikpi_push_button_";
  const BUTTON_TYPES = new Set(["deeplink", "url", "dismiss", "custom"]);
  /** Waits between the tries of one report; after the last, it's queued for the next event. */
  const RETRY_DELAYS_MS = [1000, 3000];
  /** A queued report is dropped after this many failed sends, or when the queue is full. */
  const MAX_QUEUED_ATTEMPTS = 10;
  const MAX_QUEUED_EVENTS = 100;
  const DB_NAME = "optikpi-push";
  const DB_STORE = "pendingEvents";

  const config = {
    debug: false,
    trackUrl: null,
    defaultPath: "/",
    // `app://<name>` deep links → page path, e.g. { deposit: "/wallet/deposit" }.
    appLinks: {},
    // Button `custom` action `type` → page path, e.g. { wallet: "/wallet" }.
    customActionRoutes: {},
  };
  const reportedEvents = new Set();

  // ---------- Payload reading (pure; exported for tests) ----------

  /** The push's buttons, in order; entries without a label or a known action type are left out. */
  function readPushButtons(data) {
    let decoded = data?.buttons;
    if (typeof decoded === "string") {
      try {
        decoded = JSON.parse(decoded);
      } catch {
        return [];
      }
    }
    if (!Array.isArray(decoded)) return [];

    return decoded
      .filter(
        (item) =>
          String(item?.label ?? "").trim() &&
          BUTTON_TYPES.has(String(item?.action?.type ?? ""))
      )
      .map((item) => {
        const customData = {};
        const entries = Array.isArray(item.action.customData) ? item.action.customData : [];
        for (const entry of entries) {
          if (entry?.key) customData[entry.key] = String(entry.value ?? "");
        }
        return {
          label: String(item.label).trim(),
          type: String(item.action.type),
          value: item.action.value == null ? "" : String(item.action.value).trim(),
          customData,
        };
      });
  }

  function deepLinkTarget(link, appLinks) {
    if (!link) return null;
    if (link.startsWith("/") && !link.startsWith("//")) return link;
    try {
      const uri = new URL(link);
      if (uri.protocol === "http:" || uri.protocol === "https:") return link;
      if (uri.protocol === "app:") return appLinks[uri.hostname.toLowerCase()] ?? null;
      return uri.pathname || null;
    } catch {
      return null;
    }
  }

  function customActionTarget(customData, customActionRoutes) {
    const type = customData.type?.trim() ?? "";
    if (type === "openHtmlLink") {
      const link = customData.supplemental?.trim() ?? "";
      return /^https?:\/\/[^/\s]+/i.test(link) ? link : null;
    }
    return customActionRoutes[type] ?? null;
  }

  /** Where a button leads: a page path, an http(s) URL, or null (only closes). */
  function pushButtonTarget(button, routes = config) {
    switch (button.type) {
      case "deeplink":
        return deepLinkTarget(button.value, routes.appLinks ?? {});
      case "url":
        return /^https?:\/\//i.test(button.value) ? button.value : null;
      case "custom":
        return customActionTarget(button.customData, routes.customActionRoutes ?? {});
      default:
        return null;
    }
  }

  /** Fixes common sender typos such as `https//example.com`. */
  function normalizeExternalUrl(value) {
    return String(value).trim().replace(/^(https?)\/\/+/i, "$1://");
  }

  function extractUrlFromText(text) {
    if (!text) return null;
    const match = String(text).match(/https?:\/\/[^\s]+|https?\/\/[^\s]+/i);
    return match ? normalizeExternalUrl(match[0]) : null;
  }

  function resolveNotificationUrl(pathOrUrl, origin, defaultPath = config.defaultPath) {
    const fallback = new URL(defaultPath, origin).href;
    const raw = pathOrUrl && String(pathOrUrl).trim();
    if (!raw) return fallback;

    const normalized = normalizeExternalUrl(raw);
    try {
      const url = /^https?:\/\//i.test(normalized)
        ? new URL(normalized)
        : new URL(normalized, origin);
      // Only a web page opens from a push: a custom scheme or an unsafe one goes to the default.
      return url.protocol === "http:" || url.protocol === "https:" ? url.href : fallback;
    } catch {
      return fallback;
    }
  }

  function getUrlFromPayload(payload) {
    const candidates = [
      payload.data?.url,
      payload.data?.click_action,
      payload.fcmOptions?.link,
      payload.data?.clickLink,
      extractUrlFromText(payload.notification?.body),
      extractUrlFromText(payload.data?.body),
    ];
    for (const candidate of candidates) {
      const value = candidate == null ? "" : String(candidate).trim();
      if (value && isSafeTarget(value)) return value;
    }
    return null;
  }

  /** Schemes a tap or button must never open: they run code or reach into the device. */
  const UNSAFE_SCHEMES = new Set(["javascript", "data", "vbscript", "file", "blob", "about", "intent", "content"]);

  /**
   * False for a target the SDK won't open: an unsafe scheme, or `//host` (a link to another
   * site that looks like a path).
   */
  function isSafeTarget(value) {
    if (value.startsWith("//") || value.startsWith("\\")) return false;
    const scheme = /^([a-z][a-z0-9+.-]*):/i.exec(value)?.[1];
    return scheme == null || !UNSAFE_SCHEMES.has(scheme.toLowerCase());
  }

  /**
   * OptiKPI's campaign link (`fcmOptions.link`, or `data.clickLink` on data-only pushes) is a
   * redirect that records the click itself; tracking it too would count it twice. Any other
   * target (e.g. `data.url`) records nothing, so the SDK tracks the click.
   */
  function shouldTrackPushClick(payload) {
    const target = getUrlFromPayload(payload);
    const campaignLinks = [payload.fcmOptions?.link, payload.data?.clickLink]
      .map((link) => (link ? String(link).trim() : ""))
      .filter(Boolean);
    return !campaignLinks.includes(target);
  }

  function getTrackingIdFromPayload(payload) {
    const trackingId =
      payload.data?.analyticsLabel || payload.data?.analytics_label || payload.data?.trackingId;
    return trackingId && String(trackingId).trim() ? String(trackingId).trim() : null;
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

  /**
   * True for a push OptiKPI sent. The SDK draws and tracks only these; every other push (the
   * site's own backend, another service) is left to Firebase and the site.
   */
  function isOptikpiPush(data) {
    if (data?.optikpiKey != null) return true; // OptiKPI sends it on every push, blank on a send test
    return OPTIKPI_KEYS.some((key) => data?.[key] != null && String(data[key]).trim() !== "");
  }

  function isWebImageUrl(value) {
    if (typeof value !== "string") return false;
    try {
      const url = new URL(value.trim());
      return (url.protocol === "http:" || url.protocol === "https:") && Boolean(url.hostname);
    } catch {
      return false;
    }
  }

  /** The first http(s) image of `data.carousel` (`{"transition":…,"images":[…]}`), if any. */
  function firstCarouselImage(data) {
    try {
      const images = JSON.parse(data?.carousel || "{}").images;
      if (!Array.isArray(images)) return undefined;
      return images.find(isWebImageUrl)?.trim();
    } catch {
      return undefined;
    }
  }

  // ---------- Push styles (contract/push-payload.md, "Push styles") ----------

  const MAX_CAROUSEL_IMAGES = 5;
  const PROGRESS_DIRECTIONS = ["increment", "decrement", "static", "indeterminate"];
  const BANNER_TEXT_POSITIONS = ["top", "center", "bottom"];

  function readNumber(value) {
    const text = value == null ? "" : String(value).trim();
    if (!/^-?\d+(\.\d+)?$/.test(text)) return null;
    return Number(text);
  }

  /** `true`, `1` or `yes` (any case); missing or empty is `fallback`. */
  function readFlag(value, fallback) {
    const text = value == null ? "" : String(value).trim().toLowerCase();
    if (!text) return fallback;
    return text === "true" || text === "1" || text === "yes";
  }

  function readLower(value) {
    return value == null ? "" : String(value).trim().toLowerCase();
  }

  const ISO_TIME =
    /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|z|([+-])(\d{2}):?(\d{2}))$/;

  /**
   * The timer's end in epoch ms: epoch ms or seconds (digits only, fewer than 12 means seconds,
   * at most 13, so a stray long number can't overflow a date), or an ISO 8601 time with `Z` or an
   * offset. Else null.
   */
  function readTimerEnd(value) {
    const text = value == null ? "" : String(value).trim();
    if (/^\d+$/.test(text)) {
      if (text.length > 13) return null;
      return text.length < 12 ? Number(text) * 1000 : Number(text);
    }
    const match = ISO_TIME.exec(text);
    if (!match) return null;
    const part = (group) => Number(match[group]);
    const [year, month, day, hour, minute] = [part(1), part(2), part(3), part(4), part(5)];
    const second = match[6] == null ? 0 : part(6);
    const millis = match[7] == null ? 0 : Number(`${match[7]}00`.slice(0, 3));
    let offsetMinutes = 0;
    if (match[9] != null) {
      const [offsetHours, offsetMins] = [part(10), part(11)];
      if (offsetHours > 18 || offsetMins > 59) return null;
      offsetMinutes = (match[9] === "-" ? -1 : 1) * (offsetHours * 60 + offsetMins);
    }
    if (month < 1 || month > 12 || hour > 23 || minute > 59 || second > 59) return null;
    const utc = new Date(Date.UTC(year, month - 1, day, hour, minute, second, millis));
    // Date.UTC rolls an impossible day (February 30) into the next month.
    if (utc.getUTCMonth() !== month - 1 || utc.getUTCDate() !== day) return null;
    return utc.getTime() - offsetMinutes * 60000;
  }

  function readCarousel(data) {
    try {
      const carousel = JSON.parse(data?.carousel || "{}");
      const images = Array.isArray(carousel.images)
        ? carousel.images.filter(isWebImageUrl).map((url) => url.trim()).slice(0, MAX_CAROUSEL_IMAGES)
        : [];
      return { images, autoRotate: readLower(carousel.transition) === "auto" };
    } catch {
      return { images: [], autoRotate: false };
    }
  }

  /**
   * The push's style, from OptiKPI's fields. `notification_type` (timer, progress_bar) wins over
   * the picture styles; a carousel wins over a banner overlay. A style whose fields are missing or
   * unusable is a plain push.
   */
  function readPushStyle(data) {
    const style = {
      type: "plain",
      endsAt: null,
      dismissOnExpire: null,
      progressValue: null,
      progressMax: null,
      progressDirection: null,
      images: [],
      autoRotate: null,
      textPosition: null,
    };
    const notificationType = readLower(data?.notification_type);
    if (notificationType === "timer") {
      const endsAt = readTimerEnd(data?.timer_end_at);
      if (endsAt == null) return style;
      return { ...style, type: "timer", endsAt, dismissOnExpire: readFlag(data?.dismiss_on_expire, true) };
    }
    if (notificationType === "progress_bar") {
      const max = Math.max(1, readNumber(data?.progress_max) ?? 100);
      const value = Math.min(max, Math.max(0, readNumber(data?.progress_current) ?? 0));
      const direction = readLower(data?.progress_direction);
      return {
        ...style,
        type: "progress",
        progressValue: value,
        progressMax: max,
        progressDirection: PROGRESS_DIRECTIONS.includes(direction) ? direction : "static",
      };
    }
    const carousel = readCarousel(data);
    if (carousel.images.length >= 2) {
      return { ...style, type: "carousel", images: carousel.images, autoRotate: carousel.autoRotate };
    }
    const hasBanner = isWebImageUrl(data?.bannerImageUrl) || carousel.images.length > 0;
    if (readFlag(data?.bannerTextOverlay, false) && hasBanner) {
      const position = readLower(data?.bannerTextPosition);
      return {
        ...style,
        type: "bannerOverlay",
        textPosition: BANNER_TEXT_POSITIONS.includes(position) ? position : "bottom",
      };
    }
    return style;
  }

  /** `▰▰▰▰▰▰▱▱▱▱ 60%`: 10 cells, then the percentage. */
  function progressText(value, max) {
    const ratio = Math.min(1, Math.max(0, value / max));
    const filled = Math.round(ratio * 10);
    return `${"▰".repeat(filled)}${"▱".repeat(10 - filled)} ${Math.round(ratio * 100)}%`;
  }

  /** `⏱ 18:30`: the end's local clock time. */
  function timerText(endsAt) {
    return `⏱ ${new Date(endsAt).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}`;
  }

  /** The body plus the style's text line, where it has one. */
  function styledBody(body, style) {
    let extra = null;
    if (style.type === "progress" && style.progressDirection !== "indeterminate") {
      extra = progressText(style.progressValue, style.progressMax);
    }
    if (style.type === "timer") extra = timerText(style.endsAt);
    if (!extra) return body;
    return body ? `${body}\n${extra}` : extra;
  }

  // ---------- Logging ----------

  function debugLog(...args) {
    if (config.debug) console.debug("[OptikpiPush]", ...args);
  }

  // ---------- Tracking ----------

  /**
   * `x-sdk-version` on a same-origin `trackUrl` only. On another origin the JSON body already
   * needs a CORS preflight, so the endpoint must allow POST with `Content-Type`; leaving out the
   * custom header means it doesn't also have to allow `x-sdk-version`.
   */
  function trackHeaders(trackUrl, origin) {
    const headers = { "Content-Type": "application/json" };
    try {
      if (new URL(trackUrl, origin).origin === origin) {
        headers["x-sdk-version"] = `optikpi_push-web/${SDK_VERSION}`;
      }
    } catch {
      // Invalid URL: fetch reports it.
    }
    return headers;
  }

  function postEvent(event) {
    return fetch(config.trackUrl, {
      method: "POST",
      headers: trackHeaders(config.trackUrl, origin()),
      body: JSON.stringify({ trackingId: event.trackingId, status: event.status, platform: "web" }),
    }).then((response) => {
      if (!response.ok) throw new Error(`HTTP ${response.status}`);
    });
  }

  function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  /** True once sent; tries `1 + delays.length` times. */
  async function postWithRetry(event, delays = RETRY_DELAYS_MS) {
    for (let attempt = 0; ; attempt++) {
      try {
        await postEvent(event);
        debugLog(`${event.status} sent`, event.trackingId);
        return true;
      } catch (error) {
        if (attempt >= delays.length) {
          console.warn(`[OptikpiPush] ${event.status} tracking failed:`, error?.message ?? error);
          return false;
        }
        await sleep(delays[attempt]);
      }
    }
  }

  // Reports that failed every try wait in IndexedDB and are sent with the next push, tap or
  // worker start. OptiKPI counts each trackingId + status once, so a resend is safe.

  function withStore(mode, use) {
    return new Promise((resolve, reject) => {
      if (!root.indexedDB) return reject(new Error("IndexedDB unavailable"));
      const open = root.indexedDB.open(DB_NAME, 1);
      open.onupgradeneeded = () => open.result.createObjectStore(DB_STORE);
      open.onerror = () => reject(open.error);
      open.onsuccess = () => {
        const db = open.result;
        const transaction = db.transaction(DB_STORE, mode);
        const request = use(transaction.objectStore(DB_STORE));
        transaction.oncomplete = () => {
          db.close();
          resolve(request?.result);
        };
        transaction.onerror = transaction.onabort = () => {
          db.close();
          reject(transaction.error);
        };
      };
    }).catch((error) => {
      debugLog("event queue unavailable:", error?.message ?? error);
      return undefined;
    });
  }

  /**
   * Keeps a failed report for later. One that has failed MAX_QUEUED_ATTEMPTS sends is dropped
   * (also from the queue, where an earlier try may sit), and a new one is dropped when the queue
   * is full; a report already queued is always updated.
   */
  function queueEvent(event) {
    if (event.attempts >= MAX_QUEUED_ATTEMPTS) {
      debugLog(`${event.status} dropped after ${event.attempts} tries`, event.trackingId);
      return unqueueEvent(event);
    }
    return withStore("readwrite", (store) => {
      const key = `${event.status}:${event.trackingId}`;
      const existing = store.getKey(key);
      existing.onsuccess = () => {
        if (existing.result !== undefined) {
          store.put(event, key);
          return;
        }
        const count = store.count();
        count.onsuccess = () => {
          if (count.result < MAX_QUEUED_EVENTS) store.put(event, key);
        };
      };
      return existing;
    });
  }

  function unqueueEvent(event) {
    return withStore("readwrite", (store) => store.delete(`${event.status}:${event.trackingId}`));
  }

  let flushing = null;

  /** Sends the queued reports once each (no waits: it runs inside another event's lifetime). */
  function flushQueuedEvents() {
    if (!config.trackUrl) return Promise.resolve();
    if (flushing) return flushing;
    flushing = withStore("readonly", (store) => store.getAll())
      .then(async (events) => {
        for (const event of events ?? []) {
          const key = `${event.status}:${event.trackingId}`;
          if (await postWithRetry(event, [])) {
            reportedEvents.add(key);
            await unqueueEvent(event);
          } else {
            await queueEvent({ ...event, attempts: (event.attempts ?? 1) + 1 });
            // The endpoint is down: the rest wait for the next flush rather than fail too.
            break;
          }
        }
      })
      .finally(() => {
        flushing = null;
      });
    return flushing;
  }

  function sendTrackEvent(trackingId, status) {
    const cacheKey = `${status}:${trackingId}`;
    if (!trackingId || !config.trackUrl || reportedEvents.has(cacheKey)) {
      return Promise.resolve();
    }
    reportedEvents.add(cacheKey);
    const event = { trackingId, status, attempts: 1 };

    return Promise.all([
      flushQueuedEvents(),
      postWithRetry(event).then((isSent) => {
        if (isSent) return;
        reportedEvents.delete(cacheKey);
        return queueEvent(event);
      }),
    ]);
  }

  // ---------- Service worker ----------

  function origin() {
    return root.location.origin;
  }

  /** Short: the click's permission to open a window must still hold for the fallback. */
  const PAGE_REPLY_TIMEOUT_MS = 500;

  /** Sends `message` to the tab; true once its page SDK replies that it handled it. */
  function postAndWaitForReply(client, message) {
    return new Promise((resolve) => {
      const channel = new MessageChannel();
      const timer = setTimeout(() => resolve(false), PAGE_REPLY_TIMEOUT_MS);
      channel.port1.onmessage = () => {
        clearTimeout(timer);
        resolve(true);
      };
      client.postMessage(message, [channel.port2]);
    });
  }

  async function openNotificationUrl(targetUrl, trackingId) {
    const absoluteUrl = resolveNotificationUrl(targetUrl, origin());
    if (new URL(absoluteUrl).origin !== origin()) {
      return root.clients.openWindow(absoluteUrl);
    }

    // An open tab of the site navigates itself with its router (the page SDK answers the
    // message). A tab without the SDK's listener doesn't answer: navigate it from here instead.
    try {
      const windowClients = await root.clients.matchAll({
        type: "window",
        includeUncontrolled: true,
      });
      const client = windowClients.find(
        (candidate) => candidate.url.startsWith(origin()) && "focus" in candidate
      );
      if (client) {
        await client.focus();
        const isHandledByPage = await postAndWaitForReply(client, {
          type: "OPTIKPI_NOTIFICATION_CLICK",
          url: absoluteUrl,
          trackingId: trackingId || null,
        });
        if (isHandledByPage) return;
        // navigate() only works for a tab this worker controls; it throws for others.
        if (await client.navigate(absoluteUrl).catch(() => null)) return;
      }
    } catch (error) {
      console.warn("[OptikpiPush] Failed to focus an open tab:", error);
    }
    return root.clients.openWindow(absoluteUrl);
  }

  function showPush(payload, { isTest = false } = {}) {
    // A test push carries no tracking id, so neither its impression nor its click is reported.
    const trackingId = isTest ? null : getTrackingIdFromPayload(payload);
    const style = readPushStyle(payload.data);
    // An offer that has already ended isn't shown, and isn't an impression.
    if (style.type === "timer" && style.dismissOnExpire && style.endsAt <= Date.now()) {
      debugLog("timer push arrived after its end; not shown", trackingId);
      return Promise.resolve();
    }
    // Browsers show at most Notification.maxActions buttons (often 2; Safari shows none).
    const buttons = readPushButtons(payload.data).slice(0, root.Notification?.maxActions ?? 2);

    return root.registration
      .showNotification(payload.notification?.title || payload.data?.title || "", {
        // Every open tab forwards a foreground push here: one tag keeps it one notification.
        tag: payload.messageId || trackingId || (isTest ? "optikpi-test" : undefined),
        body: styledBody(payload.notification?.body || payload.data?.body || "", style),
        timestamp: style.type === "timer" ? style.endsAt : undefined,
        // OptiKPI's single push picture is an icon; `bannerImageUrl` is the large banner image.
        icon:
          payload.data?.imageUrl ||
          payload.data?.image ||
          payload.notification?.image ||
          payload.notification?.icon ||
          payload.data?.icon,
        // Chrome and Edge show it expanded; Safari ignores it. A carousel shows its first slide.
        image: payload.data?.bannerImageUrl || firstCarouselImage(payload.data) || undefined,
        actions: buttons.map((button, index) => ({
          action: `${BUTTON_ACTION_PREFIX}${index}`,
          title: button.label,
        })),
        data: {
          optikpi: true,
          url: resolveNotificationUrl(getUrlFromPayload(payload), origin()),
          trackingId: trackingId || "",
          trackClick: shouldTrackPushClick(payload),
          buttons,
        },
      })
      .then(() => sendTrackEvent(trackingId, "impression"));
  }

  /** Closes the copy Firebase drew itself for this message (its data holds `FCM_MSG`). */
  function closeFirebaseCopy(messageId) {
    return root.registration.getNotifications().then((notifications) =>
      notifications
        .filter((notification) => notification.data?.FCM_MSG?.fcmMessageId === messageId)
        .forEach((notification) => notification.close())
    );
  }

  /**
   * Whether Firebase's own copy of a push with a `notification` block shows all of it. It draws
   * only the notification fields: no buttons, carousel, push style, or the SDK's `data` images.
   */
  function isFullyDrawnByFirebase(payload) {
    const data = payload.data;
    return (
      readPushButtons(data).length === 0 &&
      !firstCarouselImage(data) &&
      !data?.imageUrl &&
      !data?.image &&
      !data?.bannerImageUrl &&
      readPushStyle(data).type === "plain"
    );
  }

  function onBackgroundMessage(payload) {
    // Not OptiKPI's: Firebase draws a `notification` block itself; data-only pushes are the site's.
    if (!isOptikpiPush(payload.data)) return undefined;
    debugLog("background push", payload.messageId, getTrackingIdFromPayload(payload));
    if (payload.notification && isFullyDrawnByFirebase(payload)) {
      return sendTrackEvent(getTrackingIdFromPayload(payload), "impression");
    }
    if (!payload.notification) return showPush(payload);
    return closeFirebaseCopy(payload.messageId).then(() => showPush(payload));
  }

  /** A button tap: `dismiss` only closes; the others count as the push's click. */
  function handleButton(notificationData, action) {
    const button = notificationData?.buttons?.[Number(action.slice(BUTTON_ACTION_PREFIX.length))];
    if (!button || button.type === "dismiss") return Promise.resolve();

    const trackingId = notificationData.trackingId || null;
    const target = pushButtonTarget(button);
    // Open first: a click may only open or focus a window right away; tracking can be slow.
    return Promise.all([
      target ? openNotificationUrl(target, trackingId) : undefined,
      sendTrackEvent(trackingId, "click"),
    ]);
  }

  /**
   * What a tap on a notification opens and tracks, or null for one that isn't a push (the host's
   * own notifications). Ours carry `optikpi`, `url`, `trackingId` and `trackClick`; one Firebase
   * drew itself keeps the push under `FCM_MSG`.
   */
  function tapDetails(notificationData, origin) {
    const firebasePayload = notificationData?.FCM_MSG;
    if (!firebasePayload) {
      if (!notificationData?.optikpi) return null;
      return {
        url: notificationData?.url,
        trackingId: notificationData?.trackingId || null,
        trackClick: Boolean(notificationData?.trackClick),
      };
    }
    // Firebase drew it for another sender (no OptiKPI tracking key): Firebase's handler opens it.
    if (!isOptikpiPush(firebasePayload.data)) return null;
    return {
      url: resolveNotificationUrl(getUrlFromPayload(firebasePayload), origin),
      trackingId: getTrackingIdFromPayload(firebasePayload),
      trackClick: shouldTrackPushClick(firebasePayload),
    };
  }

  function onNotificationClick(event) {
    const data = event.notification.data ?? {};
    const tap = tapDetails(data, origin());
    // Another notification of this worker (the host's own): leave it to the host's handler.
    if (!tap) return;
    // Firebase's own click handler only opens `fcmOptions.link` and tracks nothing. This handler is
    // added before Firebase's, so it takes over Firebase-drawn notifications too.
    if (data.FCM_MSG) event.stopImmediatePropagation();
    event.notification.close();

    if (event.action?.startsWith(BUTTON_ACTION_PREFIX)) {
      event.waitUntil(handleButton(data, event.action));
      return;
    }
    event.waitUntil(
      Promise.all([
        openNotificationUrl(tap.url, tap.trackingId),
        tap.trackClick ? sendTrackEvent(tap.trackingId, "click") : undefined,
      ])
    );
  }

  /**
   * Call once, at the top level of your service worker (browsers only register event handlers
   * added during its first run).
   */
  function init(options) {
    if (!options?.firebaseConfig) throw new Error("OptikpiPushSW.init: firebaseConfig is required");
    Object.assign(config, {
      debug: Boolean(options.debug),
      trackUrl: options.trackUrl ?? null,
      defaultPath: options.defaultPath ?? "/",
      appLinks: options.appLinks ?? {},
      customActionRoutes: options.customActionRoutes ?? {},
    });

    // Before Firebase loads: listeners run in the order they were added (see onNotificationClick).
    root.addEventListener("notificationclick", onNotificationClick);

    const version = options.firebaseVersion ?? FIREBASE_VERSION;
    root.importScripts(
      `https://www.gstatic.com/firebasejs/${version}/firebase-app-compat.js`,
      `https://www.gstatic.com/firebasejs/${version}/firebase-messaging-compat.js`
    );
    root.firebase.initializeApp(options.firebaseConfig);
    root.firebase.messaging().onBackgroundMessage(onBackgroundMessage);

    root.addEventListener("install", () => root.skipWaiting());
    root.addEventListener("activate", (event) =>
      event.waitUntil(Promise.all([root.clients.claim(), flushQueuedEvents()]))
    );
    root.addEventListener("message", (event) => {
      if (event.data?.type === "SKIP_WAITING") root.skipWaiting();
      if (event.data?.type === "OPTIKPI_SHOW_PUSH" && isOptikpiPush(event.data.payload?.data)) {
        debugLog("foreground push", event.data.payload.messageId);
        event.waitUntil(showPush(event.data.payload));
      }
      // showTestPush on the page: drawn like a real push, but nothing is reported.
      if (event.data?.type === "OPTIKPI_SHOW_TEST_PUSH" && event.data.payload) {
        event.waitUntil(showPush(event.data.payload, { isTest: true }));
      }
    });
    debugLog(`service worker SDK ${SDK_VERSION} ready; trackUrl:`, config.trackUrl);
  }

  const api = {
    init,
    readPushButtons,
    pushButtonTarget,
    resolveNotificationUrl,
    getUrlFromPayload,
    shouldTrackPushClick,
    getTrackingIdFromPayload,
    isOptikpiPush,
    readTimerEnd,
    firstCarouselImage,
    readPushStyle,
    progressText,
    timerText,
    styledBody,
    tapDetails,
    isFullyDrawnByFirebase,
    trackHeaders,
    version: SDK_VERSION,
  };
  root.OptikpiPushSW = api;
  if (typeof module !== "undefined") module.exports = api;
})(typeof self !== "undefined" ? self : globalThis);
