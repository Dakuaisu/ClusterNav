import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readdirSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { mapAllowed } from "../public/app/store.js";

const root = new URL("../public/", import.meta.url);
const read = (name) => readFileSync(new URL(name, root), "utf8");
// From the package that npm has for this version.
const ENGINE = {
  "maplibre-gl.mjs": "f99eb3be858d8282bb7d02c7b5523e733b5a1dbd2ed9fcd80ca0439d9ee2b2f5",
  "maplibre-gl-worker.mjs": "e3fcb6ebf12f6192267019387b9d430c84303a78102e8270340f5366099dbd57",
  "maplibre-gl.css": "f93fe18e5d97ae0253cd2466781e5fb0f44504f89506b8d7a6eb5913c10a5f08",
  "LICENSE.txt": "ee5fc05a0677eaf69601d2c7db0d9ecd6cc27c3abc1d0733bc9ed34707cf8ef2",
};

test("the vendored map engine is the published one", () => {
  const folder = "vendor/maplibre-gl-6.23.1/";
  assert.deepEqual(readdirSync(new URL("vendor/", root)).filter((name) => name !== ".DS_Store"), ["maplibre-gl-6.23.1"]);
  assert.deepEqual(readdirSync(new URL(folder, root)).filter((name) => name !== ".DS_Store").sort(), Object.keys(ENGINE).sort());
  for (const [name, hash] of Object.entries(ENGINE)) {
    assert.equal(createHash("sha256").update(readFileSync(new URL(folder + name, root))).digest("hex"), hash, name);
  }
});

test("the map style asks only the tile host, and for no pictures", () => {
  const text = read("styles/group-dark.json"), style = JSON.parse(text);
  assert.equal(style.sprite, undefined);
  assert.deepEqual(style.sources, { openmaptiles: { type: "vector", url: "https://tiles.openfreemap.org/planet" } });
  assert.ok(style.layers.length > 40);
  for (const { id, type, source, layout, paint } of style.layers) {
    assert.ok(type === "background" || source === "openmaptiles", id);
    const properties = { ...layout, ...paint };
    for (const name of Object.keys(properties)) assert.ok(!name.startsWith("icon-") && !name.endsWith("-pattern"), `${id}: ${name}`);
    if (properties["text-field"]) assert.deepEqual(properties["text-font"], ["Noto Sans Regular"], id);
  }
  for (const [address] of text.matchAll(/https?:\/\/[^"]*/g)) assert.ok(address.startsWith("https://tiles.openfreemap.org/"), address);
});

test("the map is loaded only after the visitor says yes", () => {
  assert.deepEqual([{ map: "yes" }, { map: "no" }, {}, { map: true }].map(mapAllowed), [true, false, false, false]);
  const main = read("app/main.js"), page = read("join.html");
  assert.equal(main.match(/map\.js/g).length, 1);
  assert.match(main, /await import\("\.\/map\.js"\)/);
  assert.ok(!/\/vendor\/|\/styles\//.test(page));
});
