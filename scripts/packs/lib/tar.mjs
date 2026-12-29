// The archive of a region's routing tiles: plain ustar, so that anybody can open it, and written here so that the same
// tiles always give the same bytes.

const BLOCK = 512;

function header(name, size) {
  const head = Buffer.alloc(BLOCK);
  if (!/^[\x21-\x7e]{1,100}$/.test(name)) throw new Error(`not a name for the archive: ${name}`);
  head.write(name, 0, 'latin1');
  head.write('0000644\0', 100, 'latin1');
  head.write('0000000\0', 108, 'latin1');
  head.write('0000000\0', 116, 'latin1');
  head.write(`${size.toString(8).padStart(11, '0')}\0`, 124, 'latin1');
  head.write('00000000000\0', 136, 'latin1');
  head.write('        ', 148, 'latin1');
  head.write('0', 156, 'latin1');
  head.write('ustar\x0000', 257, 'latin1');
  const sum = head.reduce((total, byte) => total + byte, 0);
  head.write(`${sum.toString(8).padStart(6, '0')}\0 `, 148, 'latin1');
  return head;
}

/** `files` is [{ name, size, read() }]; the pieces come in the order of the names. */
export function* archive(files) {
  for (const { name, size, read } of [...files].sort((a, b) => (a.name < b.name ? -1 : 1))) {
    const data = read();
    if (data.length !== size) throw new Error(`${name} changed its size`);
    yield header(name, size);
    yield data;
    if (size % BLOCK) yield Buffer.alloc(BLOCK - (size % BLOCK));
  }
  yield Buffer.alloc(2 * BLOCK);
}
