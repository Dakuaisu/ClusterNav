import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { makeCatalogue, written } from '../lib/catalogue.mjs';
import { emptyMap } from '../lib/map-header.mjs';

function folder(t) {
  const path = mkdtempSync(join(tmpdir(), 'packs-'));
  t.after(() => rmSync(path, { recursive: true, force: true }));
  writeFileSync(join(path, 'aa-20260101.pmtiles'), emptyMap({ minZoom: 2, maxZoom: 13, box: [1, 2, 3, 4] }));
  writeFileSync(join(path, 'aa-r20260101.tar'), Buffer.alloc(1024, 1));
  return path;
}
const probe = { from: { lat: 1, lon: 2 }, to: { lat: 1.01, lon: 2 } };
const region = { id: 'aa', name: 'A', group: 'G', cells: [[1, 2, 3]], map: { build: '20260101', tiles: 'protomaps-4', file: 'aa-20260101.pmtiles' }, routing: { file: 'aa-r20260101.tar', tiles: 3, probe } };
const routing = { build: '20260101', valhalla: '3.9.2', data: '2026-01-01' };

test('a routing part needs a routing build', (t) => {
  const path = folder(t);
  assert.throws(() => makeCatalogue({ folder: path, regions: [region], generated: 'now' }), /no routing build/);
  assert.equal(makeCatalogue({ folder: path, regions: [{ ...region, routing: undefined }], generated: 'now' }).routing, undefined);
});

test('a name that returns with other bytes is refused', (t) => {
  const path = folder(t), first = makeCatalogue({ folder: path, regions: [region], routing, generated: 'now' });
  assert.deepEqual(makeCatalogue({ folder: path, regions: [region], routing, generated: 'now', previous: first }), first);
  writeFileSync(join(path, 'aa-r20260101.tar'), Buffer.alloc(1024, 2));
  assert.throws(() => makeCatalogue({ folder: path, regions: [region], routing, generated: 'now', previous: first }), /published before with other bytes/);
});

test('checksums and sizes come from the files', (t) => {
  const path = folder(t), made = makeCatalogue({ folder: path, regions: [region], routing, base: 'https://example.org/', generated: 'now' });
  const [{ map, routing: tiles }] = made.regions;
  assert.deepEqual([map.minZoom, map.maxZoom, map.bytes, map.format], [2, 13, 127, 'pmtiles']);
  assert.equal(tiles.sha256, createHash('sha256').update(Buffer.alloc(1024, 1)).digest('hex'));
  assert.deepEqual([tiles.bytes, tiles.tiles, tiles.probe, made.schema, made.base], [1024, 3, probe, 1, 'https://example.org/']);
  assert.match(written(made), /\[1, 2, 3\]/);
  writeFileSync(join(path, 'aa-20260101.pmtiles'), 'not a map');
  assert.throws(() => makeCatalogue({ folder: path, regions: [region], routing, generated: 'now' }), /not a PMTiles file/);
  assert.throws(() => makeCatalogue({ folder: path, regions: [{ ...region, map: undefined }, { ...region, map: undefined }], routing, generated: 'now' }), /there twice/);
});
