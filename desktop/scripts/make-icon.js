'use strict';
// Genera build/icon.png (círculo azul con play blanco) sin
// dependencias. Autor: Ángel
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const S = 512;
const raw = Buffer.alloc(S * (S * 4 + 1));
function insideTriangle(x, y) {
  const ax = 52 / 128 * S, ay = 40 / 128 * S, bx = 92 / 128 * S, by = 64 / 128 * S, cx = 52 / 128 * S, cy = 88 / 128 * S;
  const d = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy);
  const a = ((by - cy) * (x - cx) + (cx - bx) * (y - cy)) / d;
  const b = ((cy - ay) * (x - cx) + (ax - cx) * (y - cy)) / d;
  return a >= 0 && b >= 0 && a + b <= 1;
}
for (let y = 0; y < S; y++) {
  let o = y * (S * 4 + 1) + 1;
  for (let x = 0; x < S; x++) {
    let r = 0, g = 0, b = 0, a = 0;
    const dShadow = Math.hypot(x - 67 / 128 * S, y - 67 / 128 * S);
    const dMain = Math.hypot(x - 64 / 128 * S, y - 64 / 128 * S);
    if (dShadow <= 56 / 128 * S) { r = 0x56; g = 0x8c; b = 0xd2; a = 255; }
    if (dMain <= 56 / 128 * S) { r = 0x5b; g = 0xa0; b = 0xe1; a = 255; }
    if (insideTriangle(x, y)) { r = 0xf5; g = 0xf5; b = 0xf5; a = 255; }
    raw[o++] = r; raw[o++] = g; raw[o++] = b; raw[o++] = a;
  }
}
function chunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
  const body = Buffer.concat([Buffer.from(type), data]);
  const crcTable = chunk.table || (chunk.table = Array.from({ length: 256 }, (_, n) => {
    let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; return c >>> 0;
  }));
  let crc = 0xffffffff;
  for (const byte of body) crc = crcTable[(crc ^ byte) & 0xff] ^ (crc >>> 8);
  const crcBuf = Buffer.alloc(4); crcBuf.writeUInt32BE((crc ^ 0xffffffff) >>> 0);
  return Buffer.concat([len, body, crcBuf]);
}
const ihdr = Buffer.alloc(13);
ihdr.writeUInt32BE(S, 0); ihdr.writeUInt32BE(S, 4);
ihdr[8] = 8; ihdr[9] = 6;
const png = Buffer.concat([
  Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
  chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0)),
]);
fs.mkdirSync(path.join(__dirname, '..', 'build'), { recursive: true });
fs.writeFileSync(path.join(__dirname, '..', 'build', 'icon.png'), png);
console.log('build/icon.png generado');
