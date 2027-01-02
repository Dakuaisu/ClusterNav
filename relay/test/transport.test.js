import assert from "node:assert/strict";
import { test } from "node:test";
import { toBase64 } from "../public/app/base64.js";
import { messageId } from "../public/app/crypto.js";
import { createTransport } from "../public/app/transport.js";
import { createSockets, createTime } from "./support/fakes.js";

let count = 0;
const sealed = () => toBase64(new Uint8Array(30).fill(++count));

test("a failed goodbye still closes the socket", () => {
  const c = client().online();
  c.sockets.last.send = () => { throw new Error("connection lost"); };
  c.transport.stop(sealed());
  assert.equal(c.sockets.last.closedWith, 1000);
});

function client() {
  const time = createTime(), sockets = createSockets(), seen = [], c = { time, sockets, seen, visible: true };
  const note = (kind) => (value) => seen.push(value === undefined ? kind : `${kind} ${value.kind ?? value}`);
  c.transport = createTransport({ url: "ws://relay/v1/room/x", now: time.perfNow, timers: time.timers, WebSocketImpl: sockets.FakeSocket,
    isVisible: () => c.visible, on: { open: note("open"), frame: note("frame"), state: note("state"), full: note("full") } });
  c.online = () => { c.transport.start(); sockets.last.open(); sockets.last.say("relay 2"); return c; };
  c.tick = (seconds) => { for (let s = 0; s < seconds; s++) { time.pass(1_000); c.transport.tick(); } };
  return c;
}

test("a lost connection is tried again after 1, 2, 4, 8, 16 and then every 30 seconds", () => {
  const { transport, sockets, time, seen } = client();
  transport.start();
  assert.deepEqual([transport.state, sockets.last.url], ["connecting", "ws://relay/v1/room/x"]);
  for (const wait of [1, 2, 4, 8, 16, 30, 30]) {
    const before = sockets.all.length;
    sockets.last.end(1006);
    assert.equal(transport.state, "offline");
    time.pass(wait * 1_000 - 1);
    assert.equal(sockets.all.length, before, `${wait} s`);
    time.pass(1);
    assert.equal(sockets.all.length, before + 1, `${wait} s`);
  }
  assert.equal(transport.losses, 7);
  assert.ok(!seen.includes("full"));
});

test("hearing the relay starts the waits from the beginning", () => {
  const { transport, sockets, time } = client();
  transport.start();
  sockets.last.end(1006);
  time.pass(1_000);
  sockets.last.end(1006);
  time.pass(2_000);
  sockets.last.open();
  assert.equal(transport.losses, 2, "an open socket isn't an answer");
  sockets.last.say("relay 2");
  assert.equal(transport.losses, 0);
  for (const code of [1011, 4001, 4003]) {
    sockets.last.end(code);
    assert.deepEqual([transport.state, time.waits()], ["offline", [1_000]], `${code}`);
    time.pass(1_000);
    sockets.last.open();
    sockets.last.say("relay 2");
  }
});

test("a full group ends it only for somebody never let in", () => {
  const c = client();
  c.transport.start();
  c.sockets.last.open();
  c.sockets.last.end(4001);
  assert.deepEqual([c.transport.state, c.seen.at(-1), c.time.waits()], ["stopped", "full", []]);
  const inside = client().online();
  inside.sockets.last.end(4001);
  assert.deepEqual([inside.transport.state, inside.seen.includes("full")], ["offline", false], "their own lost connection may hold the place");
});

test("two refused messages in a row are told apart from a bad connection", () => {
  const { transport, sockets, time } = client().online();
  const refuse = () => { sockets.last.end(4002); time.pass(1_000); sockets.last.open(); sockets.last.say("relay 2"); };
  refuse();
  assert.equal(transport.isRefused, false);
  refuse();
  assert.equal(transport.isRefused, true);
  const text = sealed();
  transport.send(text);
  sockets.last.say(`got ${messageId(text)}`);
  assert.equal(transport.isRefused, false);
});

test("a message unanswered for 25 seconds, or 12 seconds of connecting, counts as lost", () => {
  const c = client();
  c.transport.start();
  c.tick(12);
  assert.equal(c.transport.state, "connecting");
  c.tick(1);
  assert.equal(c.transport.state, "offline");
  const { transport, sockets, tick } = client().online();
  const texts = [sealed(), sealed(), sealed()];
  transport.send(texts[0]);
  tick(20);
  texts.slice(1).forEach((text) => transport.send(text));
  // The first was dropped by a busy relay. A later one's confirmation settles it.
  sockets.last.say(`got ${messageId(texts[1])}`);
  tick(25);
  assert.equal(transport.state, "online");
  sockets.last.say(`0 ${sealed()}`);
  tick(1);
  assert.equal(transport.state, "offline", "what friends say doesn't prove that they hear this rider");
  assert.ok(sockets.all[0].closedWith !== undefined && !transport.send(sealed()));
});

test("after a change of network the relay has five seconds to confirm", () => {
  const { transport, sockets, time, tick } = client().online();
  const before = sealed(), after = sealed();
  transport.send(before);
  transport.wake();
  transport.send(after);
  sockets.last.say(`got ${messageId(before)}`);
  tick(5);
  assert.equal(transport.state, "online");
  tick(1);
  assert.deepEqual([transport.state, time.waits()], ["offline", [1_000]], "only what was sent since counts");
  time.pass(1_000);
  sockets.last.open();
  sockets.last.say("relay 2");
  transport.wake();
  const proof = sealed();
  transport.send(proof);
  sockets.last.say(`got ${messageId(proof)}`);
  tick(20);
  assert.equal(transport.state, "online");
  sockets.last.end(1006);
  sockets.last.end(1006);
  const tries = sockets.all.length;
  transport.wake();
  assert.deepEqual([sockets.all.length, transport.state, time.waits()], [tries + 1, "connecting", []], "at once, with signal back");
});

test("a page that slept asks the relay before it gives up", () => {
  const { transport, time } = client().online();
  transport.send(sealed());
  time.pass(60_000);
  transport.wake();
  transport.tick();
  assert.equal(transport.state, "online", "the answer may be waiting to be read");
});

test("a hidden page does not connect", () => {
  const c = client().online();
  c.visible = false;
  c.sockets.last.end(1006);
  c.time.pass(600_000);
  c.transport.wake();
  assert.deepEqual([c.sockets.all.length, c.transport.state], [1, "offline"]);
  c.visible = true;
  c.transport.wake();
  assert.deepEqual([c.sockets.all.length, c.transport.state], [2, "connecting"]);
});

test("the page's own goodbye is not a loss", () => {
  const { transport, sockets, time, seen } = client().online(), goodbye = sealed();
  transport.stop(goodbye);
  assert.deepEqual([sockets.last.sent, sockets.last.closedWith, transport.state], [[goodbye], 1000, "stopped"]);
  const before = seen.length;
  sockets.last.end(1005);
  sockets.last.say("relay 2");
  time.pass(60_000);
  transport.wake();
  transport.tick();
  assert.deepEqual([sockets.all.length, seen.length, transport.state], [1, before, "stopped"]);
});
