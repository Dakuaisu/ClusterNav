import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { test } from 'node:test';
import { archive } from '../lib/tar.mjs';

const file = (name, data) => ({ name, size: data.length, read: () => data });
const tiles = [file('2/000/763/926.gph', Buffer.from('tile-two')), file('0/003/015.gph', Buffer.alloc(1024, 7)), file('1/047/701.gph', Buffer.alloc(0))];

test('the archive is the same bytes every time', () => {
  const made = Buffer.concat([...archive(tiles)]);
  assert.equal(made.length, 4096);
  assert.equal(createHash('sha256').update(made).digest('hex'), '7d7819072fbcf76d3053985589eca9087e70fe87007102509fa288901034941b');
});

test('tiles are sorted by name', () => {
  const made = Buffer.concat([...archive(tiles)]);
  assert.deepEqual([0, 1536, 2048].map((at) => made.toString('latin1', at, at + 17).replace(/\0.*$/s, '')), ['0/003/015.gph', '1/047/701.gph', '2/000/763/926.gph']);
  assert.throws(() => [...archive([file('a name', Buffer.alloc(1))])], /not a name/);
  assert.throws(() => [...archive([{ name: 'x', size: 2, read: () => Buffer.alloc(1) }])], /changed its size/);
});
