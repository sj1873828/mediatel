'use strict';
// Pruebas del backup Markdown en claro. Autor: Ángel
const { test } = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const plain = require('../src/plain-backup');
const cli = require('../src/cli');

const settings = {
  apiId: '12345', apiHash: 'hash-de-prueba', phone: '+34000000000',
  botToken: 'token-de-prueba', botChatId: '-100999', session: 'sesion-de-prueba',
  encrypt: true, generalPassword: 'general-de-prueba', chunkMb: 10, captureSec: 30,
  webdavUrl: 'https://ejemplo.invalid/dav', webdavUser: 'angel', webdavPassword: 'dav-de-prueba',
  deviceId: 'disp-1', view: 'caratula', sort: 'recent', firstImageCover: false,
  channels: [
    { chatId: '-100111', title: 'Videoclips', customName: 'Música', typeFilter: 'video',
      password: 'canal-de-prueba', accessHash: 'v1:verificador' },
    { chatId: '-100222', title: 'Películas', customName: '', typeFilter: 'video', password: '' },
  ],
  rawSecure: {}, rawPrefs: {},
};

test('markdown con canales, credenciales y contraseñas', () => {
  const md = plain.markdown(settings, new Date(2026, 11, 27, 15, 5), '1.0.13');
  assert.match(md, /# Backup de mediatel \(Linux\)/);
  assert.match(md, /Archivo en claro con secretos/);
  assert.match(md, /api_id/); assert.match(md, /12345/);
  assert.match(md, /hash-de-prueba/); assert.match(md, /sesion-de-prueba/);
  assert.match(md, /general-de-prueba/); assert.match(md, /canal-de-prueba/);
  assert.match(md, /Música/); assert.match(md, /-100222/);
  assert.match(md, /verificador PBKDF2/);
  assert.equal(plain.fileName(new Date(2026, 11, 27, 15, 5)), 'mediatel-backup-20261227-1505.md');
});

test('exportar-backup exige confirmación y guarda con 600', async () => {
  const target = path.join(os.tmpdir(), 'mediatel-backup-test-' + process.pid + '.md');
  const lines = [], errors = [];
  const deps = {
    store: { get: () => settings, checkAccess: () => true },
    tg: {}, service: {}, cover: {},
    log: t => lines.push(t), error: t => errors.push(t),
    version: '1.0.13', env: {}, isTTY: false,
  };
  assert.equal(await cli.run(['exportar-backup', target], deps), 2);
  assert.equal(fs.existsSync(target), false);
  assert.equal(await cli.run(['exportar-backup', target, '--confirmo-en-claro'], deps), 0);
  assert.match(fs.readFileSync(target, 'utf8'), /hash-de-prueba/);
  assert.equal(fs.statSync(target).mode & 0o777, 0o600);
  assert.equal(await cli.run(['exportar-backup', target, '--confirmo-en-claro'], deps), 1);
  fs.unlinkSync(target);
});
