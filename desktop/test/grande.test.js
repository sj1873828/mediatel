'use strict';
// Subida >2 GiB troceada: el límite es por mensaje, no del original.
// Prueba pesada, solo con MEDIATEL_TEST_BIG=1 (archivo disperso local).
// Autor: Ángel
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const C = require('../src/crypto');

const SIZE = 2218200776; // el tamaño que falló a Ángel
test('archivo >2 GiB: subida troceada cifrada y clara, wdcat y lectura multipart',
  { skip: process.env.MEDIATEL_TEST_BIG !== '1' }, async () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mediatel-big-'));
    const file = path.join(dir, 'archivo.mp4');
    const fd = fs.openSync(file, 'w');
    fs.ftruncateSync(fd, SIZE);
    fs.writeSync(fd, Buffer.from('INICIO'), 0, 6, 0);
    fs.writeSync(fd, Buffer.from('MEDIO!'), 0, 6, 2147483648); // justo tras 2 GiB
    fs.writeSync(fd, Buffer.from('FINAL!'), 0, 6, SIZE - 6);
    fs.closeSync(fd);

    const store = require('../src/store');
    store.init(dir, null);
    store.update({ generalPassword: 'clave', encrypt: true, chunkMb: 128,
      channels: [{ chatId: '-1001', title: 'Canal' }] });
    const tg = require('../src/telegram');
    const service = require('../src/service');

    for (const encrypt of [true, false]) {
      const sent = []; let nextId = 1000; const keep = new Map();
      tg.history = async () => [];
      tg.deleteMessages = async () => {};
      tg.sendDocument = async (chatId, buffer, name, onProgress) => {
        if (onProgress) onProgress(0.5);
        const id = nextId++;
        sent.push({ id, name, size: buffer.length });
        if (name !== 'wdcat.bin' && (sent.length <= 2 || buffer.length < 128 * 1024 * 1024))
          keep.set(id, Buffer.from(buffer));
        if (name === 'wdcat.bin') keep.set('wdcat', Buffer.from(buffer));
        return { messageId: id * 1048576, fileId: 'f' + id, uniqueId: null };
      };
      const cat = { format: 'wdcat', version: 1, revision: 0, entries: [], playlists: [] };
      const percents = [];
      const entry = await service.upload('-1001', cat, file, null, 0,
        t => { if (t && t.kind === 'upload') percents.push(t); },
        { encrypt, chunkMb: 128 });
      const parts = sent.filter(x => x.name !== 'wdcat.bin');
      assert.equal(entry.size, SIZE);
      assert.equal(entry.parts.length, Math.ceil(SIZE / (128 * 1024 * 1024)));
      assert.equal(entry.parts.reduce((a, p) => a + p.size, 0), SIZE);
      assert.ok(parts.every(p => p.size < 2 * 1024 * 1024 * 1024), 'ningún trozo supera 2 GiB');
      assert.equal(percents[percents.length - 1].percent, 100);
      assert.equal(percents[percents.length - 1].bytesTotal, SIZE);
      // wdcat publicado lleva tamaño total y partes ordenadas.
      const published = JSON.parse(C.wdcatDecode(keep.get('wdcat'), 'clave'));
      assert.equal(published.entries[0].size, SIZE);
      assert.deepEqual(published.entries[0].parts.map(p => p.size),
        entry.parts.map(p => p.size));
      // Lectura multipart en los extremos y tras la frontera de 2 GiB:
      // se sirven los trozos guardados (primero y último) por rango.
      const lastPart = entry.parts[entry.parts.length - 1];
      const lastBuf = keep.get(lastPart.messageId / 1048576);
      const firstBuf = keep.get(entry.parts[0].messageId / 1048576);
      tg.downloadRange = async (chatId, messageId, offset, length) => {
        const buf = messageId === lastPart.messageId ? lastBuf : firstBuf;
        return buf.subarray(offset, offset + length);
      };
      const head = await service.readEntryRange('-1001', entry, 0, 6);
      assert.equal(head.toString(), 'INICIO');
      const tail = await service.readEntryRange('-1001', entry, SIZE - 6, 6);
      assert.equal(tail.toString(), 'FINAL!');
      if (!encrypt) {
        // El marcador tras 2 GiB está en el último trozo claro.
        const within = 2147483648 - (entry.parts.length - 1) * 128 * 1024 * 1024;
        assert.equal(lastBuf.subarray(within, within + 6).toString(), 'MEDIO!');
      } else {
        assert.equal(C.decrypt2(lastBuf, 'clave').subarray(-6).toString(), 'FINAL!');
      }
    }
    fs.rmSync(dir, { recursive: true, force: true });
  });
