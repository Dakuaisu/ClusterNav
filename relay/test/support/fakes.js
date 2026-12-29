import { decodeMessage, encodeMessage } from "../../public/app/codec.js";
import { createClock } from "../../public/app/clock.js";
import { deriveGroup, messageId, open, seal } from "../../public/app/crypto.js";
import { createSession, TICK_MS } from "../../public/app/session.js";
import { createTransport } from "../../public/app/transport.js";

// Time that passes only when a test says so.
export function createTime(wall = 1_800_000_000_000) {
  let now = 0, asleep = 0, next = 1;
  const due = new Map();
  return {
    perfNow: () => now - asleep,
    wallNow: () => wall + now,
    timers: {
      setTimeout: (run, ms) => { due.set(next, { at: now + ms, run }); return next++; },
      clearTimeout: (id) => due.delete(id),
    },
    waits: () => [...due.values()].map(({ at }) => at - now),
    pass(ms) {
      const end = now + ms;
      for (;;) {
        const [first] = [...due].filter(([, { at }]) => at <= end).sort(([, a], [, b]) => a.at - b.at);
        if (!first) break;
        due.delete(first[0]);
        now = Math.max(now, first[1].at);
        first[1].run();
      }
      now = end;
    },
    // The phone slept: no timer ran, and the browser's own clock stood still.
    sleep(ms) { now += ms; asleep += ms; },
  };
}

export function createSockets() {
  const all = [];
  class FakeSocket {
    constructor(url) { Object.assign(this, { url, sent: [], unanswered: [], closedWith: undefined }); all.push(this); }
    send(text) { this.sent.push(text); this.unanswered.push(text); }
    close(code) { this.closedWith = code ?? null; }
    open() { this.onopen?.({}); }
    say(data) { this.onmessage?.({ data }); }
    end(code) { this.onclose?.({ code }); }
    // As the relay does: everything it passed on, in order.
    answer() { this.unanswered.splice(0).forEach((text) => this.say(`got ${messageId(text)}`)); }
  }
  return { FakeSocket, all, get last() { return all.at(-1); } };
}

export const group = await deriveGroup(new Uint8Array(16));

// A whole client on a fake socket. `answers` is a relay that confirms what it gets.
export function createHarness({ time = createTime(), answers = true, ...more } = {}) {
  const sockets = createSockets(), saves = [], h = { time, sockets, saves, answers, visible: true };
  const clock = createClock(time);
  h.session = createSession({
    group, rider: "0f8fad5b-d9cb-469f-a165-70867728950e", name: "Meera", joinedAt: time.wallNow(), clock, wallNow: time.wallNow,
    connect: (on) => createTransport({
      url: "ws://relay/v1/room/x", now: clock.now, timers: time.timers, WebSocketImpl: sockets.FakeSocket, isVisible: () => h.visible, on,
    }),
    store: { saveRide: async (ride) => saves.push(ride), forgetRide: async () => saves.push(null) },
    onChange: () => {}, ...more,
  });
  let read = 0;
  h.settle = async () => { await h.session.settled(); if (h.answers) { sockets.last?.answer(); await h.session.settled(); } };
  // Everything sent since the last look, on whatever connection.
  h.sent = async () => {
    await h.settle();
    const all = sockets.all.flatMap(({ sent }) => sent), fresh = all.slice(read);
    read = all.length;
    return Promise.all(fresh.map(async (text) => decodeMessage(await open(group.key, text), time.wallNow())));
  };
  h.pass = async (seconds) => {
    for (let left = seconds * 1_000; left > 0; left -= TICK_MS) {
      time.pass(Math.min(left, TICK_MS));
      h.session.tick();
      await h.settle();
    }
  };
  h.online = async () => {
    h.session.start();
    sockets.last.open();
    sockets.last.say("relay 2");
    await h.settle();
    return h;
  };
  h.hear = async (message, held = 0) => {
    sockets.last.say(`${held} ${await seal(group.key, encodeMessage({ v: 1, ...message }))}`);
    await h.settle();
  };
  h.fix = (speed = 10, more = {}) => ({ coords: { latitude: 12.97, longitude: 77.59, accuracy: 5, speed, heading: 90, ...more }, timestamp: time.wallNow() });
  return h;
}
