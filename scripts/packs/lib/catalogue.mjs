// The list of packs that the app reads: catalog.json, schema 1. Its rules are the app's too (PackCatalogue in RideCore).
import { createHash } from 'node:crypto';
import { closeSync, existsSync, openSync, readFileSync, readSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { HEADER, readHeader } from './map-header.mjs';

export const LICENCE = 'Map and routing data © OpenStreetMap contributors, Open Database License 1.0, https://www.openstreetmap.org/copyright';
const LARGEST = 4_000_000_000;

function measure(folder, file) {
  if (!/^[a-z0-9][a-z0-9-]{0,59}\.(pmtiles|tar)$/.test(file)) throw new Error(`${file} is not a name the app takes`);
  const path = join(folder, file), bytes = statSync(path).size, hash = createHash('sha256'), piece = Buffer.alloc(1 << 20);
  if (bytes < 1 || bytes > LARGEST) throw new Error(`${file} has ${bytes} bytes`);
  const handle = openSync(path, 'r');
  let start = Buffer.alloc(0);
  for (let count; (count = readSync(handle, piece)) > 0;) {
    if (start.length === 0) start = Buffer.from(piece.subarray(0, Math.min(count, HEADER)));
    hash.update(piece.subarray(0, count));
  }
  closeSync(handle);
  return { file, bytes, sha256: hash.digest('hex'), start };
}

/**
 * `regions` is [{ id, name, group, cells, map?: { build, tiles, file }, routing?: { file, tiles, probe } }], the files in
 * `folder`. `previous` is an older catalogue: a name in it may only come back with the same bytes, because a download may
 * be half way through it.
 */
export function makeCatalogue({ folder, regions, routing, base, generated, previous }) {
  if (regions.length > 500) throw new Error('more than 500 regions');
  const known = new Map((previous?.regions ?? []).flatMap((r) => [r.map, r.routing]).filter(Boolean).map((part) => [part.file, part.sha256]));
  const checked = (file) => {
    const { start, ...part } = measure(folder, file);
    if (known.has(file) && known.get(file) !== part.sha256) throw new Error(`${file} was published before with other bytes: give it another build id`);
    return { start, part };
  };
  const seen = new Set();
  return {
    schema: 1, generated, licence: LICENCE, ...(base && { base }), ...(routing && { routing }),
    regions: regions.map(({ id, name, group, cells, map, routing: tiles }) => {
      if (!/^[a-z0-9][a-z0-9-]{1,23}$/.test(id) || seen.has(id)) throw new Error(`${id} is no id for a region, or there twice`);
      seen.add(id);
      if ([name, group].some((text) => !text || text.length > 60) || cells.length < 1 || cells.length > 2000) throw new Error(`${id} has no proper name, group or cells`);
      const region = { id, name, group, cells };
      if (map) {
        const { start, part } = checked(map.file), header = readHeader(start);
        if (header.end > part.bytes) throw new Error(`${map.file} is cut short`);
        region.map = { format: 'pmtiles', build: map.build, tiles: map.tiles, minZoom: header.minZoom, maxZoom: header.maxZoom, ...part };
      }
      if (tiles) {
        if (!routing) throw new Error(`${id} has routing tiles, and the catalogue names no routing build`);
        region.routing = { format: 'tiles-tar', ...checked(tiles.file).part, tiles: tiles.tiles, probe: tiles.probe };
      }
      return region;
    }),
  };
}

/** A run of cells to a line. */
export const written = (catalogue) => `${JSON.stringify(catalogue, null, 1).replace(/\[\s+(\d+),\s+(\d+),\s+(\d+)\s+\]/g, '[$1, $2, $3]')}\n`;
export const readPrevious = (path) => (path && existsSync(path) ? JSON.parse(readFileSync(path, 'utf8')) : undefined);
