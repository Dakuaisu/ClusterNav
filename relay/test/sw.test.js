import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readdirSync, readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";

const root = new URL("../public/", import.meta.url), source = readFileSync(new URL("sw.js", root), "utf8");
const names = (folder) => readdirSync(new URL(folder, root)).filter((name) => name !== ".DS_Store").sort().map((name) => `/${folder}${name}`);

// The worker with stand-ins for the browser, and everything it handed to the cache.
function worker({ kept = ["shell-old", "other"] } = {}) {
  const listeners = {}, given = [], deleted = [], asked = [], calls = [];
  const cache = (name) => ({
    addAll: async (paths) => given.push(...paths),
    match: async (path) => { given.push(path); return `${name} ${path}`; },
  });
  const context = vm.createContext({
    URL, Promise,
    self: { location: { origin: "https://relay.example" }, addEventListener: (event, run) => { listeners[event] = run; },
      skipWaiting: () => calls.push("skipWaiting"), clients: { claim: () => calls.push("claim"), matchAll: () => calls.push("matchAll") } },
    caches: { open: async (name) => { given.push(name); return cache(name); }, keys: async () => kept, delete: async (name) => deleted.push(name) },
    fetch: async (request) => { asked.push(request); return "network"; },
  });
  vm.runInContext(source, context);
  const run = async (event, more = {}) => {
    let waited = null, answer;
    listeners[event]({ ...more, waitUntil: (promise) => { waited = promise; }, respondWith: (promise) => { answer = promise; } });
    await waited;
    return answer === undefined ? undefined : answer;
  };
  const get = (url, more) => run("fetch", { request: { method: "GET", mode: "cors", url: new URL(url, "https://relay.example").href, ...more } });
  return { run, get, given, deleted, asked, calls, shell: [...vm.runInContext("SHELL", context)], version: vm.runInContext("VERSION", context) };
}

test("the shell is exactly the page's own files, and the version changes with them", async () => {
  const w = worker();
  assert.deepEqual(w.shell, ["/join", "/join.css", "/manifest.webmanifest", ...names("app/"), ...names("icons/")]);
  const hash = createHash("sha256");
  for (const path of w.shell) hash.update(readFileSync(new URL(path === "/join" ? "join.html" : path.slice(1), root)));
  const version = hash.digest("hex").slice(0, 16);
  assert.equal(w.version, version, `a file of the page has changed. In public/sw.js: const VERSION = "${version}";`);
  await w.run("install");
  assert.deepEqual(w.given, [`shell-${version}`, ...w.shell]);
  await w.run("activate");
  assert.deepEqual(w.deleted, ["shell-old"], "nothing but its own old files");
});

test("the relay, the map and other hosts are left alone", async () => {
  const w = worker();
  for (const url of ["/v1/room/0123456789abcdef0123456789abcdef", "/vendor/maplibre-gl-6.23.1/maplibre-gl.mjs", "/styles/group-dark.json", "/", "/sw.js",
    "https://tiles.openfreemap.org/planet", "https://other.example/join.css"]) assert.equal(await w.get(url), undefined, url);
  assert.equal(await w.get("/join.css", { method: "POST" }), undefined);
  assert.equal(await w.get("/v1/room/x", { mode: "navigate" }), undefined);
  assert.deepEqual([w.given, w.asked], [[], []]);
  assert.equal(await w.get("/join.css"), `shell-${w.version} /join.css`);
});

test("an address with a secret is never handed to the cache", async () => {
  const w = worker();
  for (const url of ["/join#AAECAwQFBgcICQoLDA0ODw", "/join?from=chat#AAECAwQFBgcICQoLDA0ODw"]) {
    assert.equal(await w.get(url, { mode: "navigate" }), `shell-${w.version} /join`);
  }
  assert.deepEqual([...new Set(w.given)], [`shell-${w.version}`, "/join"]);
});

test("it does not take over an open page", async () => {
  const w = worker();
  await w.run("install");
  await w.run("activate");
  assert.deepEqual(w.calls, []);
  assert.ok(!/skipWaiting|claim|postMessage/.test(source));
});
