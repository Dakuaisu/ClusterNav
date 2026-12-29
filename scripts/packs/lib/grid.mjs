// The grid of Valhalla's tiles. A region is a set of cells of its finest level, a quarter of a degree each.

const SIZES = [4, 1, 0.25];
export const CELL = SIZES[2];
const COLUMNS = 360 / CELL;

export const cell = (latitude, longitude) => [Math.floor((latitude + 90) / CELL), Math.floor((longitude + 180) / CELL)];
export const cellBox = ([row, column]) => ({
  south: row * CELL - 90, north: (row + 1) * CELL - 90, west: column * CELL - 180, east: (column + 1) * CELL - 180,
});

export function tileID(level, latitude, longitude) {
  const size = SIZES[level];
  return Math.floor((latitude + 90) / size) * (360 / size) + Math.floor((longitude + 180) / size);
}

/** Where Valhalla keeps a tile: the number in groups of three digits. */
export function tileName(level, id) {
  const digits = String(id).padStart(level === 2 ? 9 : 6, '0');
  return `${level}/${digits.match(/.{3}/g).join('/')}.gph`;
}

export const tileFile = (level, latitude, longitude) => tileName(level, tileID(level, latitude, longitude));

/** [[row, firstColumn, lastColumn], …], sorted. */
export function runs(cells) {
  const sorted = [...new Set(cells.map(([r, c]) => r * COLUMNS + c))].sort((a, b) => a - b);
  const found = [];
  for (const key of sorted) {
    const row = Math.floor(key / COLUMNS), column = key % COLUMNS, last = found.at(-1);
    if (last && last[0] === row && last[2] === column - 1) last[2] = column;
    else found.push([row, column, column]);
  }
  return found;
}

export function cellsOf(runs) {
  return runs.flatMap(([row, first, last]) => Array.from({ length: last - first + 1 }, (_, i) => [row, first + i]));
}

/** The cells and everything within `rings` cells of them. */
export function grown(cells, rings) {
  const all = new Map();
  for (const [row, column] of cells) {
    for (let r = row - rings; r <= row + rings; r++) {
      if (r < 0 || r >= 180 / CELL) continue;
      for (let c = column - rings; c <= column + rings; c++) {
        const wrapped = (c + COLUMNS) % COLUMNS;
        all.set(r * COLUMNS + wrapped, [r, wrapped]);
      }
    }
  }
  return [...all.values()];
}

/** The tiles of these cells at the finest level, and the coarser ones above them, by level. */
export function tilesFor(cells) {
  const names = [new Set(), new Set(), new Set()];
  for (const one of cells) {
    const { south, west } = cellBox(one);
    // From the middle, where no rounding can move it to a neighbour.
    for (const level of [0, 1, 2]) names[level].add(tileFile(level, south + CELL / 2, west + CELL / 2));
  }
  return names.map((level) => [...level].sort());
}

const crosses = (a, b, c, d) => {
  const side = (p, q, r) => Math.sign((q[0] - p[0]) * (r[1] - p[1]) - (q[1] - p[1]) * (r[0] - p[0]));
  return side(a, b, c) * side(a, b, d) <= 0 && side(c, d, a) * side(c, d, b) <= 0;
};

function inside([x, y], ring) {
  let is = false;
  for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
    const [xi, yi] = ring[i], [xj, yj] = ring[j];
    if (yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) is = !is;
  }
  return is;
}

/** Every cell whose box touches one of the outlines (GeoJSON rings of [longitude, latitude]). */
export function cellsTouching(outlines) {
  const found = [];
  for (const ring of outlines) {
    const [first, last] = [cell(Math.min(...ring.map((p) => p[1])), Math.min(...ring.map((p) => p[0]))),
      cell(Math.max(...ring.map((p) => p[1])), Math.max(...ring.map((p) => p[0])))];
    for (let row = first[0]; row <= last[0]; row++) {
      for (let column = first[1]; column <= last[1]; column++) {
        const { south, north, west, east } = cellBox([row, column]);
        const corners = [[west, south], [east, south], [east, north], [west, north]];
        const touches = ring.some(([x, y]) => x >= west && x <= east && y >= south && y <= north)
          || inside(corners[0], ring)
          || ring.some((p, i) => i > 0 && corners.some((corner, k) => crosses(ring[i - 1], p, corner, corners[(k + 1) % 4])));
        if (touches) found.push([row, column]);
      }
    }
  }
  return cellsOf(runs(found));
}
