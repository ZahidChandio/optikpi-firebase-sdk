import test from "node:test";
import assert from "node:assert/strict";

import * as payload from "../src/payload.js";

test("body: message or body, with supplemental under it except on betting pushes", () => {
  assert.equal(payload.body({ message: "A", body: "B", supplemental: "C" }), "A\nC");
  assert.equal(payload.body({ body: "B", supplemental: "/bets", type: "Betting" }), "B");
  assert.equal(payload.body({ supplemental: "C" }), "C");
  assert.equal(payload.body({}), null);
});

test("images: http(s) only; the banner falls back to the first carousel image", () => {
  assert.equal(payload.imageUrl({ image: "https://img/a.png" }), "https://img/a.png");
  assert.equal(payload.imageUrl({ imageUrl: "javascript:alert(1)" }), null);
  const carousel = JSON.stringify({ images: ["https://img/1.png"] });
  assert.equal(payload.bannerUrl({ carousel }), "https://img/1.png");
  assert.equal(payload.bannerUrl({ bannerImageUrl: "https://img/b.png", carousel }), "https://img/b.png");
});

test("styledBody adds the style's text line", () => {
  const progress = { notification_type: "progress_bar", progress_current: "60" };
  assert.equal(payload.styledBody("Hi", payload.pushStyle(progress)), "Hi\n▰▰▰▰▰▰▱▱▱▱ 60%");
  const timer = { notification_type: "timer", timer_end_at: "1767225600000" };
  assert.match(payload.styledBody(null, payload.pushStyle(timer)), /^⏱ \d\d:\d\d$/);
});

test("toStringMap and withoutTrackingIds", () => {
  assert.deepEqual(payload.toStringMap({ a: "x", b: 2, c: null, d: { e: 1 } }), {
    a: "x",
    b: "2",
    d: '{"e":1}',
  });
  assert.deepEqual(payload.withoutTrackingIds({ analyticsLabel: "t", trackingId: "u", title: "Hi" }), {
    title: "Hi",
  });
});
