'use strict';
// Compatibilidad de formatos con ytdltel/wdFotos/mediatel Android.
// Autor: Ángel
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const C = require('../src/crypto');

test('WDF1 ida y vuelta y contraseña incorrecta', () => {
  const data = Buffer.from('hola mediatel '.repeat(500));
  const enc = C.encrypt1(data, 'clave');
  assert.equal(enc.toString('ascii', 0, 4), 'WDF1');
  assert.deepEqual(C.decrypt1(enc, 'clave'), data);
  assert.throws(() => C.decrypt1(enc, 'otra'));
});
test('WDF2 por bloques de 1 MiB, lectura de un bloque suelto', () => {
  const data = Buffer.alloc(2500000, 7);
  const enc = C.encrypt2(data, 'clave');
  const h = C.parse2(enc, enc.length);
  assert.equal(h.chunk, 1048576);
  assert.equal(h.plainSize, data.length);
  const d = new C.Dec2(h, 'clave');
  const block1 = d.chunk(1, enc.subarray(h.cipherOff(1), h.cipherOff(1) + h.plainLen(1) + 16));
  assert.deepEqual(block1, data.subarray(1048576, 2097152));
  assert.deepEqual(C.decrypt2(enc, 'clave'), data);
  assert.throws(() => C.decrypt2(enc, 'otra'));
});
test('wdcat.bin ida y vuelta', () => {
  const json = JSON.stringify({ format: 'wdcat', version: 1, revision: 3, entries: [] });
  const enc = C.wdcatEncode(json, 'clave');
  assert.equal(enc.toString('ascii', 0, 5), 'WDCAT');
  assert.equal(C.wdcatDecode(enc, 'clave'), json);
  assert.throws(() => C.wdcatDecode(enc, 'otra'));
});
test('copia .wdfotos: exportar e importar con las reglas de Android', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mediatel-test-'));
  const store = require('../src/store');
  store.init(dir, null);
  store.update({
    apiId: '12345', apiHash: 'hash-de-prueba', phone: '+34000000000',
    generalPassword: 'general', chunkMb: 5, captureSec: 30,
    channels: [{ chatId: '-100123', title: 'Canal', customName: 'Mi canal', typeFilter: 'audio', password: 'propia' }],
  });
  store.saveCatalog('-100123', { format: 'wdcat', version: 1, revision: 1, entries: [{
    id: 'e1', title: 'tema.mp3', type: 'audio', size: 10, uploadedAt: '2026-12-27T00:00:00Z',
    encrypted: true, chunkMb: 5, chatId: -100123, format: 'WDF2', streaming: true,
    originalMessageId: 42, previewMessageId: 41, tags: [], parts: [{ messageId: 42, size: 10, remoteSize: 100, format: 'WDF2' }],
  }], playlists: [] });
  // Sesión tdlib preservada de una importación Android anterior.
  fs.mkdirSync(path.join(dir, 'tdlib-preserved'), { recursive: true });
  fs.writeFileSync(path.join(dir, 'tdlib-preserved', 'td.bin'), 'sesion');
  const backup = require('../src/backup');
  const bytes = backup.exportBytes('copia');
  assert.equal(bytes.toString('ascii', 0, 4), 'WDF1');
  // Lo que valida Android al importar: meta app wdFotos + histórico.
  const AdmZip = require('adm-zip');
  const zip = new AdmZip(C.decrypt1(bytes, 'copia'));
  const meta = JSON.parse(zip.getEntry('meta.json').getData().toString());
  assert.equal(meta.app, 'wdFotos');
  assert.equal(meta.kind, 'full-backup');
  assert.equal(meta.secure.telegram_api_id, '12345');
  assert.equal(meta.secure.encryption_password_secure, 'general');
  assert.equal(meta.secure['mediatel_channel_password_-100123'], 'propia');
  assert.ok(zip.getEntry('wdfotos_telegram.json'));
  assert.equal(zip.getEntry('tdlib/td.bin').getData().toString(), 'sesion');
  // Reimportar en Linux y contraseña incorrecta.
  const r = backup.importBytes(bytes, 'copia');
  assert.equal(r.channels, 1);
  assert.equal(r.entries, 1);
  assert.equal(store.get().channels[0].customName, 'Mi canal');
  assert.equal(store.get().channels[0].password, 'propia');
  assert.equal(store.effectivePassword('-100123'), 'propia');
  assert.throws(() => backup.importBytes(bytes, 'mala'), /Contraseña de la copia incorrecta/);
});
test('exportar .mediatel solo con los canales marcados', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mediatel-test-sel-'));
  const store = require('../src/store');
  store.init(dir, null);
  store.update({
    apiId: '999', apiHash: 'hash', phone: '+34000000001', generalPassword: 'general',
    channels: [
      { chatId: '-1001', title: 'Uno', customName: '', typeFilter: 'video', password: 'clave-uno' },
      { chatId: '-1002', title: 'Dos', customName: 'Mi dos', typeFilter: 'audio', password: 'clave-dos' },
    ],
  });
  // Verificador de acceso del canal dos, como lo guarda la app.
  store.get().channels[1].accessHash = 'v1:c2Fs:cGFzcw==';
  for (const id of ['-1001', '-1002']) store.saveCatalog(id, {
    format: 'wdcat', version: 1, revision: 1, playlists: [],
    entries: [{ id: 'e' + id, title: 'f' + id + '.mp4', type: 'video', size: 1,
      uploadedAt: '', encrypted: true, chunkMb: 1, chatId: Number(id), tags: [], parts: [] }],
  });
  const backup = require('../src/backup');
  const AdmZip = require('adm-zip');
  const metaOf = bytes => JSON.parse(
    new AdmZip(C.decrypt1(bytes, 'copia')).getEntry('meta.json').getData().toString());
  // Solo el canal dos marcado: ni el uno ni sus secretos/histórico.
  const bytes = backup.exportBytes('copia', ['-1002']);
  assert.deepEqual(backup.verifyBytes(bytes, 'copia', ['-1002']), { channels: 1, entries: 1 });
  const meta = metaOf(bytes);
  assert.deepEqual(JSON.parse(meta.prefs.mediatel_channels.v).map(c => c.chatId), [-1002]);
  assert.equal(meta.prefs.wd_telegram_target_chat_id.v, '-1002');
  assert.equal(meta.secure['mediatel_channel_password_-1002'], 'clave-dos');
  assert.equal(meta.secure['mediatel_channel_access_-1002'], 'v1:c2Fs:cGFzcw==');
  assert.equal(meta.secure['mediatel_channel_password_-1001'], undefined);
  assert.equal(meta.secure.encryption_password_secure, 'general');
  const r = backup.importBytes(bytes, 'copia');
  assert.equal(r.channels, 1);
  assert.equal(store.get().channels[0].title, 'Dos');
  assert.equal(store.get().channels[0].password, 'clave-dos');
  // Sin selección (compatibilidad): todos los canales.
  const all = backup.exportBytes('copia');
  assert.equal(backup.verifyBytes(all, 'copia').channels, 1); // tras importar solo queda Dos
  assert.throws(() => backup.exportBytes('', ['-1002']), /Falta la contraseña/);
});
