// Reads an OptiKPI push's FCM data, as contract/push-payload.md describes. Pure: no React Native
// imports, so node --test runs the shared contract fixtures against it.

/** Android shows at most 3 notification actions. */
export const MAX_BUTTONS = 3;
/** At most this many carousel images are used. */
export const MAX_CAROUSEL_IMAGES = 5;

const DEFAULT_CAROUSEL_INTERVAL_MS = 3000;
const BUTTON_TYPES = new Set(["deeplink", "url", "dismiss", "custom"]);
const NUMBER = /^-?\d+(\.\d+)?$/;
const DIGITS = /^\d+$/;
const TRACKING_KEYS = [
  "analyticsLabel",
  "analytics_label",
  "google.analytics.label",
  "gcm.analytics_label",
  "trackingId",
  "notification_id",
];

/** FCM data values are strings; anything else is turned into one. */
export function toStringMap(data) {
  const out = {};
  for (const [key, value] of Object.entries(data ?? {})) {
    if (value == null) continue;
    out[key] = typeof value === "string" ? value : JSON.stringify(value);
  }
  return out;
}

/** The trimmed value of `key`, or null when it's missing or blank. */
export function read(data, key) {
  const value = data?.[key];
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  return trimmed === "" ? null : trimmed;
}

function first(...values) {
  return values.find((value) => value != null) ?? null;
}

/** The id sent with impression and click: the analytics label, else `notification_id`. */
export function trackingId(data) {
  return first(...TRACKING_KEYS.map((key) => read(data, key)));
}

/**
 * True for a push OptiKPI sent: it has a tracking id or OptiKPI's `optikpiKey`. The SDK leaves
 * every other push (the app's own backend, another CRM) to the app.
 */
export function isOptikpiPush(data) {
  return trackingId(data) != null || read(data, "optikpiKey") != null;
}

/** The data without its tracking ids, so nothing is reported for it (test pushes). */
export function withoutTrackingIds(data) {
  const copy = { ...data };
  for (const key of TRACKING_KEYS) delete copy[key];
  return copy;
}

export function title(data) {
  return read(data, "title");
}

/** `message` or `body`, with `supplemental` under it (except on betting pushes). */
export function body(data) {
  const primary = first(read(data, "message"), read(data, "body"));
  const isBetting = read(data, "type")?.toLowerCase() === "betting";
  const supplemental = isBetting ? null : read(data, "supplemental");
  if (primary != null && supplemental != null) return `${primary}\n${supplemental}`;
  return primary ?? supplemental;
}

/** True for an http(s) URL with a host. */
export function isWebUrl(value) {
  return webUrlOrNull(value) != null;
}

function webUrlOrNull(value) {
  if (typeof value !== "string" || value === "") return null;
  // A strict check: "https//host" and "javascript:…" aren't links.
  const match = /^(https?):\/\/([^/?#\s]+)/i.exec(value);
  if (!match || /\s/.test(value)) return null;
  return value;
}

/** The picture, drawn as the notification's large icon. http(s) only. */
export function imageUrl(data) {
  return webUrlOrNull(first(read(data, "imageUrl"), read(data, "image")));
}

/** The banner shown when the notification is expanded; else the first carousel image. */
export function bannerUrl(data) {
  return webUrlOrNull(read(data, "bannerImageUrl")) ?? firstCarouselImage(data);
}

export function firstCarouselImage(data) {
  return carouselImages(data)[0] ?? null;
}

function carousel(data) {
  const raw = read(data, "carousel");
  if (raw == null) return null;
  try {
    const value = JSON.parse(raw);
    return value && typeof value === "object" && !Array.isArray(value) ? value : null;
  } catch {
    return null;
  }
}

/** The carousel's first MAX_CAROUSEL_IMAGES http(s) images. */
export function carouselImages(data) {
  const images = carousel(data)?.images;
  if (!Array.isArray(images)) return [];
  const urls = [];
  for (const image of images) {
    if (urls.length >= MAX_CAROUSEL_IMAGES) break;
    const url = webUrlOrNull(typeof image === "string" ? image.trim() : null);
    if (url) urls.push(url);
  }
  return urls;
}

function carouselInterval(data) {
  const raw = carousel(data)?.intervalMs;
  const interval = raw == null ? null : numberOrNull(String(raw).trim());
  return Math.round(Math.min(10000, Math.max(1000, interval ?? DEFAULT_CAROUSEL_INTERVAL_MS)));
}

function numberOrNull(value) {
  return typeof value === "string" && NUMBER.test(value) ? Number(value) : null;
}

const PLAIN = Object.freeze({
  type: "plain",
  endsAt: null,
  dismissOnExpire: true,
  progressValue: null,
  progressMax: null,
  images: [],
  intervalMs: null,
});

/** The push's style; a style whose fields are missing or unusable is `plain`. */
export function pushStyle(data) {
  const images = carouselImages(data);
  const type =
    styleType(read(data, "notification_type")) ??
    styleType(read(data, "style")) ??
    (images.length >= 2 ? "carousel" : "plain");

  if (type === "timer") {
    const endsAt = timerEnd(first(read(data, "timer_end_at"), read(data, "timerEndsAt")));
    if (endsAt != null) {
      const dismiss = read(data, "dismiss_on_expire")?.toLowerCase();
      return { ...PLAIN, type, endsAt, dismissOnExpire: dismiss !== "false" && dismiss !== "0" };
    }
  } else if (type === "progress") {
    const value = numberOrNull(first(read(data, "progress_current"), read(data, "progressValue")));
    const rawMax = first(read(data, "progress_max"), read(data, "progressMax"));
    const max = rawMax == null ? 100 : numberOrNull(rawMax);
    if (value != null && max != null && max > 0) {
      return { ...PLAIN, type, progressValue: Math.min(max, Math.max(0, value)), progressMax: max };
    }
  } else if (type === "carousel") {
    if (images.length >= 2) return { ...PLAIN, type, images, intervalMs: carouselInterval(data) };
  } else if (type === "bannerOverlay") {
    if (bannerUrl(data) != null) return { ...PLAIN, type };
  }
  return { ...PLAIN };
}

function styleType(requested) {
  switch (requested?.toLowerCase()) {
    case "timer":
      return "timer";
    case "progress":
    case "progress_bar":
      return "progress";
    case "carousel":
      return "carousel";
    case "banneroverlay":
      return "bannerOverlay";
    default:
      return null;
  }
}

const ISO_TIME =
  /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|z|([+-])(\d{2}):?(\d{2}))$/;

/**
 * The timer's end in epoch milliseconds: epoch milliseconds or seconds (digits only, at most 13;
 * fewer than 12 means seconds), or an ISO 8601 time with `Z` or an offset. Else null.
 */
export function timerEnd(end) {
  if (end == null) return null;
  if (DIGITS.test(end)) {
    if (end.length > 13) return null;
    const value = Number(end);
    return end.length < 12 ? value * 1000 : value;
  }
  const match = ISO_TIME.exec(end);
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

/** True for a path inside the app (`/…`, not `//host`). */
export function isAppPath(value) {
  return typeof value === "string" && value.startsWith("/") && !value.startsWith("//");
}

/** `▰▰▰▰▰▰▱▱▱▱ 60%`: 10 cells, then the percentage (where there's no progress bar). */
export function progressText(value, max) {
  const ratio = Math.min(1, Math.max(0, value / max));
  const filled = Math.round(ratio * 10);
  let cells = "";
  for (let i = 0; i < 10; i++) cells += i < filled ? "▰" : "▱";
  return `${cells} ${Math.round(ratio * 100)}%`;
}

/** `timerLabel` with `{time}` replaced by the end's local clock time, or null without a label. */
export function timerText(label, endsAt) {
  const text = typeof label === "string" ? label.trim() : "";
  if (!text) return null;
  const end = new Date(endsAt);
  const two = (n) => String(n).padStart(2, "0");
  return text.replace(/\{time\}/g, `${two(end.getHours())}:${two(end.getMinutes())}`);
}

/** The body plus the style's text line, for platforms that can't draw the style (iOS). */
export function styledBody(text, style, data) {
  let extra = null;
  if (style.type === "progress") extra = progressText(style.progressValue, style.progressMax);
  if (style.type === "timer") extra = timerText(data?.timerLabel, style.endsAt);
  if (!extra) return text;
  return text ? `${text}\n${extra}` : extra;
}

/** Where a tap on the notification goes: a path, an http(s) URL, or null (just opens the app). */
export function tapTarget(data) {
  return (
    [read(data, "url"), read(data, "click_action"), read(data, "clickLink"), read(data, "ctaLink")].find(
      (value) => value != null && isSafeTarget(value)
    ) ?? null
  );
}

/** Schemes a tap or button must never open: they run code or reach into the device. */
const UNSAFE_SCHEMES = new Set(["javascript", "data", "vbscript", "file", "blob", "about", "intent", "content"]);

/**
 * False for a target the SDK won't open: an unsafe scheme, or `//host` (a link to another
 * site that looks like a path).
 */
export function isSafeTarget(value) {
  if (value.startsWith("//") || value.startsWith("\\")) return false;
  const scheme = /^([a-z][a-z0-9+.-]*):/i.exec(value)?.[1];
  return scheme == null || !UNSAFE_SCHEMES.has(scheme.toLowerCase());
}

/** A tap that opens OptiKPI's campaign redirect (`clickLink`, `ctaLink`) is counted there. */
export function shouldTrackTapClick(data) {
  const target = tapTarget(data);
  return target == null || (target !== read(data, "clickLink") && target !== read(data, "ctaLink"));
}

function asString(value) {
  if (typeof value === "string") return value;
  if (typeof value === "number" || typeof value === "boolean") return String(value);
  return "";
}

/** The push's buttons, in order (at most 3); entries without a label or known type are dropped. */
export function buttons(data) {
  const raw = read(data, "buttons");
  if (raw == null) return [];
  let items;
  try {
    items = JSON.parse(raw);
  } catch {
    return [];
  }
  if (!Array.isArray(items)) return [];
  const result = [];
  for (const item of items) {
    if (result.length >= MAX_BUTTONS) break;
    if (!item || typeof item !== "object") continue;
    const action = item.action && typeof item.action === "object" ? item.action : null;
    const label = asString(item.label).trim();
    const type = action ? asString(action.type) : "";
    if (!label || !BUTTON_TYPES.has(type)) continue;
    const customData = {};
    if (Array.isArray(action.customData)) {
      for (const entry of action.customData) {
        const key = entry && typeof entry === "object" ? asString(entry.key) : "";
        if (key) customData[key] = asString(entry.value);
      }
    }
    result.push({ label, type, value: asString(action.value).trim(), customData });
  }
  return result;
}

/** Where a button leads: a path, an http(s) URL, or null (only closes). */
export function buttonTarget(button, { appLinks = {}, customActionRoutes = {} } = {}) {
  switch (button.type) {
    case "deeplink":
      return deepLinkTarget(button.value, appLinks);
    case "url":
      return isWebUrl(button.value) ? button.value : null;
    case "custom": {
      const type = (button.customData.type ?? "").trim();
      if (type === "openHtmlLink") {
        const link = (button.customData.supplemental ?? "").trim();
        return isWebUrl(link) ? link : null;
      }
      return Object.prototype.hasOwnProperty.call(customActionRoutes, type)
        ? customActionRoutes[type]
        : null;
    }
    default:
      return null;
  }
}

function deepLinkTarget(link, appLinks) {
  if (!link || !isSafeTarget(link)) return null;
  if ((link.startsWith("/") && !link.startsWith("//")) || isWebUrl(link)) return link;
  // scheme://host/path (React Native's URL lacks some parts, so it's parsed here).
  const match = /^([a-z][a-z0-9+.-]*):\/\/([^/?#]*)([^?#]*)/i.exec(link);
  if (!match) return null;
  const [, scheme, host, path] = match;
  if (scheme.toLowerCase() === "app" && host) {
    const name = host.toLowerCase();
    return Object.prototype.hasOwnProperty.call(appLinks, name) ? appLinks[name] : null;
  }
  return path || null;
}
