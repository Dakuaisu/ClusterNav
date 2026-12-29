import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { appLink, findInvite, parseFragment, secretBytes, takeFragment } from "../public/app/invite.js";

const vectors = JSON.parse(readFileSync(new URL("./vectors/group-vectors.json", import.meta.url), "utf8"));

test("the page finds the secret at the start of the fragment, whatever follows", () => {
  for (const { hash, secret } of vectors.fragments) assert.equal(parseFragment(hash), secret, hash);
  const secret = "AAECAwQFBgcICQoLDA0O_-";
  assert.equal(appLink("relay.example", secret), `n250ride://group?relay=relay.example#${secret}`);
});

test("the secret leaves the address before anything else happens", () => {
  const calls = [], history = { replaceState: (...given) => calls.push(given) };
  assert.equal(takeFragment({ hash: `#${vectors.fragment}` }, history), vectors.fragment);
  assert.deepEqual(calls, [[null, "", "/join"]]);
  assert.equal(takeFragment({ hash: "#short" }, history), null, "an invitation that lost its end");
  assert.equal(calls.length, 2);
  assert.equal(takeFragment({ hash: "" }, history), undefined, "none at all");
  assert.equal(calls.length, 2);
});

test("a pasted link is read as the app reads it", () => {
  for (const { text, ownRelay, kind, relay } of vectors.links) {
    const found = findInvite(text, ownRelay);
    assert.equal(found?.kind ?? null, kind, text);
    if (kind !== "invitation") continue;
    assert.equal(found.relay, relay, text);
    // Not the characters: the last one has bits to spare, and the app ignores them.
    assert.equal(Buffer.from(secretBytes(found.secret)).toString("hex"), vectors.secretHex, text);
  }
  assert.equal(findInvite(`https://other.example/join#us ${vectors.link}`, "other.example").kind, "invitation", "the first complete one");
});

test("a secret is sixteen bytes or none", () => {
  for (const text of ["", "short", `${vectors.fragment}A`, vectors.fragment.replace(/.$/, "="), vectors.fragment.replace(/.$/, "+")]) {
    assert.equal(secretBytes(text), null, text);
  }
});
