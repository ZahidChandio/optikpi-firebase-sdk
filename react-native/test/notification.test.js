import test from "node:test";
import assert from "node:assert/strict";

import {
  buildNotification,
  CHANNEL_ID,
  DATA_KEY,
  PROGRESS_SCALE,
  readNotificationData,
} from "../src/notification.js";

const notifee = {
  AndroidImportance: { HIGH: 4 },
  AndroidStyle: { BIGPICTURE: 0, BIGTEXT: 1 },
};
const config = { androidSmallIcon: "ic_push" };
const now = 1767225000000;

function build(data, extra = {}) {
  return buildNotification({
    id: "n1",
    data,
    title: "Hi",
    body: "Body",
    imageUrl: null,
    config,
    platform: "android",
    now,
    notifee,
    ...extra,
  });
}

test("a plain push: channel, icon, text style and the data for the tap", () => {
  const n = build({ url: "/games" });
  assert.equal(n.android.channelId, CHANNEL_ID);
  assert.equal(n.android.smallIcon, "ic_push");
  assert.deepEqual(n.android.style, { type: 1, text: "Body" });
  assert.deepEqual(n.android.actions, []);
  assert.deepEqual(readNotificationData(n), { url: "/games" });
});

test("no text, or a timer that has ended: not shown", () => {
  assert.equal(build({}, { title: null, body: null }), null);
  assert.equal(build({ notification_type: "timer", timer_end_at: String(now - 1) }), null);
});

test("a timer push kept after its end is still shown, without a timeout", () => {
  const n = build({ notification_type: "timer", timer_end_at: String(now - 1), dismiss_on_expire: "false" });
  assert.equal(n.android.showChronometer, true);
  assert.equal(n.android.timeoutAfter, undefined);
});

test("a timer push counts down and is removed at its end", () => {
  const n = build({ notification_type: "timer", timer_end_at: "1767225600000" });
  assert.equal(n.android.timestamp, 1767225600000);
  assert.equal(n.android.showChronometer, true);
  assert.equal(n.android.chronometerDirection, "down");
  assert.equal(n.android.timeoutAfter, 600000);
});

test("a progress push shows a bar on Android and a text bar on iOS", () => {
  const data = { notification_type: "progress_bar", progress_current: "3", progress_max: "4" };
  assert.deepEqual(build(data).android.progress, { max: PROGRESS_SCALE, current: 750 });
  assert.equal(build(data, { platform: "ios" }).body, "Body\n▰▰▰▰▰▰▰▰▱▱ 75%");
});

test("an indeterminate progress push shows a moving bar and no text bar", () => {
  const data = { notification_type: "progress_bar", progress_direction: "indeterminate" };
  assert.deepEqual(build(data).android.progress, { indeterminate: true });
  assert.equal(build(data, { platform: "ios" }).body, "Body");
});

test("banner and picture", () => {
  const n = build(
    { bannerImageUrl: "https://img/b.png" },
    { imageUrl: "https://img/i.png" }
  );
  assert.deepEqual(n.android.style, { type: 0, picture: "https://img/b.png" });
  assert.equal(n.android.largeIcon, "https://img/i.png");
});

test("buttons: a dismiss button doesn't open the app", () => {
  const buttons = JSON.stringify([
    { label: "Deposit", action: { type: "deeplink", value: "/d" } },
    { label: "Later", action: { type: "dismiss" } },
  ]);
  const actions = build({ buttons }).android.actions;
  assert.deepEqual(
    actions.map((a) => [a.title, a.pressAction.id, a.pressAction.launchActivity]),
    [
      ["Deposit", "optikpi_button_0", "default"],
      ["Later", "optikpi_button_1", undefined],
    ]
  );
});

test("readNotificationData ignores notifications that aren't the SDK's", () => {
  assert.equal(readNotificationData({ data: {} }), null);
  assert.equal(readNotificationData({ data: { [DATA_KEY]: "not json" } }), null);
  assert.equal(readNotificationData(undefined), null);
  assert.equal(readNotificationData({ data: { title: "Not ours" } }), null);
});

test("readNotificationData reads an OptiKPI push iOS drew itself (its own data)", () => {
  const n = { id: "ios-1", data: { analyticsLabel: "t1", url: "/games", "gcm.message_id": "m1" } };
  assert.deepEqual(readNotificationData(n), n.data);
});
