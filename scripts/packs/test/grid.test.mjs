import assert from 'node:assert/strict';
import { test } from 'node:test';
import { cell, cellBox, cellsOf, cellsTouching, grown, runs, tileFile, tilesFor } from '../lib/grid.mjs';

test("tile paths follow Valhalla's grid", () => {
  assert.deepEqual([0, 1, 2].map((level) => tileFile(level, 12.97, 77.59)), ['0/002/314.gph', '1/036/977.gph', '2/000/592/870.gph']);
  assert.deepEqual([0, 1, 2].map((level) => tileFile(level, 42.5063, 1.5218)), ['0/003/015.gph', '1/047/701.gph', '2/000/763/926.gph']);
  assert.deepEqual(cell(12.97, 77.59), [411, 1030]);
  assert.deepEqual(cellBox([411, 1030]), { south: 12.75, north: 13, west: 77.5, east: 77.75 });
  assert.deepEqual(tilesFor([[411, 1030]]), [['0/002/314.gph'], ['1/036/977.gph'], ['2/000/592/870.gph']]);
});

test('a region is the cells its outline touches', () => {
  const malta = [[14.566211, 35.852734], [14.532715, 35.820215], [14.436426, 35.82168], [14.352344, 35.872266], [14.35127, 35.978418],
    [14.44834, 35.957422], [14.537012, 35.886279], [14.566211, 35.852734]];
  const gozo = [[14.313477, 36.027588], [14.253613, 36.012158], [14.194238, 36.042236], [14.180371, 36.0604], [14.263281, 36.075781],
    [14.303711, 36.062305], [14.320898, 36.03623], [14.313477, 36.027588]];
  assert.deepEqual(runs(cellsTouching([malta, gozo])), [[503, 777, 778], [504, 776, 777]]);
  // An outline round a whole cell touches it without a point inside it.
  const wide = [[10.1, 10.1], [11.1, 10.1], [11.1, 11.1], [10.1, 11.1], [10.1, 10.1]];
  assert.equal(cellsTouching([wide]).length, 25);
});

test('a ring adds the eight neighbours', () => {
  assert.deepEqual(runs(grown([[411, 1030]], 1)), [[410, 1029, 1031], [411, 1029, 1031], [412, 1029, 1031]]);
  assert.deepEqual(runs(grown([[411, 1030]], 0)), [[411, 1030, 1030]]);
  assert.deepEqual(runs(grown([[0, 0]], 1)), [[0, 0, 1], [0, 1439, 1439], [1, 0, 1], [1, 1439, 1439]], 'round the back of the world, and not past the pole');
  assert.deepEqual(cellsOf([[1, 2, 4]]), [[1, 2], [1, 3], [1, 4]]);
});
