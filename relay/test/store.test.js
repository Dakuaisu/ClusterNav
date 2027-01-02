import assert from "node:assert/strict";
import { test } from "node:test";
import { deriveGroup } from "../public/app/crypto.js";
import { createStore, holdRide, indexedDbBackend, isCurrent, LIFETIME_MS, memoryBackend, rideFor, works } from "../public/app/store.js";

test("a closed database is opened again", async () => {
  let opens = 0, db;
  const request = (result) => {
    const pending = { result };
    queueMicrotask(() => pending.onsuccess());
    return pending;
  };
  const previous = globalThis.indexedDB;
  globalThis.indexedDB = { open() {
    opens++;
    db = { transaction: () => ({ objectStore: () => ({ get: () => request("ok") }) }) };
    return request(db);
  } };
  try {
    const backend = indexedDbBackend();
    await backend.get("prefs");
    db.onclose();
    assert.equal(await backend.get("prefs"), "ok");
    assert.equal(opens, 2);
  } finally { globalThis.indexedDB = previous; }
});

const now = 1_800_000_000_000, secret = Uint8Array.from({ length: 16 }, (_, i) => i);
const fragment = "AAECAwQFBgcICQoLDA0ODw", hex = "000102030405060708090a0b0c0d0e0f";
const joined = async (more = {}) => ({ ...rideFor(null, await deriveGroup(secret), "Meera", now), ...more });

test("a ride is remembered for twelve hours and then removed", async () => {
  assert.equal(LIFETIME_MS, 43_200_000);
  const backend = memoryBackend(), store = createStore(backend), ride = await joined({ lastSent: now });
  assert.equal(await store.loadRide(now), null);
  await store.saveRide(ride);
  assert.deepEqual(await store.loadRide(now + LIFETIME_MS - 1), ride);
  assert.equal(await store.loadRide(now - 300_000).then(Boolean), true, "a clock that was corrected a little");
  assert.equal(await store.loadRide(now + LIFETIME_MS), null);
  assert.equal(await backend.get("ride"), undefined, "not only hidden");
  assert.deepEqual([isCurrent(ride, now - 300_001), isCurrent(ride, now)], [false, true]);
  await store.saveRide(ride);
  await store.forgetRide();
  assert.equal(await store.loadRide(now), null);
});

test("the key that is kept can't be read out", async () => {
  const store = createStore(memoryBackend());
  await store.saveRide(await joined());
  const { key } = await store.loadRide(now);
  assert.equal(key.extractable, false);
  await assert.rejects(crypto.subtle.exportKey("raw", key));
  await assert.rejects(crypto.subtle.exportKey("jwk", key));
});

test("nothing that is kept could rebuild the invitation", async () => {
  const backend = memoryBackend();
  await createStore(backend).saveRide(await joined({ secret: fragment, link: `https://relay.example.dev/join#${fragment}` }));
  const kept = await backend.get("ride");
  assert.deepEqual(Object.keys(kept).sort(), ["admitted", "joinedAt", "key", "lastSent", "name", "rider", "room"]);
  for (const value of Object.values(kept)) assert.ok(!String(value).includes(fragment) && !String(value).includes(hex));
});

test("the same rider comes back to the same group, a new one goes to another", async () => {
  const stored = { ...(await joined()), lastSent: now + 5_000, admitted: true };
  const again = rideFor(stored, await deriveGroup(secret), "Meera K", now + 60_000);
  assert.deepEqual([again.rider, again.joinedAt, again.lastSent, again.admitted, again.name], [stored.rider, now, now + 5_000, true, "Meera K"]);
  const other = rideFor(stored, await deriveGroup(new Uint8Array(16)), "Meera", now + 60_000);
  assert.notEqual(other.rider, stored.rider);
  assert.deepEqual([other.joinedAt, other.lastSent, other.admitted], [now + 60_000, undefined, false]);
});

test("what the visitor said about the map outlives the ride", async () => {
  const store = createStore(memoryBackend());
  assert.deepEqual(await store.loadPrefs(), {});
  await store.savePrefs({ map: "yes", name: "Meera" });
  await store.forgetRide();
  assert.deepEqual(await store.loadPrefs(), { map: "yes" });
});

test("a browser that can't keep a key is noticed before the ride, and doesn't end it", async () => {
  const backend = memoryBackend();
  assert.equal(await works(backend), true);
  assert.equal(await backend.get("probe"), undefined);
  const refuse = () => Promise.reject(new Error("private"));
  const broken = { get: refuse, put: refuse, delete: refuse };
  assert.equal(await works(broken), false);
  assert.equal(await works({ ...memoryBackend(), put: async () => {} }), false, "says yes and keeps nothing");
  const store = createStore(broken);
  await store.saveRide(await joined());
  await store.forgetRide();
  assert.deepEqual([await store.loadRide(now), await store.loadPrefs()], [null, {}]);
});

test("one tab holds the ride until it is let go", async () => {
  let held = false;
  const locks = { async request(name, { ifAvailable }, run) {
    assert.deepEqual([name, ifAvailable], ["clusternav-ride", true]);
    if (held) return run(null);
    held = true;
    try { return await run({ name }); } finally { held = false; }
  } };
  const release = await holdRide(locks);
  assert.equal(typeof release, "function");
  assert.equal(await holdRide(locks), null);
  release();
  await new Promise(setImmediate);
  assert.equal(typeof (await holdRide(locks)), "function");
});
