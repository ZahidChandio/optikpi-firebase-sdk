import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";

import { VERSION } from "../src/version.js";

test("VERSION matches package.json and CHANGELOG.md", () => {
  const pkg = JSON.parse(fs.readFileSync(new URL("../package.json", import.meta.url), "utf8"));
  assert.equal(VERSION, pkg.version);
  assert.match(
    fs.readFileSync(new URL("../CHANGELOG.md", import.meta.url), "utf8"),
    new RegExp(`## ${pkg.version.replace(/\./g, "\\.")}`)
  );
});
