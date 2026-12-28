import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { buildMessage, called, cleanName, decodeMessage, encodeMessage, parseFrame, shortLabel, toPosition } from "../public/app/codec.js";
import { deriveGroup, MAX_SEALED, seal } from "../public/app/crypto.js";
import { secretBytes } from "../public/app/invite.js";

const vectors = JSON.parse(readFileSync(new URL("./vectors/group-vectors.json", import.meta.url), "utf8"));
const now = vectors.now * 1_000;
const rider = "0f8fad5b-d9cb-469f-a165-70867728950e";
const decode = (text) => decodeMessage(new TextEncoder().encode(text), now);
const coords = { latitude: 12.9716, longitude: 77.5946, accuracy: 12, speed: null, heading: null };

test("what the relay says itself is told apart from messages", () => {
  assert.deepEqual(parseFrame("relay 2"), { kind: "version", version: 2 });
  assert.deepEqual(parseFrame("got AAECAwQFBgcICQoL"), { kind: "got", id: "AAECAwQFBgcICQoL" });
  assert.deepEqual(parseFrame("1500 abc"), { kind: "message", heldMs: 1_500, sealed: "abc" });
  assert.equal(parseFrame("86399999 abc").heldMs, 86_399_999);
  for (const text of ["", "relay", "relay x", "got", "got short", "later news", "-5 abc", "1.5 abc", "86400000 abc", "123456789 abc", " abc"]) {
    assert.equal(parseFrame(text), null, text);
  }
});

test("messages are accepted or dropped as the app decides", () => {
  for (const { name, plaintext, opens, keeps } of vectors.messages) {
    const message = decode(plaintext);
    assert.equal(message !== null, opens, name);
    if (!message) continue;
    const kept = { ...message, ...message.position };
    const found = ["position", "speed", "course", "role", "meet", "plan"].filter((key) => kept[key] !== undefined);
    assert.deepEqual(found, keeps, name);
  }
  for (const text of ["", "null", "[]", "5", "{"]) assert.equal(decode(text), null, text);
  assert.equal(decodeMessage(Uint8Array.of(0x22, 0xff, 0x22), now), null, "not text");
});

test("a rider is the same in capitals and small letters", () => {
  const { plaintext } = vectors.sealed.find(({ name }) => name === "written by a browser");
  assert.equal(decode(plaintext.replace(rider, rider.toUpperCase())).rider, rider);
});

test("names and labels are cleaned as the app cleans them", () => {
  for (const { text, result } of vectors.cleaned) assert.equal(cleanName(text), result, JSON.stringify(text));
  for (const { text, result } of vectors.labels) assert.equal(shortLabel(text), result, JSON.stringify(text));
  assert.deepEqual([called("Asha"), called("")], ["Asha", "A rider"]);
});

test("a position is clamped so that iPhones keep the message", () => {
  assert.deepEqual(toPosition(coords, now - 400, now), { at: { latitude: 12.9716, longitude: 77.5946 }, accuracy: 12, age: 0.4 });
  assert.equal(toPosition({ ...coords, accuracy: 25_000 }, now, now), null);
  for (const bad of [{ latitude: NaN }, { latitude: 90.5 }, { longitude: -181 }, { accuracy: -1 }, { accuracy: null }]) {
    assert.equal(toPosition({ ...coords, ...bad }, now, now), null, JSON.stringify(bad));
  }
  const age = (fixed) => toPosition(coords, fixed, now).age;
  assert.deepEqual([age(now + 5_000), age(NaN), age(0)], [0, 0, 86_400], "from the future, unknown, ages ago");
  const extra = (more) => { const { speed, course } = toPosition({ ...coords, ...more }, now, now); return [speed, course]; };
  assert.deepEqual(extra({ speed: 8.34, heading: 180.96 }), [8.3, 181]);
  assert.deepEqual(extra({ speed: 151, heading: NaN }), [undefined, undefined]);
  assert.deepEqual(extra({ speed: 0, heading: 359.97 }), [0, undefined], "360 isn't a course");
  assert.deepEqual(toPosition({ ...coords, latitude: -12.97161234, longitude: 77.59465678 }, now, now).at, { latitude: -12.971612, longitude: 77.594657 });
});

test("what the page writes, the page and the vectors' rules can read", () => {
  const position = toPosition({ ...coords, speed: 8.3, heading: 181 }, now - 400, now);
  const note = { id: "6fa459ea-ee8a-4ca4-894e-db77e160355e", kind: "wait" };
  const meet = { at: { latitude: 13, longitude: 77.6 }, by: "Ravi", set: now };
  const state = { rider, sent: now, name: " Meera ", position, note, meet };
  assert.deepEqual(decodeMessage(encodeMessage(buildMessage(state)), now), { rider, sent: now, name: "Meera", position, note, meet });
  const text = (more) => new TextDecoder().decode(encodeMessage(buildMessage({ rider, sent: now, name: "Meera", ...more })));
  assert.equal(text({}), `{"v":1,"rider":"${rider}","sent":${now},"name":"Meera"}`);
  assert.equal(text({ position: null, note: null, meet: null, leaving: false }), text({}), "nothing is written as null");
  assert.deepEqual(JSON.parse(text({ meet: { ...meet, at: null } })).meet, { by: "Ravi", set: now }, "called off");
  assert.deepEqual(decode(text({ position, note, meet, leaving: true })), { rider, sent: now, name: "Meera", leaving: true });
});

test("nothing the page can write is longer than the relay allows", async () => {
  const { key } = await deriveGroup(secretBytes(vectors.fragment)), longest = "𝕏".repeat(24);
  const position = toPosition({ latitude: -12.971612, longitude: -177.594657, accuracy: 9_999.9, speed: 149.9, heading: 359.9 }, 0, now);
  const note = { id: rider, kind: "pullOver" }, meet = { at: position.at, by: longest, set: Number.MAX_SAFE_INTEGER };
  const bytes = encodeMessage(buildMessage({ rider, sent: Number.MAX_SAFE_INTEGER, name: longest, position, note, meet }));
  const sealed = await seal(key, bytes);
  assert.ok(sealed.length < MAX_SEALED / 2, `${sealed.length} characters`);
});
