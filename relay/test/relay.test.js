import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { randomBytes, randomUUID } from "node:crypto";
import net from "node:net";
import { after, before, test } from "node:test";

const port = 8799;
const sockets = [];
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
after(() => {
  sockets.forEach((socket) => socket.close());
  try { process.kill(-server.pid); } catch {}
});

const room = () => randomUUID().replaceAll("-", "");
// As long as the shortest message a phone can send: a nonce and a tag.
const sealed = (text) => Buffer.from(text.padEnd(28)).toString("base64");
const confirmation = (message) => `got ${message.slice(0, 16)}`;
const settle = (ms = 400) => new Promise((r) => setTimeout(r, ms));

// `inbox` has what other riders sent, `news` what the relay says itself.
async function rider(name) {
  const socket = new WebSocket(`ws://127.0.0.1:${port}/v1/room/${name}`);
  sockets.push(socket);
  const inbox = [], waiting = [], news = [];
  socket.onmessage = ({ data }) => {
    if (/^\d/.test(data)) (waiting.shift() ?? ((m) => inbox.push(m)))(data); else news.push(data);
  };
  const closed = new Promise((r) => { socket.onclose = (e) => r(e.code); });
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
  return { socket, inbox, news, closed, send: (m) => socket.send(m),
    next: () => inbox.length ? Promise.resolve(inbox.shift()) : new Promise((r) => waiting.push(r)) };
}

// A connection that can break off without a goodbye.
async function fragile(name) {
  const socket = net.connect(port, "127.0.0.1");
  socket.write(`GET /v1/room/${name} HTTP/1.1\r\nHost: 127.0.0.1:${port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n`
    + `Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: ${randomBytes(16).toString("base64")}\r\n\r\n`);
  const answer = await new Promise((r) => socket.once("data", r));
  assert.match(String(answer), /^HTTP\/1\.1 101/);
  return () => socket.resetAndDestroy();
}

test("messages reach the others in the room, not the sender or another room", { timeout: 20_000 }, async () => {
  const name = room();
  const [a, b, stranger] = [await rider(name), await rider(name), await rider(room())];
  a.send(sealed("hello"));
  assert.equal(await b.next(), `0 ${sealed("hello")}`);
  await settle();
  assert.equal(a.inbox.length + stranger.inbox.length, 0);
});

test("a message is confirmed to its sender once it has been passed on", { timeout: 20_000 }, async () => {
  const name = room();
  const [a, b] = [await rider(name), await rider(name)];
  a.send(sealed("one"));
  a.send(sealed("two"));
  await settle();
  assert.deepEqual(a.news, ["relay 2", confirmation(sealed("one")), confirmation(sealed("two"))]);
  assert.deepEqual(b.news, ["relay 2"]);
});

test("a late joiner gets each rider's last message with its age, but not from riders who left", { timeout: 20_000 }, async () => {
  const name = room();
  const [a, gone] = [await rider(name), await rider(name)];
  a.send(sealed("old")); a.send(sealed("new")); gone.send(sealed("gone"));
  await settle();
  gone.socket.close();
  await settle();
  const late = await rider(name);
  const [age, message] = (await late.next()).split(" ");
  assert.equal(message, sealed("new"));
  assert.ok(Number(age) >= 700, `age ${age}`);
  await settle();
  assert.equal(late.inbox.length, 0);
});

test("a message to keep outlives the ones after it", { timeout: 20_000 }, async () => {
  const name = room();
  const [a, b] = [await rider(name), await rider(name)];
  a.send(`keep ${sealed("route")}`);
  assert.equal(await b.next(), `0 ${sealed("route")}`);
  a.send(sealed("position"));
  await settle();
  assert.deepEqual(a.news, ["relay 2", confirmation(sealed("route")), confirmation(sealed("position"))]);
  const late = await rider(name);
  const replayed = [await late.next(), await late.next()].map((frame) => frame.split(" ")[1]);
  assert.deepEqual(replayed, [sealed("route"), sealed("position")], "the newer one last");
  a.send(`keep ${sealed("other route")}`);
  await settle();
  const later = await rider(name);
  assert.equal((await later.next()).split(" ")[1], sealed("other route"));
  await settle();
  assert.equal(later.inbox.length, 0, "once is enough");
});

test("floods are dropped without a confirmation", { timeout: 20_000 }, async () => {
  const name = room();
  const [a, b] = [await rider(name), await rider(name)];
  for (let i = 0; i < 60; i++) a.send(sealed(`flood ${i}`));
  await settle();
  assert.ok(b.inbox.length >= 5 && b.inbox.length <= 15, `${b.inbox.length} delivered`);
  assert.deepEqual(a.news.slice(1), b.inbox.map((frame) => confirmation(frame.split(" ")[1])));
});

test("malformed messages end the connection and are not kept", { timeout: 20_000 }, async () => {
  for (const bad of ["<script>", "aGVsbG8=", `${sealed("x")}A`, `=${sealed("x")}`, "keep ", `keep  ${sealed("x")}`, "A".repeat(2_052)]) {
    const name = room(), a = await rider(name), b = await rider(name);
    a.send(bad);
    assert.equal(await Promise.race([a.closed, settle(1_500)]), 4002, bad.slice(0, 50));
    assert.equal(b.inbox.length, 0);
  }
  const name = room(), a = await rider(name), b = await rider(name);
  a.send(`keep ${"A".repeat(2_048)}`);
  assert.equal(await b.next(), `0 ${"A".repeat(2_048)}`);
});

test("a connection that breaks off makes room at once", { timeout: 20_000 }, async () => {
  const name = room(), riders = [];
  for (let i = 0; i < 15; i++) riders.push(await rider(name));
  const breakOff = await fragile(name);
  assert.equal(await (await rider(name)).closed, 4001);
  breakOff();
  await settle(1_000);
  const next = await rider(name);
  next.send(sealed("made it"));
  assert.equal(await riders[0].next(), `0 ${sealed("made it")}`);
});

test("a seventeenth rider takes the place of whoever has been silent for longest, if anyone", { timeout: 80_000 }, async () => {
  const name = room(), riders = [];
  for (let i = 0; i < 16; i++) riders.push(await rider(name));
  assert.equal(await (await rider(name)).closed, 4001);
  for (let i = 0; i < 9; i++) {
    await settle(4_000);
    riders.filter((_, n) => n !== 7 && (i === 0 || ![3, 12].includes(n))).forEach((r) => r.send(sealed("hi")));
  }
  const back = await rider(name);
  // The runtime ends the connection itself ten seconds after saying goodbye.
  assert.equal(await Promise.race([riders[7].closed, settle(15_000)]), 4003);
  assert.ok([3, 12].every((n) => riders[n].socket.readyState === WebSocket.OPEN), "silent too, but not for as long");
  back.send(sealed("back"));
  await settle();
  assert.ok(riders[0].inbox.includes(`0 ${sealed("back")}`));
  await rider(name);
  await rider(name);
  assert.equal(await (await rider(name)).closed, 4001);
});

test("only valid rooms are served, and only read", { timeout: 20_000 }, async () => {
  const get = async (path, method = "GET") => (await fetch(`http://127.0.0.1:${port}${path}`, { method })).status;
  assert.equal(await get("/v1/room/nope"), 404);
  assert.equal(await get(`/v1/room/${room()}`), 426);
  assert.equal(await get("/join"), 200);
  assert.equal(await get("/join", "HEAD"), 200);
  for (const path of ["/join", `/v1/room/${room()}`]) assert.equal(await get(path, "POST"), 405);
});

test("the join page leads to the app, and says so when the link is incomplete", { timeout: 20_000 }, async () => {
  const answer = await fetch(`http://127.0.0.1:${port}/join`), page = await answer.text();
  assert.match(answer.headers.get("content-security-policy"), /frame-ancestors 'none'/);
  assert.equal(answer.headers.get("x-content-type-options"), "nosniff");
  assert.equal(answer.headers.get("referrer-policy"), "no-referrer");
  const [, script] = page.match(/<script>(.*)<\/script>/s);
  const visit = (hash) => {
    const elements = {}, element = (id) => (elements[id] ??= { hidden: page.includes(`id="${id}" hidden`) });
    new Function("document", "location", script)({ getElementById: element }, { hash, host: "relay.example" });
    return [element("open"), element("incomplete")];
  };
  const secret = "AAECAwQFBgcICQoLDA0O_-";
  for (const end of ["", ".", ")", "%20", "?x=1"]) {
    const [open, incomplete] = visit(`#${secret}${end}`);
    assert.equal(open.href, `n250ride://group?relay=relay.example#${secret}`);
    assert.ok(!open.hidden && incomplete.hidden, end);
  }
  for (const hash of ["", "#", `#${secret.slice(2)}`, `#${secret}A`, "#\"><script>alert(1)</script>"]) {
    const [open, incomplete] = visit(hash);
    assert.ok(open.hidden && !open.href && !incomplete.hidden, hash);
  }
});
