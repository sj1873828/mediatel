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

test('barra de progreso en salida no interactiva (SSH sin TTY)', async () => {
  const fs = require('fs'), os = require('os'), path = require('path');
  const f = path.join(os.tmpdir(), 'mediatel-cli-barra.mp4');
  fs.writeFileSync(f, 'x');
  const a = deps({ channels, apiId: '1', apiHash: 'h', session: 's', chunkMb: 1, captureSec: 30 });
  a.deps.isTTY = false;
  a.deps.service.upload = async (chatId, cat, file, cover, dur, progress) => {
    for (const pct of [0, 3, 7, 50, 97, 100])
      progress({kind:'upload',file:'x',part:0,parts:2,percent:pct,bytesDone:pct,bytesTotal:100,speedBps:2097152,etaSec:3});
    return { parts: [1, 2] };
  };
  assert.equal(await cli.run(['subir', f, '--canal', '2'], a.deps), 0);
  const out = a.lines.join('\n');
  assert.match(out, /\[█+░*\] 50 % trozo 1\/2 2\.0 MB\/s/);
  assert.match(out, /100 %/);
  assert.ok(!out.includes('3 %'), 'sin ensuciar: saltos pequeños se agrupan');
  fs.unlinkSync(f);
});

test('lanzador SSH: CLI sin DISPLAY y gráfica con mensaje claro', () => {
  const fs = require('fs'), os = require('os'), path = require('path');
  const { execFileSync, spawnSync } = require('child_process');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mediatel-launcher-'));
  fs.mkdirSync(path.join(dir, 'resources', 'app.asar'), { recursive: true });
  fs.writeFileSync(path.join(dir, 'resources', 'app.asar', 'cli-main.js'), 'console.log("CLI-HEADLESS", process.argv.slice(2).join(" "))');
  fs.writeFileSync(path.join(dir, 'mediatel-bin'),
    '#!/bin/sh\nif [ "$ELECTRON_RUN_AS_NODE" = 1 ]; then exec node "$@"; fi\necho BIN "$@"\n', { mode: 0o755 });
  fs.copyFileSync(path.join(__dirname, '..', 'launcher.sh'), path.join(dir, 'mediatel'));
  fs.chmodSync(path.join(dir, 'mediatel'), 0o755);
  const env = { ...process.env }; delete env.DISPLAY; delete env.WAYLAND_DISPLAY;
  const cliOut = execFileSync(path.join(dir, 'mediatel'), ['estado'], { env, encoding: 'utf8' });
  assert.match(cliOut, /CLI-HEADLESS estado/);
  const gui = spawnSync(path.join(dir, 'mediatel'), [], { env, encoding: 'utf8' });
  assert.equal(gui.status, 3);
  assert.match(gui.stderr, /no hay pantalla gráfica/);
  assert.ok(!gui.stderr.includes('Missing X server'));
});

test('store: secreto enc: ilegible no se pisa al guardar', () => {
  const fs = require('fs'), os = require('os'), path = require('path');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mediatel-store-'));
  const enc = 'enc:' + Buffer.from('sesion-del-llavero').toString('base64');
  fs.writeFileSync(path.join(dir, 'settings.json'), JSON.stringify({
    apiId: '1', sec_apiHash: 'b64:' + Buffer.from('h').toString('base64'),
    sec_session: enc, channels: [{ chatId: '-1001', title: 'Nuevo', sec_password: enc, sec_access: '' }],
  }));
  delete require.cache[require.resolve('../src/store')];
  const store = require('../src/store');
  store.init(dir, null, []);
  assert.equal(store.secretUnreadable(), true);
  store.update({ chunkMb: 5 }); // guardar ajustes no debe borrar la sesión
  const raw = JSON.parse(fs.readFileSync(path.join(dir, 'settings.json'), 'utf8'));
  assert.equal(raw.sec_session, enc);
  assert.equal(raw.channels[0].sec_password, enc);
});

test('actualizar relee wdcat y dice fichas/nuevas', async () => {
  const a = deps({ channels, apiId: '1', apiHash: 'h', session: 's' });
  a.deps.service.refreshChannel = async chatId => {
    assert.equal(chatId, '-100222');
    return { total: 7, nuevas: 2, message: 'Actualizado desde wdcat.bin: 7 fichas en total, 2 nueva(s).' };
  };
  assert.equal(cli.isCli(['actualizar', '--canal', '2']), true);
  assert.equal(await cli.run(['actualizar', '--canal', '2'], a.deps), 0);
  assert.match(a.lines.join('\n'), /7 fichas en total, 2 nueva/);
  const b = deps({ channels, apiId: '1', apiHash: 'h', session: 's' });
  b.deps.service.refreshChannel = async () => { throw new Error('Este canal aún no tiene wdcat.bin. Se mantiene la galería local.'); };
  assert.equal(await cli.run(['actualizar', '--canal', '1'], b.deps), 1);
  assert.match(b.errors.join('\n'), /Se mantiene la galería local/);
});
