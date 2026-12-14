const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

// The worker is a classic script (importScripts), so load it as one, the way a browser does.
const context = { URL, JSON, console };
vm.runInNewContext(fs.readFileSync(path.join(__dirname, "../optikpi-push-sw.js"), "utf8"), context);
const sw = context.OptikpiPushSW;
// Objects made inside the vm have another realm's prototypes; compare them as plain JSON.
const plain = (value) => JSON.parse(JSON.stringify(value));

const ORIGIN = "https://casino.example";

test("readPushButtons decodes the JSON string FCM sends and drops invalid entries", () => {
  const buttons = sw.readPushButtons({
    buttons: JSON.stringify([
      { label: " Deposit ", action: { type: "deeplink", value: "app://deposit" } },
      { label: "", action: { type: "url", value: "https://x.example" } },
      { label: "Unknown", action: { type: "launch" } },
      {
        label: "Wallet",
        action: { type: "custom", customData: [{ key: "type", value: "wallet" }, { value: "no key" }] },
      },
    ]),
  });
  assert.deepEqual(plain(buttons), [
    { label: "Deposit", type: "deeplink", value: "app://deposit", customData: {} },
    { label: "Wallet", type: "custom", value: "", customData: { type: "wallet" } },
  ]);
  assert.equal(sw.readPushButtons({ buttons: "not json" }).length, 0);
  assert.equal(sw.readPushButtons(undefined).length, 0);
});

test("pushButtonTarget maps each action type through the operator's routes", () => {
  const routes = { appLinks: { deposit: "/wallet/deposit" }, customActionRoutes: { wallet: "/wallet" } };
  const target = (type, value, customData = {}) =>
    sw.pushButtonTarget({ type, value, customData }, routes);

  assert.equal(target("deeplink", "app://Deposit"), "/wallet/deposit");
  assert.equal(target("deeplink", "app://unknown"), null);
  assert.equal(target("deeplink", "/games"), "/games");
  assert.equal(target("url", "https://x.example/a"), "https://x.example/a");
  assert.equal(target("url", "javascript:alert(1)"), null);
  assert.equal(target("custom", "", { type: "wallet" }), "/wallet");
  assert.equal(
    target("custom", "", { type: "openHtmlLink", supplemental: "https://x.example" }),
    "https://x.example"
  );
  assert.equal(target("dismiss", ""), null);
});

test("resolveNotificationUrl fixes typos and falls back to the default path", () => {
  assert.equal(sw.resolveNotificationUrl("https//x.example/a", ORIGIN, "/"), "https://x.example/a");
  assert.equal(sw.resolveNotificationUrl("/games", ORIGIN, "/"), `${ORIGIN}/games`);
  assert.equal(sw.resolveNotificationUrl(null, ORIGIN, "/home"), `${ORIGIN}/home`);
  // A page only: a custom or unsafe scheme opens the default path instead.
  assert.equal(sw.resolveNotificationUrl("myapp://promo", ORIGIN, "/home"), `${ORIGIN}/home`);
  assert.equal(sw.resolveNotificationUrl("javascript:alert(1)", ORIGIN, "/home"), `${ORIGIN}/home`);
});

test("a click is tracked unless the tap opens OptiKPI's own redirect link", () => {
  const link = "https://optikpi.example/r/abc";
  assert.equal(sw.shouldTrackPushClick({ fcmOptions: { link } }), false);
  assert.equal(sw.shouldTrackPushClick({ data: { clickLink: link } }), false);
  assert.equal(sw.shouldTrackPushClick({ data: { url: "/games", clickLink: link } }), true);
  assert.equal(sw.shouldTrackPushClick({ data: {} }), true);
});

test("trackingId and carousel image are read from the data payload", () => {
  assert.equal(sw.getTrackingIdFromPayload({ data: { analyticsLabel: " t1 " } }), "t1");
  assert.equal(sw.getTrackingIdFromPayload({ data: { analytics_label: "t2" } }), "t2");
  assert.equal(sw.getTrackingIdFromPayload({ data: {} }), null);
  assert.equal(
    sw.firstCarouselImage({ carousel: JSON.stringify({ images: ["", "ftp://a", "https://img/1.png"] }) }),
    "https://img/1.png"
  );
  assert.equal(sw.firstCarouselImage({ carousel: "broken" }), undefined);
});

test("a tap on a notification Firebase drew itself still opens data.url and tracks the click", () => {
  const firebaseDrawn = {
    FCM_MSG: { data: { url: "/games", analyticsLabel: "t1" }, notification: { title: "Hi" } },
  };
  assert.deepEqual(plain(sw.tapDetails(firebaseDrawn, ORIGIN)), {
    url: `${ORIGIN}/games`,
    trackingId: "t1",
    trackClick: true,
  });

  const campaignLink = { FCM_MSG: { data: { analyticsLabel: "t2" }, fcmOptions: { link: "https://r.example/x" } } };
  assert.equal(sw.tapDetails(campaignLink, ORIGIN).trackClick, false);

  // Another sender's push Firebase drew: left to Firebase's own click handler.
  const otherSender = { FCM_MSG: { data: { click_action: "/promo" }, notification: { title: "Hi" } } };
  assert.equal(sw.tapDetails(otherSender, ORIGIN), null);

  const drawnBySdk = { optikpi: true, url: `${ORIGIN}/a`, trackingId: "t3", trackClick: true };
  assert.deepEqual(plain(sw.tapDetails(drawnBySdk, ORIGIN)), {
    url: `${ORIGIN}/a`,
    trackingId: "t3",
    trackClick: true,
  });

  // The host's own notification: not the SDK's to handle.
  assert.equal(sw.tapDetails({ threadId: "12" }, ORIGIN), null);
  assert.equal(sw.tapDetails(undefined, ORIGIN), null);
});

test("a normal push is redrawn when Firebase's copy would miss its buttons or images", () => {
  const notification = { title: "Hi" };
  assert.equal(sw.isFullyDrawnByFirebase({ notification, data: {} }), true);
  assert.equal(sw.isFullyDrawnByFirebase({ notification, data: { imageUrl: "https://img/a.png" } }), false);
  assert.equal(sw.isFullyDrawnByFirebase({ notification, data: { bannerImageUrl: "https://img/b.png" } }), false);
  assert.equal(
    sw.isFullyDrawnByFirebase({ notification, data: { buttons: JSON.stringify([{ label: "Go", action: { type: "url", value: "https://x.example" } }]) } }),
    false
  );
});

test("a style's text goes under the body", () => {
  const progress = sw.readPushStyle({ notification_type: "progress_bar", progress_current: "3", progress_max: "5" });
  assert.equal(sw.styledBody("Level up", progress), "Level up\n▰▰▰▰▰▰▱▱▱▱ 60%");
  assert.equal(sw.styledBody("", progress), "▰▰▰▰▰▰▱▱▱▱ 60%");
  const spinner = sw.readPushStyle({ notification_type: "progress_bar", progress_direction: "indeterminate" });
  assert.equal(sw.styledBody("Loading", spinner), "Loading", "indeterminate: no bar");

  const timer = sw.readPushStyle({ notification_type: "timer", timer_end_at: "1767225600000" });
  assert.match(sw.styledBody("Bonus", timer), /^Bonus\n⏱ \S+/);

  assert.equal(sw.styledBody("Hi", sw.readPushStyle({})), "Hi");
});

test("a styled push isn't left to Firebase's own drawing", () => {
  assert.equal(sw.isFullyDrawnByFirebase({ data: { notification_type: "progress_bar" } }), false);
  assert.equal(sw.isFullyDrawnByFirebase({ data: { notification_type: "timer", timer_end_at: "1767225600" } }), false);
  assert.equal(sw.isFullyDrawnByFirebase({ data: {} }), true);
});
