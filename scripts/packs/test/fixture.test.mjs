import assert from 'node:assert/strict';
import { mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { COPIES, writeFixture } from '../make-fixture.mjs';

test('the checked-in fixture is what the generator writes', (t) => {
  const path = mkdtempSync(join(tmpdir(), 'packs-'));
  t.after(() => rmSync(path, { recursive: true, force: true }));
  writeFixture(path);
  const names = readdirSync(path).sort();
  for (const copy of COPIES) {
    const message = 'Pack fixture differs: run node scripts/packs/make-fixture.mjs';
    assert.deepEqual(readdirSync(copy).sort(), names, message);
    for (const name of names) assert.ok(readFileSync(join(copy, name)).equals(readFileSync(join(path, name))), message);
  }
});
