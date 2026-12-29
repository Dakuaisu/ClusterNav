#!/usr/bin/env node
// Serves a folder of packs to this Mac alone, the way a real host does: with ranges, so that a download can go on.
//
//   node scripts/packs/serve.mjs <folder> [port=8788] [--kbps N]
//
// --kbps slows it down, to watch a download and stop it half way.
import { createReadStream, statSync } from 'node:fs';
import { createServer } from 'node:http';
import { join, resolve, sep } from 'node:path';
import { Transform } from 'node:stream';

const args = process.argv.slice(2), at = args.indexOf('--kbps'), kbps = at < 0 ? 0 : Number(args.splice(at, 2)[1]);
const [folder, port = '8788'] = args;
if (!folder || !(Number(port) > 0) || Number.isNaN(kbps)) {
  console.error('serve.mjs <folder> [port=8788] [--kbps N]');
  process.exit(2);
}
const root = resolve(folder), types = { json: 'application/json', pmtiles: 'application/octet-stream', tar: 'application/x-tar' };

function slowly() {
  return new Transform({ transform(piece, _, done) { setTimeout(() => done(null, piece), (piece.length / 1024 / kbps) * 1000); } });
}

const server = createServer((request, response) => {
  const end = (status, headers = {}) => { response.writeHead(status, headers); response.end(); };
  if (!['GET', 'HEAD'].includes(request.method)) return end(405, { Allow: 'GET, HEAD' });
  let path;
  try { path = decodeURIComponent(request.url.split('?')[0]); } catch { return end(400); }
  const file = join(root, path);
  if (path.includes('..') || !file.startsWith(root + sep)) return end(400);
  let info;
  try { info = statSync(file); } catch { return end(404); }
  if (!info.isFile()) return end(404);
  const headers = {
    'Accept-Ranges': 'bytes', ETag: `"${info.size.toString(16)}-${Math.round(info.mtimeMs).toString(16)}"`,
    'Last-Modified': info.mtime.toUTCString(), 'Content-Type': types[file.split('.').pop()] ?? 'application/octet-stream',
  };
  let first = 0, last = info.size - 1, status = 200;
  const range = /^bytes=(\d*)-(\d*)$/.exec(request.headers.range ?? '');
  // A file that changed since the first part is sent whole.
  if (range && (range[1] || range[2]) && [undefined, headers.ETag, headers['Last-Modified']].includes(request.headers['if-range'])) {
    [first, last] = range[1] ? [Number(range[1]), range[2] ? Math.min(Number(range[2]), last) : last] : [Math.max(info.size - Number(range[2]), 0), last];
    if (first > last) return end(416, { 'Content-Range': `bytes */${info.size}` });
    status = 206;
    headers['Content-Range'] = `bytes ${first}-${last}/${info.size}`;
  }
  headers['Content-Length'] = last - first + 1;
  response.writeHead(status, headers);
  if (request.method === 'HEAD' || info.size === 0) return response.end();
  const stream = createReadStream(file, { start: first, end: last, highWaterMark: 16 * 1024 });
  response.on('close', () => stream.destroy());
  return kbps > 0 ? stream.pipe(slowly()).pipe(response) : stream.pipe(response);
});
server.listen(Number(port), '127.0.0.1', () => console.log(`http://127.0.0.1:${server.address().port}/v1/catalog.json`));
