import test from "node:test";
import assert from "node:assert/strict";

import { buttonIndexOf, handleTap } from "../src/taps.js";
import { createTracker } from "../src/tracker.js";
import { fakeServer, memoryStorage } from "./helpers.js";

const config = {
  trackUrl: "https://op.example/track",
  appLinks: { deposit: "/wallet/deposit" },
  customActionRoutes: { wallet: "/wallet" },
};
const buttons = JSON.stringify([
  { label: "Deposit", action: { type: "deeplink", value: "app://deposit" } },
  { label: "Later", action: { type: "dismiss" } },
]);

function tap(data, buttonIndex) {
  const server = fakeServer();
  const tracker = createTracker({
    config,
    platform: "ios",
    storage: memoryStorage(),
    fetchImpl: server.fetch,
  });
  const { target, reports } = handleTap({ data, config, tracker, buttonIndex });
  return reports.then(() => ({ target, server }));
}

test("a tap opens the tap target and counts as impression and click", async () => {
  const { target, server } = await tap({ analyticsLabel: "t1", url: "/games" });
  assert.equal(target, "/games");
  assert.deepEqual(server.sent, ["impression_t1", "click_t1"]);
});

test("a tap on the campaign link isn't counted as a click again", async () => {
  const { target, server } = await tap({ analyticsLabel: "t1", clickLink: "https://r.example/x" });
  assert.equal(target, "https://r.example/x");
  assert.deepEqual(server.sent, ["impression_t1"]);
});

test("a button opens its target and counts as a click", async () => {
  const { target, server } = await tap({ analyticsLabel: "t1", buttons }, 0);
  assert.equal(target, "/wallet/deposit");
  assert.deepEqual(server.sent, ["impression_t1", "click_t1"]);
});

test("a dismiss button and an unknown index only close", async () => {
  for (const index of [1, 7]) {
    const { target, server } = await tap({ analyticsLabel: "t1", buttons }, index);
    assert.equal(target, null);
    assert.deepEqual(server.sent, ["impression_t1"]);
  }
});

test("the target is known before any report is sent", () => {
  const server = fakeServer();
  let release;
  const blocked = new Promise((resolve) => (release = resolve));
  const tracker = createTracker({
    config,
    platform: "android",
    storage: memoryStorage(),
    fetchImpl: async (...args) => {
      await blocked;
      return server.fetch(...args);
    },
  });
  const { target, reports } = handleTap({ data: { analyticsLabel: "t1", url: "/games" }, config, tracker });
  assert.equal(target, "/games");
  assert.deepEqual(server.sent, []);
  release();
  return reports;
});

test("buttonIndexOf", () => {
  assert.equal(buttonIndexOf("optikpi_button_2"), 2);
  assert.equal(buttonIndexOf("default"), null);
  assert.equal(buttonIndexOf("optikpi_button_x"), null);
  assert.equal(buttonIndexOf(undefined), null);
});
