// Runs the payload cases every push SDK shares: ../../contract/fixtures/payload-cases.json.
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const context = { URL, JSON, console };
vm.runInNewContext(fs.readFileSync(path.join(__dirname, "../optikpi-push-sw.js"), "utf8"), context);
const sw = context.OptikpiPushSW;
const plain = (value) => JSON.parse(JSON.stringify(value));
const orNull = (value) => (value === undefined ? null : value);

const cases = JSON.parse(
  fs.readFileSync(path.join(__dirname, "../../contract/fixtures/payload-cases.json"), "utf8")
);

test("contract: buttons", () => {
  for (const { name, data, expected } of cases.buttons) {
    assert.deepEqual(plain(sw.readPushButtons(data)), expected, name);
  }
});

test("contract: button targets", () => {
  const { appLinks, customActionRoutes } = cases.buttonTargets;
  for (const { action, expected } of cases.buttonTargets.cases) {
    const data = { buttons: JSON.stringify([{ label: "b", action }]) };
    const [button] = sw.readPushButtons(data);
    assert.equal(
      orNull(sw.pushButtonTarget(button, { appLinks, customActionRoutes })),
      expected,
      JSON.stringify(action)
    );
  }
});

test("contract: tap target", () => {
  for (const { data, expected } of cases.tapTarget) {
    assert.equal(orNull(sw.getUrlFromPayload({ data })), expected, JSON.stringify(data));
  }
});

test("contract: whether a tap counts as a click", () => {
  for (const { name, data, expected } of cases.trackTapClick) {
    assert.equal(sw.shouldTrackPushClick({ data }), expected, name);
  }
});

test("contract: tracking id", () => {
  for (const { data, expected } of cases.trackingId) {
    assert.equal(orNull(sw.getTrackingIdFromPayload({ data })), expected, JSON.stringify(data));
  }
});

test("contract: first carousel image", () => {
  for (const { data, expected } of cases.carouselImage) {
    assert.equal(orNull(sw.firstCarouselImage(data)), expected, JSON.stringify(data));
  }
});

test("contract: push style", () => {
  for (const { name, data, expected } of cases.pushStyle) {
    const style = plain(sw.readPushStyle(data));
    // dismissOnExpire is checked where a case names it (it's true by default).
    if (!("dismissOnExpire" in expected)) delete style.dismissOnExpire;
    assert.deepEqual(style, expected, name);
  }
});

test("contract: whether a push is OptiKPI's", () => {
  for (const { data, expected } of cases.isOptikpiPush) {
    assert.equal(sw.isOptikpiPush(data), expected, JSON.stringify(data));
  }
});

test("contract: progress text", () => {
  for (const { value, max, expected } of cases.progressText) {
    assert.equal(sw.progressText(value, max), expected, `${value}/${max}`);
  }
});
