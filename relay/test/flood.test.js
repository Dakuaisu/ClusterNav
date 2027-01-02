import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const source = readFileSync(new URL("../src/index.js", import.meta.url), "utf8")
  .replace(/^import .*"cloudflare:workers";$/m, "class DurableObject { constructor(ctx) { this.ctx = ctx; } }");
const { Room } = await import(`data:text/javascript;base64,${Buffer.from(source).toString("base64")}`);

const START = 1_800_000_000_000;
const message = Buffer.alloc(28).toString("base64");

// Sends one message at each time, in milliseconds.
function flood(t, times) {
  const socket = { state: null, confirmed: 0, closed: null,
    serializeAttachment(state) { this.state = structuredClone(state); },
    deserializeAttachment() { return structuredClone(this.state); },
    send() { this.confirmed += 1; },
    close(code) { this.closed ??= code; } };
  const relay = new Room({ getWebSockets: () => [socket] });
  let now;
  t.mock.method(Date, "now", () => START + now);
  for (now of times) if (socket.closed === null) relay.webSocketMessage(socket, message);
  return socket;
}
const burst = (at, count = 10) => Array(count).fill(at);

test("a burst across the turn of a second keeps the connection", (t) => {
  const { confirmed, closed } = flood(t, [...burst(990), ...burst(1_000)]);
  assert.deepEqual([confirmed, closed], [10, null]);
});

test("a clock that steps back gives no extra messages", (t) => {
  const { confirmed, closed } = flood(t, [...burst(1_005), ...burst(995), ...burst(1_010)]);
  assert.deepEqual([confirmed, closed], [5, null]);
});

test("a clock that was far ahead doesn't silence a rider", (t) => {
  assert.equal(flood(t, [...burst(60_000), ...burst(1_000)]).confirmed, 10);
});

test("a flood that goes on ends the connection", (t) => {
  assert.equal(flood(t, [...burst(0), ...burst(1_000), ...burst(2_000)]).closed, 1008);
  assert.equal(flood(t, [...burst(0), ...burst(1_000), ...burst(5_000)]).closed, null);
});
