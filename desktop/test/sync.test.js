'use strict';
// Pruebas de sincronización por tandas y archivos muertos. Autor: Ángel
const { test } = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const store = require('../src/store');
const service = require('../src/service');

test('archivo muerto: huérfanos sí, normales y wdcat no', () => {
  assert.equal(service.isDeadName('preview.bin'), true);
  assert.equal(service.isDeadName('0123456789abcdef0123456789abcdef.bin'), true);
  assert.equal(service.isDeadName('pelicula.mp4.part003'), true);
  assert.equal(service.isDeadName('pelicula.mp4'), false);
  assert.equal(service.isDeadName('wdcat.bin'), false);
  assert.equal(service.isDeadName('libro.epub'), false);
});

test('máximo de sincronizados por defecto 1000 y por canal', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mediatel-sync-'));
  store.init(dir, null, null);
  assert.equal(service.maxSync('-1001'), 1000);
  store.update({ channels: [{ chatId: '-1001', title: 'X', maxSync: 250 }] });
  assert.equal(service.maxSync('-1001'), 250);
  fs.rmSync(dir, { recursive: true, force: true });
});
