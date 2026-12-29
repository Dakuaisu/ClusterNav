#!/usr/bin/env node
// Writes the cells of one region from an outline of Natural Earth (public domain), which nobody ever sees: a region is
// the quarter-degree cells that its outline touches.
//
//   node scripts/packs/make-cells.mjs <geojson> <property>=<value> <id> <name> <group>
//
// Files: https://github.com/nvkelso/natural-earth-vector, geojson/ne_50m_admin_1_states_provinces.geojson (iso_3166_2)
// and geojson/ne_50m_admin_0_countries.geojson (ISO_A2). They stay outside the repository.
import { readFileSync, writeFileSync } from 'node:fs';
import { basename } from 'node:path';
import { cellsTouching, runs } from './lib/grid.mjs';

const [file, match, id, name, group] = process.argv.slice(2);
if (!group || !/^[a-z0-9-]+$/.test(id) || !match.includes('=')) {
  console.error('make-cells.mjs <geojson> <property>=<value> <id> <name> <group>');
  process.exit(2);
}
const [property, value] = match.split('=');
const features = JSON.parse(readFileSync(file, 'utf8')).features.filter((f) => f.properties[property] === value);
if (features.length !== 1) {
  console.error(`${features.length} features have ${match}`);
  process.exit(1);
}
const { type, coordinates } = features[0].geometry;
const outlines = (type === 'Polygon' ? [coordinates] : coordinates).map((polygon) => polygon[0]);
const cells = runs(cellsTouching(outlines));
const out = new URL(`regions/${id}.json`, import.meta.url);
const region = { id, name, group, source: `Natural Earth ${basename(file, '.geojson')}, ${match}` };
writeFileSync(out, `${JSON.stringify(region, null, 2).slice(0, -2)},\n  "cells": [\n${cells.map((run) => `    ${JSON.stringify(run)}`).join(',\n')}\n  ]\n}\n`);
console.log(`${id}: ${cells.reduce((sum, [, first, last]) => sum + last - first + 1, 0)} cells in ${cells.length} runs`);
