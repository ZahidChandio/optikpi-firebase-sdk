import fs from "node:fs";

/** The fixtures every SDK in the repo shares. */
export const cases = JSON.parse(
  fs.readFileSync(new URL("../../contract/fixtures/payload-cases.json", import.meta.url), "utf8")
);

/** AsyncStorage's API over a Map. */
export function memoryStorage() {
  const map = new Map();
  return {
    map,
    getItem: async (key) => (map.has(key) ? map.get(key) : null),
    setItem: async (key, value) => void map.set(key, String(value)),
    removeItem: async (key) => void map.delete(key),
    getAllKeys: async () => [...map.keys()],
  };
}

/** memoryStorage with AsyncStorage's batch calls, counting the calls made. */
export function batchStorage() {
  const storage = memoryStorage();
  storage.calls = { getItem: 0, multiGet: 0 };
  const getItem = storage.getItem;
  storage.getItem = async (key) => {
    storage.calls.getItem++;
    return getItem(key);
  };
  storage.multiGet = async (keys) => {
    storage.calls.multiGet++;
    return keys.map((key) => [key, storage.map.has(key) ? storage.map.get(key) : null]);
  };
  storage.multiRemove = async (keys) => {
    for (const key of keys) storage.map.delete(key);
  };
  return storage;
}

/** A tracking endpoint that records each report and answers with `status`. */
export function fakeServer() {
  const server = {
    status: 200,
    reports: [],
    headers: [],
    fetch: async (url, init) => {
      if (server.error) throw server.error;
      server.reports.push(JSON.parse(init.body));
      server.headers.push(init.headers);
      return { ok: server.status >= 200 && server.status < 300, status: server.status };
    },
    get sent() {
      return server.reports.map((r) => `${r.status}_${r.trackingId}`);
    },
  };
  return server;
}
