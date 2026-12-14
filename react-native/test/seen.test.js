import test from "node:test";
import assert from "node:assert/strict";

import { isFirstDelivery, MAX_SEEN, SEEN_KEEP_MS } from "../src/seen.js";
import { batchStorage, memoryStorage } from "./helpers.js";

const NOW = Date.UTC(2026, 11, 1);

test("a message is drawn once", async () => {
  const storage = memoryStorage();
  assert.equal(await isFirstDelivery(storage, "m1", NOW), true);
  assert.equal(await isFirstDelivery(storage, "m1", NOW + 1000), false);
  assert.equal(await isFirstDelivery(storage, "m2", NOW), true);
});

test("a message without an id is always drawn", async () => {
  const storage = memoryStorage();
  assert.equal(await isFirstDelivery(storage, undefined, NOW), true);
  assert.equal(await isFirstDelivery(storage, undefined, NOW), true);
  assert.equal(storage.map.size, 0);
});

test("an id is forgotten after the keep time", async () => {
  const storage = memoryStorage();
  await isFirstDelivery(storage, "m1", NOW);
  assert.equal(await isFirstDelivery(storage, "m1", NOW + SEEN_KEEP_MS + 1), true);
});

test("keeps at most MAX_SEEN ids, dropping the oldest", async () => {
  const storage = memoryStorage();
  for (let i = 0; i < MAX_SEEN + 5; i++) await isFirstDelivery(storage, `m${i}`, NOW + i);
  assert.equal(storage.map.size, MAX_SEEN);
  assert.equal(storage.map.has("optikpi_push.seen.m0"), false);
  assert.equal(await isFirstDelivery(storage, `m${MAX_SEEN + 4}`, NOW + 999), false);
});

test("reads the kept ids in one batch where the storage can", async () => {
  const storage = batchStorage();
  for (let i = 0; i < 50; i++) await isFirstDelivery(storage, `m${i}`, NOW + i);
  storage.calls.getItem = 0;
  storage.calls.multiGet = 0;
  assert.equal(await isFirstDelivery(storage, "new", NOW + 100), true);
  assert.equal(storage.calls.multiGet, 1);
  assert.equal(storage.calls.getItem, 1);
});
