'use strict';
// Reproducción por rangos: cabeceras, respuesta acotada, aborto al
// cerrar y lectura descifrada WDF2/WDF1/claro. Autor: Ángel
const test = require('node:test');
const assert = require('node:assert');
const http = require('http');
const C = require('../src/crypto');
const { serveRange, MAX_RESPONSE } = require('../src/stream-server');
const codec = require('../src/codec');

function serve(total, mime, read) {
  const server = http.createServer((req, res) => serveRange(req, res, total, mime, read));
  return new Promise(resolve => server.listen(0, '127.0.0.1', () =>
    resolve({ server, url: `http://127.0.0.1:${server.address().port}/stream/x` })));
}
async function get(url, headers = {}, method = 'GET') {
  const res = await fetch(url, { headers, method });
  return { res, body: Buffer.from(await res.arrayBuffer()) };
}
// Lector como el de service.js: partes cifradas WDF2 de 1 MiB.
function wdf2Reader(plain, password) {
  const parts = [];
  for (let i = 0; i < plain.length; i += 1048576) parts.push(C.encrypt2(plain.subarray(i, i + 1048576), password));
  return async (off, len) => {
    const out = []; let pos = off, left = len;
    while (left > 0) {
      const pi = Math.floor(pos / 1048576), within = pos - pi * 1048576;
      const dec = C.decrypt2(parts[pi], password);
      const take = Math.min(left, dec.length - within);
      out.push(dec.subarray(within, within + take)); pos += take; left -= take;
    }
    return Buffer.concat(out);
  };
}
test('rango abierto acotado, sufijo, HEAD y 416', async () => {
  const data = Buffer.alloc(MAX_RESPONSE + 500000, 3);
  const { server, url } = await serve(data.length, 'video/mp4', async (o, l) => data.subarray(o, o + l));
  try {
    const a = await get(url, { Range: 'bytes=0-' });
    assert.equal(a.res.status, 206);
    assert.equal(a.res.headers.get('content-range'), `bytes 0-${MAX_RESPONSE - 1}/${data.length}`);
    assert.equal(a.body.length, MAX_RESPONSE);
    const b = await get(url, { Range: 'bytes=-100' });
    assert.equal(b.res.headers.get('content-range'), `bytes ${data.length - 100}-${data.length - 1}/${data.length}`);
    const h = await get(url, { Range: 'bytes=10-19' }, 'HEAD');
    assert.equal(h.res.headers.get('content-length'), '10');
    assert.equal(h.body.length, 0);
    const bad = await get(url, { Range: `bytes=${data.length + 5}-` });
    assert.equal(bad.res.status, 416);
  } finally { server.close(); }
});
test('vídeo cifrado WDF2 por trozos y claro: bytes exactos por rangos', async () => {
  const plain = Buffer.alloc(2500000); for (let i = 0; i < plain.length; i++) plain[i] = i % 251;
  for (const read of [wdf2Reader(plain, 'clave'), async (o, l) => plain.subarray(o, o + l)]) {
    const { server, url } = await serve(plain.length, 'video/mp4', read);
    try {
      for (const [s, e] of [[0, 999], [1048500, 1048700], [plain.length - 500, plain.length - 1]]) {
        const r = await get(url, { Range: `bytes=${s}-${e}` });
        assert.equal(r.res.status, 206);
        assert.deepEqual(r.body, plain.subarray(s, e + 1));
      }
    } finally { server.close(); }
  }
  const enc1 = C.encrypt1(plain.subarray(0, 100000), 'clave');
  assert.deepEqual(C.decrypt1(enc1, 'clave'), plain.subarray(0, 100000));
});
test('error del primer trozo: 502 claro, no 206 truncado', async () => {
  const { server, url } = await serve(1000000, 'video/mp4', async () => { throw new Error('FLOOD_WAIT'); });
  try {
    const r = await get(url, { Range: 'bytes=0-' });
    assert.equal(r.res.status, 502);
    assert.match(r.body.toString(), /FLOOD_WAIT/);
  } finally { server.close(); }
});
test('al cerrar el cliente se aborta la lectura de Telegram', async () => {
  let reads = 0, aborted = false;
  const data = Buffer.alloc(20 * 1024 * 1024, 1);
  const { server, url } = await serve(data.length, 'video/mp4', async (o, l, signal) => {
    reads++;
    await new Promise((resolve, reject) => {
      const t = setTimeout(resolve, 50);
      signal.addEventListener('abort', () => { aborted = true; clearTimeout(t); reject(new Error('abort')); }, { once: true });
    });
    return data.subarray(o, o + l);
  });
  try {
    const ac = new AbortController();
    const res = await fetch(url, { headers: { Range: 'bytes=0-' }, signal: ac.signal });
    const reader = res.body.getReader();
    await reader.read();
    ac.abort();
    await new Promise(r => setTimeout(r, 300));
    assert.ok(aborted, 'la señal de aborto llegó al lector');
    assert.ok(reads <= 3, `lecturas acotadas: ${reads}`);
  } finally { server.close(); }
});
test('códecs: H.264 reproducible, HEVC no', () => {
  assert.deepEqual(codec.sniff(Buffer.from('....ftypisom....avc1....mp4a'), { type: 'video' }),
    { video: 'H.264', audio: 'AAC', playable: true });
  assert.equal(codec.sniff(Buffer.from('....ftyp....hvc1....mp4a'), { type: 'video' }).playable, false);
  assert.equal(codec.sniff(Buffer.from('V_MPEGH/ISO/HEVC A_AAC'), { type: 'video' }).video, 'HEVC');
  assert.equal(codec.sniff(Buffer.from('V_VP9 A_OPUS'), { type: 'video' }).playable, true);
});

test('códec en la cola (moov al final): HEVC detectado mirando cabeza+cola', async () => {
  const size = 3 * 1024 * 1024;
  const data = Buffer.alloc(size, 0);
  data.write('hvc1', size - 100); data.write('mp4a', size - 50);
  const read = async (off, len) => data.subarray(off, off + len);
  assert.equal(codec.sniff(data.subarray(0, 1024 * 1024), { type: 'video' }).playable, null);
  const info = await codec.sniffEntry(read, { type: 'video', size });
  assert.equal(info.video, 'HEVC'); assert.equal(info.playable, false);
  const h264 = Buffer.alloc(size, 0); h264.write('avc1', 100); h264.write('mp4a', 200);
  const info2 = await codec.sniffEntry(async (o, l) => h264.subarray(o, o + l), { type: 'video', size });
  assert.equal(info2.video, 'H.264'); assert.equal(info2.playable, true);
});
