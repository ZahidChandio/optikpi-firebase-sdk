// AsyncStorage reads and removes in one call each where it can (multiGet, multiRemove), rather
// than one key at a time.

/** [key, value] pairs for `keys`, in one read when the storage has multiGet. */
export async function readItems(storage, keys) {
  if (keys.length === 0) return [];
  if (typeof storage.multiGet === "function") return (await storage.multiGet(keys)) ?? [];
  const pairs = [];
  for (const key of keys) pairs.push([key, await storage.getItem(key)]);
  return pairs;
}

/** Removes `keys`, in one call when the storage has multiRemove. */
export async function removeItems(storage, keys) {
  if (keys.length === 0) return;
  if (typeof storage.multiRemove === "function") {
    await storage.multiRemove(keys);
    return;
  }
  for (const key of keys) await storage.removeItem(key);
}
