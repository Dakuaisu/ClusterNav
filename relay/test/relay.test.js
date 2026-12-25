import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { after, before, test } from "node:test";

const port = 8799;
let server;

before(async () => {
  server = spawn("npx", ["wrangler", "dev", "--port", port, "--ip", "127.0.0.1"],
    { env: { ...process.env, WRANGLER_SEND_METRICS: "false", CI: "1" }, stdio: "ignore", detached: true });
  for (let i = 0; i < 120; i++) {
    try { if ((await fetch(`http://127.0.0.1:${port}/join`)).ok) return; } catch {}
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error("the relay did not start");
});
after(() => process.kill(-server.pid));

const room = () => crypto.randomUUID().replaceAll("-", "");

async function rider(name) {
  const socket = new WebSocket(`ws://127.0.0.1:${port}/v1/room/${name}`);
  const inbox = [], waiting = [];
  socket.onmessage = ({ data }) => (waiting.shift() ?? ((m) => inbox.push(m)))(data);
  const closed = new Promise((r) => { socket.onclose = (e) => r(e.code); });
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
  return { socket, inbox, closed, send: (m) => socket.send(m),
    next: () => inbox.length ? Promise.resolve(inbox.shift()) : new Promise((r) => waiting.push(r)) };
}
const settle = () => new Promise((r) => setTimeout(r, 400));

test("messages reach the others in the room, not the sender or another room", async () => {
  const name = room();
  const [a, b, stranger] = [await rider(name), await rider(name), await rider(room())];
  a.send("aGVsbG8=");
  assert.equal(await b.next(), "0 aGVsbG8=");
  await settle();
  assert.equal(a.inbox.length + stranger.inbox.length, 0);
});

test("a late joiner gets each rider's last message with its age, but not from riders who left", async () => {
  const name = room();
  const [a, gone] = [await rider(name), await rider(name)];
  a.send("b2xk"); a.send("bmV3"); gone.send("Z29uZQ==");
  await settle();
  gone.socket.close();
  await settle();
  const late = await rider(name);
  const [age, message] = (await late.next()).split(" ");
  assert.equal(message, "bmV3");
  assert.ok(Number(age) >= 700, `age ${age}`);
  await settle();
  assert.equal(late.inbox.length, 0);
});

test("floods are dropped and malformed messages end the connection", async () => {
  const name = room();
  const [a, b] = [await rider(name), await rider(name)];
  for (let i = 0; i < 60; i++) a.send("Zmxvb2Q=");
  await settle();
  assert.ok(b.inbox.length >= 5 && b.inbox.length <= 15, `${b.inbox.length} delivered`);
  a.send("<script>");
  assert.equal(await a.closed, 4002);
});

test("a seventeenth rider is refused, unless one of the others has been silent for long", async () => {
  const name = room(), riders = [];
  for (let i = 0; i < 16; i++) riders.push(await rider(name));
  assert.equal(await (await rider(name)).closed, 4001);
  for (let i = 0; i < 8; i++) {
    await new Promise((r) => setTimeout(r, 4_000));
    riders.slice(0, 15).forEach((r) => r.send("aGk="));
  }
  const back = await rider(name);
  assert.equal(await riders[15].closed, 4003);
  back.send("YmFjaw==");
  await settle();
  assert.ok(riders[0].inbox.includes("0 YmFjaw=="));
  assert.equal(await (await rider(name)).closed, 4001);
});

test("only valid rooms are served, and the join page never needs the key", async () => {
  const get = async (path) => (await fetch(`http://127.0.0.1:${port}${path}`)).status;
  assert.equal(await get("/v1/room/nope"), 404);
  assert.equal(await get(`/v1/room/${room()}`), 426);
  assert.equal(await get("/join"), 200);
});
