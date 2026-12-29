import assert from "node:assert/strict";
import { test } from "node:test";
import { looksEmbedded, missing, platform } from "../public/app/platform.js";

const iPhone = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1";
const mac = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Safari/605.1.15";
const android = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
const firefox = "Mozilla/5.0 (X11; Linux x86_64; rv:126.0) Gecko/20100101 Firefox/126.0";

test("an iPhone is offered the app first and an Android phone is not offered it", () => {
  assert.equal(platform(iPhone, 5), "apple");
  assert.equal(platform(iPhone.replaceAll("iPhone;", "iPod touch;"), 5), "apple");
  assert.equal(platform(mac, 5), "apple", "an iPad calls itself a Mac");
  assert.equal(platform(mac, 0), "other");
  assert.equal(platform(android, 5), "android");
  assert.equal(platform(firefox, 0), "other");
});

test("a browser inside a chat app is recognised", () => {
  for (const agent of [iPhone, mac, android, firefox]) assert.equal(looksEmbedded(agent), false, agent);
  for (const agent of [iPhone.replace(" Version/18.5", "").replace(" Safari/604.1", ""), android.replace("; K)", "; K; wv)"), `${iPhone} Instagram 300.0`,
    `${android} [FB_IAB/FB4A;FBAV/400.0]`, `${iPhone} [FBAN/FBIOS]`, `${android} Line/13.1`, `${android} MicroMessenger/8.0`]) {
    assert.equal(looksEmbedded(agent), true, agent);
  }
});

test("a browser too old for the page is told so", () => {
  const good = { crypto: { subtle: {}, randomUUID() {} }, Intl: { Segmenter: class {} }, indexedDB: {}, WebSocket: class {}, navigator: { locks: {} } };
  assert.deepEqual(missing(good), []);
  assert.deepEqual(missing({ ...good, crypto: { randomUUID() {} }, Intl: {}, navigator: {} }), ["crypto.subtle", "Intl.Segmenter", "navigator.locks"]);
  assert.equal(missing({}).length, 6);
});
