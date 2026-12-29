#!/usr/bin/env node
// Writes the two styles of the offline map, ride-light.json and ride-dark.json, from the Protomaps basemap design.
// Everything on a handlebar has to be read at arm's length, so names and roads are larger, and what a rider doesn't need
// is left out.
//
//   npm --prefix scripts/map-style ci
//   node scripts/map-style/make-style.mjs            # write them
//   node scripts/map-style/make-style.mjs --check    # exit 1 if they differ from what it would write
import { readFileSync, writeFileSync } from 'node:fs';
import { layers, namedFlavor } from '@protomaps/basemaps';

const OUT = process.env.STYLE_OUT ? new URL(`file://${process.env.STYLE_OUT}/`) : new URL('../../MapAssets/styles/', import.meta.url);
const TEXT = 1.4, HALO = 2, ROAD = 1.5;
// Country borders: OpenStreetMap draws lines of control, and the rules on borders in India were not looked into.
// Land cover would need a credit of its own.
const DROPPED = new Set(['address_label', 'pois', 'buildings', 'boundaries_country', 'landcover', 'landuse_hospital', 'landuse_industrial',
  'landuse_school', 'landuse_zoo', 'landuse_pedestrian']);
const THIN = new Set(['roads_runway', 'roads_taxiway', 'roads_pier', 'roads_rail']);
// A name in another script is shown in English or not at all: no font for it is in the app.
const NAME = ['coalesce', ['get', 'name:en'], ['case', ['has', 'script'], '', ['get', 'name']]];

const round = (value) => Math.round(value * 100) / 100;

function scaled(value, k) {
  if (typeof value === 'number') return round(value * k);
  if (!Array.isArray(value)) return value;
  if (value[0] === 'interpolate' && value[2]?.[0] === 'zoom') return value.map((part, i) => (i >= 4 && i % 2 === 0 ? scaled(part, k) : part));
  if (value[0] === 'step' && value[1]?.[0] === 'zoom') return value.map((part, i) => (i >= 2 && i % 2 === 0 ? scaled(part, k) : part));
  return ['*', k, value];
}

function named(value) {
  if (!Array.isArray(value)) return value;
  return value[0] === 'case' && JSON.stringify(value).includes('pgf:name') ? NAME : value.map(named);
}

function change(group, key, by) {
  if (group && group[key] !== undefined) group[key] = by(group[key]);
}

function style(flavor) {
  const kept = structuredClone(layers('protomaps', namedFlavor(flavor), { lang: 'en' })).filter(({ id }) => !DROPPED.has(id));
  for (const { id, layout, paint } of kept) {
    change(layout, 'text-field', named);
    change(layout, 'text-size', (v) => scaled(v, TEXT));
    change(layout, 'icon-size', (v) => scaled(v, TEXT));
    change(paint, 'text-halo-width', (v) => scaled(v, HALO));
    if (id.startsWith('roads_') && !THIN.has(id)) change(paint, id.includes('_casing') ? 'line-gap-width' : 'line-width', (v) => scaled(v, ROAD));
  }
  const minor = kept.find(({ id }) => id === 'roads_labels_minor');
  minor.minzoom = 14;
  return {
    version: 8, name: `ride-${flavor}`,
    glyphs: 'asset://MapAssets/fonts/{fontstack}/{range}.pbf', sprite: `asset://MapAssets/sprites/v4/${flavor}`,
    sources: { protomaps: { type: 'vector', url: 'pmtiles://{{PACK}}', attribution: '© OpenStreetMap' } },
    layers: kept,
  };
}

let differs = false;
for (const flavor of ['light', 'dark']) {
  const text = `${JSON.stringify(style(flavor), null, 1)}\n`, file = new URL(`ride-${flavor}.json`, OUT);
  if (process.argv.includes('--check')) {
    let there = '';
    try { there = readFileSync(file, 'utf8'); } catch { /* missing counts as different */ }
    if (there !== text) { differs = true; console.error(`${file.pathname} is not what make-style.mjs writes`); }
  } else {
    writeFileSync(file, text);
  }
}
process.exit(differs ? 1 : 0);
