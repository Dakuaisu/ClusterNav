import { LIFETIME_MS } from "./clock.js";

export { LIFETIME_MS };
const EARLY_MS = 300_000;

// The clock may have been corrected a little since.
export function isCurrent({ joinedAt }, wallNow) {
  return wallNow - joinedAt >= -EARLY_MS && wallNow - joinedAt < LIFETIME_MS;
}

// The same rider coming back, not a second one beside their own ghost.
export function rideFor(stored, group, name, wallNow) {
  const isSame = stored?.room === group.room;
  return {
    room: group.room, key: group.key, name,
    rider: isSame ? stored.rider : crypto.randomUUID(),
    joinedAt: isSame ? stored.joinedAt : wallNow,
    lastSent: isSame ? stored.lastSent : undefined,
    admitted: isSame && stored.admitted,
  };
}

// The map's pictures come from somebody else, so silence isn't a yes.
export const mapAllowed = ({ map }) => map === "yes";

// What the browser keeps: one ride for twelve hours, and whether the visitor wants a map. The key can't be read out, and
// neither the secret nor the link is ever kept. A browser that refuses loses the ride on a reload, nothing else.
export function createStore(backend) {
  const attempt = async (action, otherwise) => {
    try { return await action(); } catch { return otherwise; }
  };
  const forgetRide = () => attempt(() => backend.delete("ride"));
  return {
    forgetRide,
    async loadRide(wallNow) {
      const ride = await attempt(() => backend.get("ride"));
      if (!ride) return null;
      if (isCurrent(ride, wallNow)) return ride;
      await forgetRide();
      return null;
    },
    saveRide: ({ room, key, rider, name, joinedAt, lastSent, admitted }) =>
      attempt(() => backend.put("ride", { room, key, rider, name, joinedAt, lastSent, admitted })),
    loadPrefs: async () => (await attempt(() => backend.get("prefs"))) ?? {},
    savePrefs: ({ map }) => attempt(() => backend.put("prefs", { map })),
  };
}

export function memoryBackend() {
  const values = new Map();
  return {
    get: async (name) => values.get(name),
    put: async (name, value) => { values.set(name, value); },
    delete: async (name) => { values.delete(name); },
  };
}

export function indexedDbBackend() {
  let database;
  const answer = (request) => new Promise((resolve, reject) => {
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
  function open() {
    const request = indexedDB.open("clusternav-group", 1);
    request.onupgradeneeded = () => request.result.createObjectStore("kv");
    return answer(request).then((db) => {
      db.onclose = () => { database = undefined; };
      db.onversionchange = () => { db.close(); database = undefined; };
      return db;
    }, (error) => { database = undefined; throw error; });
  }
  const values = async (mode) => (await (database ??= open())).transaction("kv", mode).objectStore("kv");
  return {
    get: async (name) => answer((await values("readonly")).get(name)),
    put: async (name, value) => answer((await values("readwrite")).put(value, name)),
    delete: async (name) => answer((await values("readwrite")).delete(name)),
  };
}

// Some browsers have the database and refuse a key, or keep nothing at all.
export async function works(backend) {
  try {
    const key = await crypto.subtle.generateKey({ name: "AES-GCM", length: 256 }, false, ["encrypt", "decrypt"]);
    await backend.put("probe", key);
    const kept = await backend.get("probe");
    await backend.delete("probe");
    return kept?.type === "secret";
  } catch {
    return false;
  }
}

// Two tabs with one rider would be one rider jumping between two places. Null if another tab is in the ride; otherwise
// a function that lets it go, as closing the tab does.
export function holdRide(locks) {
  return new Promise((resolve) => {
    locks.request("clusternav-ride", { ifAvailable: true },
      (lock) => (lock ? new Promise((release) => resolve(release)) : resolve(null))).catch(() => resolve(null));
  });
}
