// Runs the payload cases every push SDK shares: ../../contract/fixtures/payload-cases.json.
import test from "node:test";
import assert from "node:assert/strict";

import * as payload from "../src/payload.js";
import { cases } from "./helpers.js";

test("contract: buttons", () => {
  for (const { name, data, expected } of cases.buttons) {
    assert.deepEqual(payload.buttons(data), expected, name);
  }
});

test("contract: button targets", () => {
  const { appLinks, customActionRoutes } = cases.buttonTargets;
  for (const { action, expected } of cases.buttonTargets.cases) {
    const [button] = payload.buttons({ buttons: JSON.stringify([{ label: "b", action }]) });
    assert.equal(
      payload.buttonTarget(button, { appLinks, customActionRoutes }),
      expected,
      JSON.stringify(action)
    );
  }
});

test("contract: tap target", () => {
  for (const { data, expected } of cases.tapTarget) {
    assert.equal(payload.tapTarget(data), expected, JSON.stringify(data));
  }
});

test("contract: whether a tap counts as a click", () => {
  for (const { name, data, expected } of cases.trackTapClick) {
    assert.equal(payload.shouldTrackTapClick(data), expected, name);
  }
});

test("contract: tracking id", () => {
  for (const { data, expected } of cases.trackingId) {
    assert.equal(payload.trackingId(data), expected, JSON.stringify(data));
  }
});

test("contract: carousel image", () => {
  for (const { data, expected } of cases.carouselImage) {
    assert.equal(payload.firstCarouselImage(data), expected, JSON.stringify(data));
  }
});

test("contract: whether a push is OptiKPI's", () => {
  for (const { data, expected } of cases.isOptikpiPush) {
    assert.equal(payload.isOptikpiPush(data), expected, JSON.stringify(data));
  }
});

test("contract: push style", () => {
  for (const { name, data, expected } of cases.pushStyle) {
    const style = payload.pushStyle(data);
    // dismissOnExpire is checked where a case names it (it's true by default).
    if (!("dismissOnExpire" in expected)) delete style.dismissOnExpire;
    assert.deepEqual(style, expected, name);
  }
});

test("contract: progress text", () => {
  for (const { value, max, expected } of cases.progressText) {
    assert.equal(payload.progressText(value, max), expected, `${value} of ${max}`);
  }
});
