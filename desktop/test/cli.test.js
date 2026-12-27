'use strict';
// Pruebas de la CLI de mediatel Linux. Autor: Ángel
const { test } = require('node:test');
const assert = require('node:assert');
const cli = require('../src/cli');

const channels = [
  { chatId: '-100111', title: 'Videoclips', customName: 'Música' },
  { chatId: '-100222', title: 'Películas', customName: '' },
  { chatId: '-100333', title: 'Películas', customName: 'Cine' },
];

test('canal por número, id, nombre visible y original', () => {
  assert.equal(cli.resolveChannel(channels, '2').channel.chatId, '-100222');
  assert.equal(cli.resolveChannel(channels, '-100333').channel.customName, 'Cine');
  assert.equal(cli.resolveChannel(channels, 'música').channel.chatId, '-100111');
  assert.equal(cli.resolveChannel(channels, 'Videoclips').channel.chatId, '-100111');
});

test('varios canales sin --canal: error; uno solo: puede omitirse', () => {
  assert.match(cli.resolveChannel(channels, '').error, /--canal/);
  assert.equal(cli.resolveChannel([channels[0]], '').channel.chatId, '-100111');
});

test('nombre repetido: error con candidatos e id', () => {
  const r = cli.resolveChannel(channels, 'Películas');
  assert.match(r.error, /-100222/);
  assert.match(r.error, /-100333/);
});

test('parseo de subir con variables de entorno', () => {
  const o = cli.parseArgs(['subir', 'a.mp4', 'b.mp4', '--troceo-mb=10'],
    { MEDIATEL_CANAL: '2', MEDIATEL_SIN_CIFRAR: '1' });
  assert.deepEqual(o.files, ['a.mp4', 'b.mp4']);
  assert.equal(o.canal, '2');
  assert.equal(o.troceoMb, '10');
  assert.equal(o.sinCifrar, true);
});

function deps(settings) {
  const lines = [], errors = [];
  return { lines, errors, deps: {
    store: { get: () => settings, checkAccess: () => true },
    tg: { connect: async () => true },
    service: { typeOf: () => 'video', loadChannel: async () => ({ catalog: { entries: [] }, error: '' }),
      upload: async () => ({ parts: [1] }) },
    cover: { coverAndDuration: async () => ({ coverB64: null, durationSec: 0, aviso: '' }) },
    log: t => lines.push(t), error: t => errors.push(t), version: '1.0.2', env: {},
  } };
}

test('ayuda y canales sin sesión', async () => {
  const a = deps({ channels });
  assert.equal(await cli.run(['--help'], a.deps), 0);
  assert.match(a.lines.join('\n'), /--canal/);
  const b = deps({ channels });
  assert.equal(await cli.run(['canales'], b.deps), 0);
  assert.match(b.lines[0], /1\. ★ Música \(original: Videoclips\) — id -100111 · vídeos/);
  const c = deps({ channels: [] });
  assert.equal(await cli.run(['canales'], c.deps), 3);
});

test('subir sin sesión: error claro código 3', async () => {
  const a = deps({ channels, apiId: '', apiHash: '', session: '' });
  const fs = require('fs'), os = require('os'), path = require('path');
  const f = path.join(os.tmpdir(), 'mediatel-cli-test.mp4');
  fs.writeFileSync(f, 'x');
  assert.equal(await cli.run(['subir', f, '--canal', '2'], a.deps), 3);
  assert.match(a.errors.join('\n'), /sesión de Telegram/);
  fs.unlinkSync(f);
});

test('estado e iniciar-sesion sin datos: mensajes con solución', async () => {
  const a = deps({ channels, apiId: '', apiHash: '', session: '' });
  a.deps.store.dataDir = () => '/home/angel/.config/mediatel';
  assert.equal(await cli.run(['estado'], a.deps), 3);
  assert.match(a.lines.join('\n'), /\.config\/mediatel/);
  assert.match(a.lines.join('\n'), /iniciar-sesion/);
  const b = deps({ channels, apiId: '', apiHash: '', session: '' });
  assert.equal(await cli.run(['iniciar-sesion'], b.deps), 3);
  assert.match(b.errors.join('\n'), /--telefono/);
});

test('subir a canal nuevo: wdcat creado y progreso', async () => {
  const fs = require('fs'), os = require('os'), path = require('path');
  const f = path.join(os.tmpdir(), 'mediatel-cli-nuevo.mp4');
  fs.writeFileSync(f, 'x');
  const a = deps({ channels, apiId: '1', apiHash: 'h', session: 's', chunkMb: 1, captureSec: 30 });
  a.deps.service.loadChannel = async () => ({ catalog: { entries: [] }, error: '', created: true });
  a.deps.service.upload = async (chatId, cat, file, cover, dur, progress) => {
    progress({kind:'upload',file:'x',part:1,parts:1,percent:100,bytesDone:1,bytesTotal:1,speedBps:1048576,etaSec:0}); return { parts: [1] };
  };
  assert.equal(await cli.run(['subir', f, '--canal', '2'], a.deps), 0);
  assert.match(a.lines.join('\n'), /wdcat\.bin creado/);
  assert.match(a.lines.join('\n'), /100 %/);
  assert.match(a.lines.join('\n'), /✓ Subido/);
  fs.unlinkSync(f);
});

test('crear-wdcat en canal nuevo y ya existente', async () => {
  const a = deps({ channels, apiId: '1', apiHash: 'h', session: 's' });
  a.deps.service.createWdcatIfMissing = async () =>
    ({ created: true, message: 'wdcat.bin vacío creado en el canal.' });
  assert.equal(await cli.run(['crear-wdcat', '--canal', '2'], a.deps), 0);
  assert.match(a.lines.join('\n'), /vacío creado/);
});
