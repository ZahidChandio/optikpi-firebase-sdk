import test from "node:test";
import assert from "node:assert/strict";

import {
  CLICK,
  createTracker,
  IMPRESSION,
  isExpired,
  MAX_ATTEMPTS,
  MAX_PENDING,
  SENT_KEEP_MS,
} from "../src/tracker.js";
import { VERSION } from "../src/version.js";
import { fakeServer, memoryStorage } from "./helpers.js";

console.warn = () => {};
const config = { trackUrl: "https://op.example/track", trackingHeaders: { "x-env": "stage" } };

function setup() {
  const server = fakeServer();
  const storage = memoryStorage();
  let time = Date.UTC(2026, 11, 1);
  const tracker = (overrides = {}) =>
    createTracker({
      config,
      platform: "android",
      storage,
      fetchImpl: server.fetch,
      now: () => time,
      ...overrides,
    });
  return { server, storage, tracker, advance: (ms) => (time += ms) };
}

test("sends the report with the SDK version and the app headers", async () => {
  const { server, tracker } = setup();
  await tracker().track({ analyticsLabel: "t1" }, IMPRESSION);
  assert.deepEqual(server.reports, [{ trackingId: "t1", status: "impression", platform: "android" }]);
  assert.equal(server.headers[0]["x-sdk-version"], `optikpi_push-react-native/${VERSION}`);
  assert.equal(server.headers[0]["x-env"], "stage");
});

test("sends nothing without a tracking id or a trackUrl", async () => {
  const { server, tracker } = setup();
  await tracker().track({ title: "Hi" }, CLICK);
  await tracker({ config: { trackUrl: null } }).track({ analyticsLabel: "t1" }, CLICK);
  assert.deepEqual(server.reports, []);
});

test("reports each push and status once, also across instances", async () => {
  const { server, tracker } = setup();
  await tracker().track({ analyticsLabel: "t1" }, IMPRESSION);
  await tracker().track({ analyticsLabel: "t1" }, IMPRESSION);
  await tracker().track({ analyticsLabel: "t1" }, CLICK);
  assert.deepEqual(server.sent, ["impression_t1", "click_t1"]);
});

test("keeps a failed report and sends it after the next one that gets through", async () => {
  const { server, tracker } = setup();
  server.status = 503;
  const first = tracker();
  await first.track({ analyticsLabel: "t1" }, IMPRESSION);
  await first.track({ analyticsLabel: "t2" }, IMPRESSION);
  assert.deepEqual(server.sent, ["impression_t1", "impression_t2"]);
  server.status = 200;
  const second = tracker();
  await second.track({ analyticsLabel: "t3" }, IMPRESSION);
  assert.deepEqual(server.sent.slice(2), ["impression_t3", "impression_t1", "impression_t2"]);
  await second.flush();
  assert.equal(server.reports.length, 5);
});

test("a network error keeps the report", async () => {
  const { server, tracker } = setup();
  server.error = new Error("offline");
  await tracker().track({ analyticsLabel: "t1" }, IMPRESSION);
  server.error = null;
  await tracker().flush();
  assert.deepEqual(server.sent, ["impression_t1"]);
});

test("a kept report holds only its id, status and attempts", async () => {
  const { server, tracker, storage } = setup();
  server.status = 500;
  await tracker().track({ analyticsLabel: "t1", title: "Your bonus", body: "50 free spins" }, IMPRESSION);
  const kept = [...storage.map.entries()].filter(([key]) => key.startsWith("optikpi_push.pending."));
  assert.equal(kept.length, 1);
  assert.deepEqual(JSON.parse(kept[0][1]), { trackingId: "t1", status: "impression", attempts: 1 });
});

test("a kept report from an earlier version (with the whole push) is still sent", async () => {
  const { server, tracker, storage } = setup();
  storage.map.set(
    "optikpi_push.pending.impression_t9",
    JSON.stringify({ status: "impression", attempt: 2, data: { analyticsLabel: "t9", title: "Hi" } })
  );
  await tracker().flush();
  assert.deepEqual(server.sent, ["impression_t9"]);
});

test("drops a report after its last attempt", async () => {
  const { server, tracker } = setup();
  server.status = 500;
  const t = tracker();
  await t.track({ analyticsLabel: "t1" }, IMPRESSION);
  for (let i = 1; i < MAX_ATTEMPTS; i++) await t.flush();
  assert.equal(server.reports.length, MAX_ATTEMPTS);
  await t.flush();
  assert.equal(server.reports.length, MAX_ATTEMPTS);
});

test("keeps at most MAX_PENDING failed reports", async () => {
  const { server, tracker } = setup();
  server.status = 500;
  const t = tracker();
  for (let i = 0; i <= MAX_PENDING; i++) await t.track({ analyticsLabel: `p${i}` }, IMPRESSION);
  server.status = 200;
  server.reports.length = 0;
  await t.flush();
  assert.equal(server.reports.length, MAX_PENDING);
  assert.ok(!server.sent.includes(`impression_p${MAX_PENDING}`));
});

test("forgets a sent report after 30 days", async () => {
  const { server, tracker, advance } = setup();
  await tracker().track({ analyticsLabel: "t1" }, IMPRESSION);
  advance(SENT_KEEP_MS + 60000);
  const later = tracker();
  await later.flush();
  await later.track({ analyticsLabel: "t1" }, IMPRESSION);
  assert.deepEqual(server.sent, ["impression_t1", "impression_t1"]);
});

test("isExpired", () => {
  assert.equal(isExpired("0", SENT_KEEP_MS), false);
  assert.equal(isExpired("0", SENT_KEEP_MS + 1), true);
  assert.equal(isExpired("not a time", 0), true);
  assert.equal(isExpired(null, 0), true);
});

test("sends the push's reportFields with the report, also when resent", async () => {
  const { server, storage, tracker } = setup();
  const reporting = { config: { ...config, reportFields: ["environment", "missing"] } };
  server.status = 503;
  await tracker(reporting).track({ analyticsLabel: "t1", environment: "PROD", title: "Hi" }, IMPRESSION);
  const kept = [...storage.map.values()].map((raw) => JSON.parse(raw));
  assert.deepEqual(kept, [{ trackingId: "t1", status: "impression", attempts: 1, fields: { environment: "PROD" } }]);
  server.status = 200;
  await tracker(reporting).flush();
  assert.deepEqual(server.reports.at(-1), { environment: "PROD", trackingId: "t1", status: "impression", platform: "android" });
});
