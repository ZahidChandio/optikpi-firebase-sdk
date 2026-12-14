import { trackingId as readTrackingId } from "./payload.js";
import { VERSION } from "./version.js";
import { debug, warn } from "./log.js";
import { readItems, removeItems } from "./storage.js";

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
 * A kept report holds only its tracking id, status, attempts and the push's `reportFields`; it's
 * saved before the send, so a report survives the app being closed mid-send.
 *
 * `storage` has AsyncStorage's getItem, setItem, removeItem and getAllKeys (and uses multiGet and
 * multiRemove when it has them).
 */
/** What a kept report holds: no title, body or other push content beyond `reportFields`. */
export function pendingEntry(trackingId, status, attempts, fields = {}) {
  const entry = { trackingId, status, attempts };
  if (Object.keys(fields).length > 0) entry.fields = fields;
  return JSON.stringify(entry);
}

/** The push's `keys` that hold text, sent in the report as they were in the push. */
export function reportedFields(data, keys = []) {
  const fields = {};
  for (const key of keys) {
    const value = data?.[key];
    if (typeof value === "string" && value !== "") fields[key] = value;
  }
  return fields;
}

/** Fields of a kept report: only text values. */
function keptFields(value) {
  if (!value || typeof value !== "object") return {};
  return Object.fromEntries(Object.entries(value).filter(([, text]) => typeof text === "string"));
}

export function createTracker({ config, platform, storage, fetchImpl = fetch, now = Date.now }) {
  let queue = Promise.resolve();

  function enqueue(work) {
    const next = queue.then(work).catch((error) => warn(`Tracking error: ${error}`));
    queue = next;
    return next;
  }

  async function send(id, status, fields) {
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
        body: JSON.stringify({ ...fields, trackingId: id, status, platform }),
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
  async function deliver(id, status, attempt, fields) {
    const key = `${status}_${id}`;
    if ((await storage.getItem(SENT_PREFIX + key)) != null) {
      await storage.removeItem(PENDING_PREFIX + key);
      return true;
    }
    const wasKept = (await storage.getItem(PENDING_PREFIX + key)) != null;
    const isKept =
      attempt < MAX_ATTEMPTS && (wasKept || (await pendingKeys()).length < MAX_PENDING);
    if (isKept) {
      await storage.setItem(PENDING_PREFIX + key, pendingEntry(id, status, attempt, fields));
    } else if (wasKept) {
      await storage.removeItem(PENDING_PREFIX + key);
    }
    if (await send(id, status, fields)) {
      await storage.setItem(SENT_PREFIX + key, String(now()));
      if (isKept) await storage.removeItem(PENDING_PREFIX + key);
      debug(`${status} sent for ${id}`);
      return true;
    }
    if (!isKept) warn(`${status} for ${id} dropped after ${attempt} tries`);
    return false;
  }

  async function sendPending(skipKey) {
    const keys = (await pendingKeys()).filter((key) => key.slice(PENDING_PREFIX.length) !== skipKey);
    for (const [storageKey, raw] of await readItems(storage, keys)) {
      let entry;
      try {
        entry = JSON.parse(raw);
      } catch {
        entry = null;
      }
      // Entries from before 0.1.0's last change held the whole push as `data`.
      const id =
        entry && (typeof entry.trackingId === "string" ? entry.trackingId : readTrackingId(entry.data));
      if (!id || typeof entry.status !== "string") {
        await storage.removeItem(storageKey);
        continue;
      }
      const tries = entry.attempts ?? entry.attempt;
      const attempt = Number.isInteger(tries) ? tries : 1;
      // The endpoint is down again: the rest wait for the next report or start.
      if (!(await deliver(id, entry.status, attempt + 1, keptFields(entry.fields)))) return;
    }
  }

  async function forgetOldSent() {
    const time = now();
    const keys = (await storage.getAllKeys()).filter((key) => key.startsWith(SENT_PREFIX));
    const expired = (await readItems(storage, keys))
      .filter(([, sentAt]) => isExpired(sentAt, time))
      .map(([key]) => key);
    await removeItems(storage, expired);
  }

  return {
    /** Sends a report for `data`; resolves once it's sent or kept for later. */
    track(data, status) {
      const id = readTrackingId(data);
      if (!id || !config.trackUrl) return Promise.resolve();
      return enqueue(async () => {
        const fields = reportedFields(data, config.reportFields);
        if (await deliver(id, status, 1, fields)) await sendPending(`${status}_${id}`);
      });
    },
    /** Sends kept reports, and forgets sent reports older than 30 days. */
    flush() {
      const forget = enqueue(forgetOldSent);
      return config.trackUrl ? enqueue(() => sendPending(null)) : forget;
    },
  };
}
