// The first 127 bytes of a PMTiles file, version 3: https://github.com/protomaps/PMTiles/blob/main/spec/v3/spec.md

export const HEADER = 127;

export function readHeader(bytes) {
  if (bytes.length < HEADER || bytes.toString('latin1', 0, 7) !== 'PMTiles' || bytes[7] !== 3) throw new Error('not a PMTiles file, version 3');
  const header = {
    end: Number(bytes.readBigUInt64LE(56) + bytes.readBigUInt64LE(64)),
    internal: bytes[97], tile: bytes[98], type: bytes[99], minZoom: bytes[100], maxZoom: bytes[101],
  };
  // What the map library in the app reads: vector tiles, plain or packed with gzip.
  if (![1, 2].includes(header.internal) || ![1, 2].includes(header.tile) || header.type !== 1) throw new Error('a kind of map the app cannot read');
  if (header.minZoom > header.maxZoom || header.maxZoom > 15) throw new Error('strange zoom levels');
  return header;
}

/** A map of nothing, for tests: only the header, with room for no tile. `box` is west, south, east, north in degrees. */
export function emptyMap({ minZoom, maxZoom, box }) {
  const bytes = Buffer.alloc(HEADER);
  bytes.write('PMTiles', 0, 'latin1');
  bytes[7] = 3;
  for (const offset of [8, 24, 40, 56]) bytes.writeBigUInt64LE(BigInt(HEADER), offset);
  bytes[96] = 1;
  bytes[97] = 1;
  bytes[98] = 2;
  bytes[99] = 1;
  bytes[100] = minZoom;
  bytes[101] = maxZoom;
  box.forEach((degrees, i) => bytes.writeInt32LE(Math.round(degrees * 1e7), 102 + 4 * i));
  bytes[118] = minZoom;
  bytes.writeInt32LE(Math.round(((box[0] + box[2]) / 2) * 1e7), 119);
  bytes.writeInt32LE(Math.round(((box[1] + box[3]) / 2) * 1e7), 123);
  return bytes;
}
