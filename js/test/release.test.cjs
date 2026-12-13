const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const read = (file) => fs.readFileSync(path.join(__dirname, "..", file), "utf8");
const context = { URL, JSON, console };
vm.runInNewContext(read("optikpi-push-sw.js"), context);
const sw = context.OptikpiPushSW;

test("the version is the same in both scripts, package.json and the CHANGELOG", () => {
  const packageVersion = JSON.parse(read("package.json")).version;
  const pageVersion = read("optikpi-push.js").match(/OPTIKPI_PUSH_VERSION = "([^"]+)"/)[1];
  const changelogVersion = read("CHANGELOG.md").match(/^## (\S+)/m)[1];
  assert.equal(sw.version, packageVersion);
  assert.equal(pageVersion, packageVersion);
  assert.equal(changelogVersion, packageVersion);
});

test("x-sdk-version is only sent to a same-origin trackUrl (so CORS needs only Content-Type)", () => {
  const origin = "https://casino.example";
  assert.equal(sw.trackHeaders("/api/push/track", origin)["x-sdk-version"], `optikpi_push-web/${sw.version}`);
  assert.equal(sw.trackHeaders("https://api.other.example/track", origin)["x-sdk-version"], undefined);
  assert.equal(sw.trackHeaders("https://api.other.example/track", origin)["Content-Type"], "application/json");
});
