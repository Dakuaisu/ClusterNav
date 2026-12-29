#!/usr/bin/env node
// Writes catalog.json for the pack files of one build.
//
//   node scripts/packs/make-catalogue.mjs <build.json> <folder> [--base https://…/] [--previous <catalog.json>]
//
// build.json comes from build.sh: { "routing": {…}, "regions": […] }, see lib/catalogue.mjs.
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { makeCatalogue, readPrevious, written } from './lib/catalogue.mjs';

const args = process.argv.slice(2), option = (name) => { const i = args.indexOf(name); return i < 0 ? undefined : args.splice(i, 2)[1]; };
const base = option('--base'), previous = option('--previous'), [build, folder] = args;
if (!folder || (base && !/^https:\/\/\S+\/$/.test(base))) {
  console.error('make-catalogue.mjs <build.json> <folder> [--base https://…/] [--previous <catalog.json>]');
  process.exit(2);
}
const { routing, regions } = JSON.parse(readFileSync(build, 'utf8'));
const generated = `${new Date().toISOString().slice(0, 19)}Z`;
const catalogue = makeCatalogue({ folder, regions, routing, base, generated, previous: readPrevious(previous) });
writeFileSync(join(folder, 'catalog.json'), written(catalogue));
const bytes = catalogue.regions.flatMap((r) => [r.map, r.routing]).filter(Boolean).reduce((sum, part) => sum + part.bytes, 0);
console.log(`regions: ${catalogue.regions.length}, ${(bytes / 1e6).toFixed(1)} MB in all`);
