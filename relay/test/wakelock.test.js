import assert from "node:assert/strict";
import { test } from "node:test";
import { createWakeLock } from "../public/app/wakelock.js";

test("switching back on while releasing requests a fresh lock", async () => {
  const releases = [];
  const wakeLock = { request: async () => ({ addEventListener: (_, fn) => releases.push(fn), release() {} }) };
  const screen = createWakeLock({ wakeLock, document: { visibilityState: "visible", addEventListener() {} }, onChange() {} });
  await screen.want(true);
  await screen.want(false);
  await screen.want(true);
  releases[0]();
  assert.equal(screen.state, "on");
  assert.equal(releases.length, 2);
});

function screen({ refuses = false } = {}) {
  const listeners = [], s = { asked: 0, locks: [], states: [], document: { visibilityState: "visible", addEventListener: (_, run) => listeners.push(run) } };
  s.refuses = refuses;
  s.wakeLock = { async request(kind) {
    s.asked += 1;
    assert.equal(kind, "screen");
    if (s.refuses) throw new Error("NotAllowedError");
    const lock = { released: false, addEventListener: (_, run) => { lock.onEnd = run; }, async release() { lock.released = true; lock.onEnd?.(); } };
    s.locks.push(lock);
    return lock;
  } };
  s.lock = createWakeLock({ wakeLock: s.wakeLock, document: s.document, onChange: () => s.states.push(s.lock.state) });
  s.turn = async (state) => { s.document.visibilityState = state; listeners.forEach((run) => run()); await new Promise(setImmediate); };
  return s;
}

test("the screen lock is asked for again each time the page comes back", async () => {
  const s = screen();
  assert.equal(s.lock.state, "off");
  await s.lock.want(true);
  assert.deepEqual([s.asked, s.lock.state], [1, "on"]);
  // Browsers let go of it whenever the page is hidden.
  s.document.visibilityState = "hidden";
  await s.locks[0].release();
  assert.equal(s.lock.state, "off");
  await s.turn("visible");
  assert.deepEqual([s.asked, s.lock.state], [2, "on"]);
  await s.lock.want(false);
  assert.deepEqual([s.locks[1].released, s.lock.state], [true, "off"]);
  await s.turn("visible");
  assert.equal(s.asked, 2, "not once it is switched off");
});

test("a refusal is said, not hidden", async () => {
  const s = screen({ refuses: true });
  await s.lock.want(true);
  assert.deepEqual([s.lock.state, s.states.at(-1)], ["refused", "refused"]);
  s.refuses = false;
  await s.turn("visible");
  assert.equal(s.lock.state, "on", "and tried again");
});

test("without the feature the page says so", async () => {
  const document = { visibilityState: "visible", addEventListener() {} };
  const lock = createWakeLock({ wakeLock: undefined, document, onChange() {} });
  await lock.want(true);
  assert.equal(lock.state, "unsupported");
});

test("a lock that arrives after it was switched off is let go", async () => {
  const s = screen(), asking = s.lock.want(true);
  s.lock.want(false);
  await asking;
  await new Promise(setImmediate);
  assert.deepEqual([s.locks[0].released, s.lock.state], [true, "off"]);
});
