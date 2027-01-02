import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { after, before, test } from "node:test";
import { startRelay } from "./support/relay-server.js";

const PUBLIC = fileURLToPath(new URL("../public/", import.meta.url));
const POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; "
  + "connect-src 'self' https://tiles.openfreemap.org; worker-src 'self'; manifest-src 'self'; "
  + "frame-ancestors 'none'; base-uri 'none'; form-action 'none'";
const VENDORED = /^vendor\/maplibre-gl-[\d.]+\/(?:maplibre-gl\.mjs|maplibre-gl-worker\.mjs|maplibre-gl\.css|LICENSE\.txt)$/;
const ALLOWED = [/^join\.(?:html|css)$/, /^manifest\.webmanifest$/, /^sw\.js$/, /^app\/[a-z0-9-]+\.js$/,
  /^icons\/[a-z0-9-]+\.png$/, /^styles\/[a-z0-9-]+\.json$/, VENDORED];

// What wrangler uploads: everything on disk but its own two files and what .assetsignore names.
const files = readdirSync(PUBLIC, { recursive: true, withFileTypes: true })
  .filter((entry) => entry.isFile())
  .map((entry) => `${entry.parentPath}/${entry.name}`.replaceAll("//", "/").slice(PUBLIC.length))
  .filter((name) => !["_headers", ".assetsignore"].includes(name) && !/(?:^|\/)\.DS_Store$|\.map$/.test(name));
const address = (name) => (name === "join.html" ? "/join" : `/${name}`);
const read = (name) => readFileSync(PUBLIC + name, "utf8");

let relay;
before(async () => { relay = await startRelay(); });
after(() => relay.close());
const get = (path, method = "GET") => fetch(relay.origin + path, { method, redirect: "manual" });

test("the page and every file under it carry one strict policy", { timeout: 20_000 }, async () => {
  assert.ok(files.includes("join.html"));
  for (const name of files) {
    const answer = await get(address(name)), { headers } = answer;
    await answer.arrayBuffer();
    assert.equal(answer.status, 200, name);
    // A second policy would come after a comma, and browsers enforce both.
    assert.equal(headers.get("content-security-policy"), POLICY, name);
    assert.ok(!POLICY.includes(","));
    assert.equal(headers.get("referrer-policy"), "no-referrer", name);
    assert.equal(headers.get("cross-origin-opener-policy"), "same-origin", name);
    assert.match(headers.get("strict-transport-security"), /max-age=31536000; includeSubDomains/);
    assert.match(headers.get("permissions-policy"), /geolocation=\(self\), screen-wake-lock=\(self\)/);
    assert.equal(headers.get("x-content-type-options"), "nosniff", name);
  }
});

test("vendored files are kept for a year, the rest is checked every time", { timeout: 20_000 }, async () => {
  assert.ok(files.length > 0);
  for (const name of files) {
    const answer = await get(address(name), "HEAD");
    assert.equal(answer.headers.get("cache-control"), name.startsWith("vendor/")
      ? "public, max-age=31536000, immutable" : "public, max-age=0, must-revalidate", name);
  }
});

test("the page has nothing inline and names only its own files", () => {
  const page = read("join.html");
  assert.ok(!/<style|\sstyle\s*=|\son[a-z]+\s*=/i.test(page));
  for (const [, inside] of page.matchAll(/<script[^>]*>(.*?)<\/script>/gs)) assert.equal(inside, "");
  const named = [...page.matchAll(/\s(?:href|src)="([^"]*)"/g)].map(([, value]) => value);
  assert.ok(named.length >= 4);
  for (const path of named) assert.ok(files.includes(path.slice(1)) && path.startsWith("/"), path);
  // Until the script has looked, none of them is known to be true.
  const screens = page.match(/<section[^>]*>/g);
  assert.ok(screens.length === 4 && screens.every((screen) => screen.endsWith(" hidden>")), `${screens}`);
});

test("the secret is taken before anything else runs", () => {
  const statements = read("app/main.js").split("\n").filter((line) => line && !/^(?:import .*;|\/\/.*)$/.test(line));
  assert.equal(statements[0], "let secret = takeFragment(location, history);");
  const own = files.filter((name) => name.startsWith("app/") && name !== "app/map.js").sort();
  for (const name of own) assert.ok(!/vendor\/|styles\/|openfreemap/.test(read(name)), name);
  const preloaded = [...read("join.html").matchAll(/<link rel="modulepreload" href="\/([^"]+)">/g)].map(([, name]) => name).sort();
  assert.deepEqual(preloaded, own);
});

test("old addresses lead to the page and nothing else is published", { timeout: 20_000 }, async () => {
  for (const path of ["/join/", "/join.html"]) {
    const answer = await get(path);
    assert.equal(answer.status, 307, path);
    assert.equal(answer.headers.get("location"), "/join", path);
  }
  for (const path of ["/", "/JOIN", "/_headers", "/.assetsignore", "/.DS_Store"]) {
    assert.equal((await get(path)).status, 404, path);
  }
  assert.equal((await get("/join", "POST")).status, 405);
  for (const name of files) assert.ok(ALLOWED.some((pattern) => pattern.test(name)), name);
});

test("the page can be put on the Home Screen without a secret in it", { timeout: 20_000 }, async () => {
  assert.match(read("join.html"), /<link rel="manifest" href="\/manifest\.webmanifest">/);
  const answer = await get("/manifest.webmanifest"), manifest = await answer.json();
  assert.match(answer.headers.get("content-type"), /^application\/manifest\+json/);
  assert.deepEqual([manifest.id, manifest.start_url, manifest.scope], ["/join", "/join", "/"]);
  assert.ok(!/[#?]/.test(manifest.id + manifest.start_url + manifest.scope));
  assert.ok(manifest.icons.length === 3 && manifest.icons.some(({ purpose }) => purpose === "maskable"));
  for (const { src, sizes, type } of manifest.icons) {
    const picture = readFileSync(PUBLIC + src.slice(1));
    // Width and height are the first two numbers of a PNG's first chunk.
    assert.deepEqual([type, sizes, picture.toString("latin1", 1, 4)], ["image/png", `${picture.readUInt32BE(16)}x${picture.readUInt32BE(20)}`, "PNG"], src);
  }
});

test("the page's code never builds markup from text and logs nothing", () => {
  const never = ["innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "setHTML", "eval(", "new Function",
    "console.", "localStorage", "sessionStorage", "hash: true", "importScriptInWorkers", "setRTLTextPlugin"];
  const code = files.filter((name) => name.startsWith("app/") || name === "sw.js");
  assert.ok(code.length > 0);
  for (const name of code) for (const word of never) assert.ok(!read(name).includes(word), `${name}: ${word}`);
});
