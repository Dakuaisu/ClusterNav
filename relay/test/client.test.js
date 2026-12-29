import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import { createClock } from "../public/app/clock.js";
import { deriveGroup } from "../public/app/crypto.js";
import { createSession, TICK_MS } from "../public/app/session.js";
import { createTransport } from "../public/app/transport.js";
import { startRelay } from "./support/relay-server.js";

let relay;
const sessions = [], tickers = [];
before(async () => { relay = await startRelay(); });
after(async () => {
  tickers.forEach(clearInterval);
  for (const session of sessions) await session.leave();
  await relay.close();
});

const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
async function until(condition, what) {
  for (let i = 0; i < 100; i++) { if (condition()) return; await wait(50); }
  assert.fail(what);
}

// As the page makes them, on Node's own WebSocket.
function join(group, name) {
  const clock = createClock(), url = `ws://${relay.host}/v1/room/${group.room}`;
  const session = createSession({
    group, rider: crypto.randomUUID(), name, joinedAt: Date.now(), clock, wallNow: Date.now,
    connect: (on) => createTransport({ url, now: clock.now, timers: globalThis, WebSocketImpl: WebSocket, isVisible: () => true, on }),
    store: { saveRide: async () => {}, forgetRide: async () => {} }, onChange: () => {},
  });
  sessions.push(session);
  tickers.push(setInterval(session.tick, TICK_MS));
  session.start();
  return session;
}
const newGroup = () => deriveGroup(crypto.getRandomValues(new Uint8Array(16)));

test("two browsers see each other through the relay", { timeout: 20_000 }, async () => {
  const group = await newGroup(), asha = join(group, "Asha"), meera = join(group, "Meera");
  await until(() => asha.view().riders[0]?.name === "Meera" && meera.view().riders[0]?.name === "Asha", "they don't see each other");
  asha.share({ coords: { latitude: 12.97, longitude: 77.59, accuracy: 5, speed: 10, heading: 90 }, timestamp: Date.now() });
  await until(() => meera.view().riders[0].position?.at.latitude === 12.97, "no position");
  await asha.leave();
  await until(() => meera.view().riders.length === 0, "still there");
  assert.deepEqual(meera.view().banner.lines, ["Asha left the group"]);
});

test("a note is confirmed and arrives once", { timeout: 20_000 }, async () => {
  const group = await newGroup(), asha = join(group, "Asha"), meera = join(group, "Meera"), heard = [];
  await until(() => meera.view().riders.length === 1 && asha.view().state === "online", "not together");
  await wait(300);
  assert.equal(asha.say("help"), true);
  await until(() => asha.view().banner?.lines[0] === "Sent: needs help", "not confirmed");
  await until(() => meera.view().banner?.urgent, "not heard");
  heard.push(...meera.view().banner.lines);
  meera.dismissCalls();
  // It goes on being sent, for friends who were without signal.
  await wait(TICK_MS * 2);
  assert.deepEqual([heard, meera.view().banner], [["Asha: needs help"], null]);
});

test("a seventeenth browser is told the group is full", { timeout: 30_000 }, async () => {
  const group = await newGroup(), riders = [];
  for (let i = 0; i < 16; i++) riders.push(join(group, `R${i}`));
  await until(() => riders.every((rider) => rider.view().riders.length === 15), "not all are in");
  const late = join(group, "Late");
  await until(() => late.view().ended, "let in");
  assert.equal(late.view().problem, "That group already has 16 riders.");
});
