import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fromBase64, toBase64 } from "../public/app/base64.js";
import { parseFrame } from "../public/app/codec.js";
import { deriveGroup, derive, MAX_SEALED, messageId, open, SEALED, seal } from "../public/app/crypto.js";
import { inviteLink, secretBytes } from "../public/app/invite.js";

const file = new URL("./vectors/group-vectors.json", import.meta.url);
const vectors = JSON.parse(readFileSync(file, "utf8"));
const hex = (bytes) => Buffer.from(bytes).toString("hex");
const utf8 = (text) => new TextEncoder().encode(text);
const secret = secretBytes(vectors.fragment);

test("the room and key come out as the app's do", async () => {
  assert.equal(hex(secret), vectors.secretHex);
  assert.equal((await deriveGroup(secret)).room, vectors.room);
  // The key itself can't be read out, so its bytes are worked out again here.
  assert.equal(hex(await derive(secret, "clusternav group key v1", 32)), vectors.keyHex);
  assert.equal(inviteLink("relay.example.dev", vectors.fragment), vectors.link);
});

test("sealed vectors open, and seal to the same characters with the same nonce", async () => {
  const { key } = await deriveGroup(secret);
  assert.equal(vectors.sealed.length, 4);
  for (const { name, nonceHex, plaintext, base64, id } of vectors.sealed) {
    assert.equal(new TextDecoder().decode(await open(key, base64)), plaintext, name);
    assert.equal(await seal(key, utf8(plaintext), Uint8Array.from(Buffer.from(nonceHex, "hex"))), base64, name);
    assert.equal(messageId(base64), id, name);
  }
  assert.notEqual(await seal(key, utf8("{}")), await seal(key, utf8("{}")), "a nonce is never used twice");
});

test("frames open or not as the app decides", async () => {
  const { key } = await deriveGroup(secret);
  for (const { frame, opens, heldMs } of vectors.frames) {
    const parsed = parseFrame(frame), message = parsed?.kind === "message" && (await open(key, parsed.sealed));
    assert.equal(Boolean(message), opens, frame.slice(0, 30));
    if (opens) assert.equal(parsed.heldMs, heldMs);
  }
});

test("what another group sealed, or somebody changed, doesn't open", async () => {
  const { key } = await deriveGroup(secret), { key: other } = await deriveGroup(crypto.getRandomValues(new Uint8Array(16)));
  const [{ base64 }] = vectors.sealed, bytes = fromBase64(base64);
  bytes[20] ^= 1;
  assert.equal(await open(other, base64), null);
  assert.equal(await open(key, toBase64(bytes)), null);
  for (const text of ["", "!!", base64.replace(/.$/, ""), base64.replaceAll("+", "-"), ` ${base64}`, "A".repeat(MAX_SEALED + 4)]) {
    assert.equal(await open(key, text), null, text.slice(0, 20));
  }
});

test("a key made for a group can't be read out", async () => {
  const { key } = await deriveGroup(secret);
  await assert.rejects(crypto.subtle.exportKey("raw", key));
  assert.deepEqual([...key.usages].sort(), ["decrypt", "encrypt"]);
});

test("base64 is read only as the relay and iPhones read it", () => {
  const bytes = crypto.getRandomValues(new Uint8Array(1_508));
  assert.equal(toBase64(bytes), Buffer.from(bytes).toString("base64"));
  assert.deepEqual(fromBase64(toBase64(bytes)), bytes);
  assert.equal(toBase64(bytes).length <= MAX_SEALED, true);
  for (const text of ["AAA", "AA", "AA=", "-_-_", "AAAA\n", "A A=", "AA==AAAA"]) assert.equal(fromBase64(text), null, text);
  const relay = readFileSync(new URL("../src/index.js", import.meta.url), "utf8");
  assert.ok(relay.includes(`const SEALED = ${SEALED};`) && relay.includes(`const MAX_MESSAGE = ${MAX_SEALED};`), "the relay's own limits");
});

test("both copies of the vectors are the same", () => {
  const app = new URL("../../Packages/RideCore/Tests/RideCoreTests/Resources/group-vectors.json", import.meta.url);
  assert.ok(readFileSync(file).equals(readFileSync(app)));
});
