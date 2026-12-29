#!/usr/bin/env node
// Cuts the routing archive of one region out of a build of a larger one.
//
//   node scripts/packs/cut-routing.mjs <region.json> <tiles folder> <out.tar> [ring]
//
// It holds the finest tiles of the region's cells and of `ring` rings of cells around them (1 unless given), so that a
// road that crosses the border and comes back is there, and every coarser tile above any of those.
import { createHash } from 'node:crypto';
import { closeSync, existsSync, openSync, readFileSync, statSync, writeSync } from 'node:fs';
import { join } from 'node:path';
import { cellsOf, grown, tilesFor } from './lib/grid.mjs';
import { archive } from './lib/tar.mjs';

const [regionFile, tiles, out, ring = '1'] = process.argv.slice(2);
if (!out || !/^\d$/.test(ring)) {
  console.error('cut-routing.mjs <region.json> <tiles folder> <out.tar> [ring]');
  process.exit(2);
}
const region = JSON.parse(readFileSync(regionFile, 'utf8'));
const levels = tilesFor(grown(cellsOf(region.cells), Number(ring)));
const files = levels.map((names) => names.filter((name) => existsSync(join(tiles, name)))
  .map((name) => ({ name, size: statSync(join(tiles, name)).size, read: () => readFileSync(join(tiles, name)) })));
if (files[2].length === 0) {
  console.error(`${tiles} has no tile of ${region.id}`);
  process.exit(1);
}
const hash = createHash('sha256'), handle = openSync(out, 'w');
let bytes = 0;
for (const piece of archive(files.flat())) {
  writeSync(handle, piece);
  hash.update(piece);
  bytes += piece.length;
}
closeSync(handle);
const total = (some) => some.reduce((sum, { size }) => sum + size, 0);
console.log(JSON.stringify({
  id: region.id, ring: Number(ring), bytes, sha256: hash.digest('hex'), tiles: files.flat().length,
  largestTile: Math.max(...files.flat().map(({ size }) => size)), levels: files.map((some, level) => ({ level, asked: levels[level].length, files: some.length, bytes: total(some) })),
}));
