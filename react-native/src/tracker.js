import { trackingId as readTrackingId } from "./payload.js";
import { VERSION } from "./version.js";
import { debug, warn } from "./log.js";

export const IMPRESSION = "impression";
export const CLICK = "click";
/** A kept report is dropped after this many failed sends, or when this many are waiting. */
export const MAX_ATTEMPTS = 10;
export const MAX_PENDING = 100;
/** How long a sent report is remembered, so a re-delivered push isn't reported twice. */
export const SENT_KEEP_MS = 30 * 24 * 60 * 60 * 1000;
const TIMEOUT_MS = 10000;
const SENT_PREFIX = "optikpi_push.sent.";
const PENDING_PREFIX = "optikpi_push.pending.";

/** A sent report's entry holds its send time; anything else isn't one of ours. */
export function isExpired(sentAt, now) {
  const time = sentAt == null || sentAt === "" ? NaN : Number(sentAt);
  return !Number.isFinite(time) || now - time > SENT_KEEP_MS;
}

/**
 * Reports impression and click to the app's tracking URL, once per push and status (remembered
 * across restarts). A report that fails is kept and sent again after the next report that gets
 * through, or at the next start; OptiKPI counts each trackingId + status once, so a resend is
 * safe. Each report is its own storage key, so a headless task and the app never overwrite each
 * other's entries.
 *
 * `storage` has AsyncStorage's getItem, setItem, removeItem and getAllKeys.
 */
export function createTracker({ config, platform, storage, fetchImpl = fetch, now = Date.now }) {
  let queue = Promise.resolve();

  function enqueue(work) {
    const next = queue.then(work).catch((error) => warn(`Tracking error: ${error}`));
    queue = next;
    return next;
  }

  async function send(id, status) {
    const controller = typeof AbortController === "function" ? new AbortController() : null;
    const timer = controller && setTimeout(() => controller.abort(), TIMEOUT_MS);
    try {
      const response = await fetchImpl(config.trackUrl, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-sdk-version": `optikpi_push-react-native/${VERSION}`,
          ...config.trackingHeaders,
        },
        body: JSON.stringify({ trackingId: id, status, platform }),
        signal: controller?.signal,
      });
      if (response.ok) return true;
      warn(`${status} tracking failed: HTTP ${response.status}`);
    } catch (error) {
      warn(`${status} tracking error: ${error?.message ?? error}`);
    } finally {
      if (timer) clearTimeout(timer);
    }
    return false;
  }

  async function pendingKeys() {
    return (await storage.getAllKeys()).filter((key) => key.startsWith(PENDING_PREFIX));
  }

  /** True when the report is sent (now or earlier). */
  async function deliver(data, id, status, attempt) {
    const key = `${status}_${id}`;
    if ((await storage.getItem(SENT_PREFIX + key)) != null) {
      await storage.removeItem(PENDING_PREFIX + key);
      return true;
    }
    if (await send(id, status)) {
      await storage.setItem(SENT_PREFIX + key, String(now()));
      await storage.removeItem(PENDING_PREFIX + key);
      debug(`${status} sent for ${id}`);
      return true;
    }
    const isKept = (await storage.getItem(PENDING_PREFIX + key)) != null;
    if (attempt >= MAX_ATTEMPTS || (!isKept && (await pendingKeys()).length >= MAX_PENDING)) {
      await storage.removeItem(PENDING_PREFIX + key);
      warn(`${status} for ${id} dropped after ${attempt} tries`);
      return false;
    }
    await storage.setItem(PENDING_PREFIX + key, JSON.stringify({ status, attempt, data }));
    return false;
  }

  async function sendPending(skipKey) {
    for (const storageKey of await pendingKeys()) {
      const key = storageKey.slice(PENDING_PREFIX.length);
      if (key === skipKey) continue;
      let entry;
      try {
        entry = JSON.parse(await storage.getItem(storageKey));
      } catch {
        entry = null;
      }
      const id = entry && readTrackingId(entry.data);
      if (!id || typeof entry.status !== "string") {
        await storage.removeItem(storageKey);
        continue;
      }
      const attempt = Number.isInteger(entry.attempt) ? entry.attempt : 1;
      // The endpoint is down again: the rest wait for the next report or start.
      if (!(await deliver(entry.data, id, entry.status, attempt + 1))) return;
    }
  }

  async function forgetOldSent() {
    const time = now();
    for (const key of await storage.getAllKeys()) {
      if (key.startsWith(SENT_PREFIX) && isExpired(await storage.getItem(key), time)) {
        await storage.removeItem(key);
      }
    }
  }

  return {
    /** Sends a report for `data`; resolves once it's sent or kept for later. */
    track(data, status) {
      const id = readTrackingId(data);
      if (!id || !config.trackUrl) return Promise.resolve();
      return enqueue(async () => {
        if (await deliver(data, id, status, 1)) await sendPending(`${status}_${id}`);
      });
    },
    /** Sends kept reports, and forgets sent reports older than 30 days. */
    flush() {
      const forget = enqueue(forgetOldSent);
      return config.trackUrl ? enqueue(() => sendPending(null)) : forget;
    },
  };
}
