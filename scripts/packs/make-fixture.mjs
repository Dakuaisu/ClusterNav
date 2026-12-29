#!/usr/bin/env node
// Writes the two made-up regions that the tests of the app and of RideCore install: Testland, a cell in Bengaluru, and
// Otherland, the cell east of it. Their tiles hold only their own names, so nothing can be routed or drawn with them.
//
//   node scripts/packs/make-fixture.mjs            # writes both copies
//   node scripts/packs/make-fixture.mjs <folder>   # writes one there
import { mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { makeCatalogue, written } from './lib/catalogue.mjs';
import { cellBox, tilesFor } from './lib/grid.mjs';
import { emptyMap } from './lib/map-header.mjs';
import { archive } from './lib/tar.mjs';

const ROOT = fileURLToPath(new URL('../../', import.meta.url));
export const COPIES = ['ClusterNavTests/Fixtures/packs/v1', 'Packages/RideCore/Tests/RideCoreTests/Resources/packs/v1'].map((path) => join(ROOT, path));
const REGIONS = [{ id: 'zz', name: 'Testland', group: 'Test', cells: [[411, 1030, 1030]] }, { id: 'zy', name: 'Otherland', group: 'Test', cells: [[411, 1031, 1031]] }];

export function writeFixture(folder) {
  rmSync(folder, { recursive: true, force: true });
  mkdirSync(folder, { recursive: true });
  const build = (routingBuild, suffix, name) => {
    const regions = REGIONS.map(({ cells, ...region }) => {
      const [row, column] = cells[0], { south, north, west, east } = cellBox([row, column]), names = tilesFor([[row, column]]).flat();
      const map = `${region.id}-20260101.pmtiles`, tar = `${region.id}-r${routingBuild}.tar`;
      writeFileSync(join(folder, map), emptyMap({ minZoom: 0, maxZoom: 14, box: [west, south, east, north] }));
      writeFileSync(join(folder, tar), Buffer.concat([...archive(names.map((tile) => {
        const data = Buffer.from(tile + suffix, 'latin1');
        return { name: tile, size: data.length, read: () => data };
      }))]));
      const middle = { lat: (south + north) / 2, lon: (west + east) / 2 };
      return {
        ...region, cells, map: { build: '20260101', tiles: 'protomaps-4', file: map },
        routing: { file: tar, tiles: names.length, probe: { from: middle, to: { lat: middle.lat + 0.01, lon: middle.lon } } },
      };
    });
    const date = `${routingBuild.slice(0, 4)}-${routingBuild.slice(4, 6)}-${routingBuild.slice(6)}`;
    writeFileSync(join(folder, name), written(makeCatalogue({
      folder, regions, routing: { build: routingBuild, valhalla: '3.9.2', data: date }, generated: `${date}T06:00:00Z`,
    })));
  };
  build('20260101', '', 'catalog.json');
  build('20260201', ' v2', 'catalog-next.json');
}

if (process.argv[1] === fileURLToPath(import.meta.url)) (process.argv[2] ? [process.argv[2]] : COPIES).forEach(writeFixture);
