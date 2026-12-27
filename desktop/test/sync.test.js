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

test('multimedia: ejemplo de Ángel, portadas y grupos', () => {
  // Timeline: portada.jpg, video1.mp4, video2.mp4, archivo.png,
  // vide1.mkv, v2.mkv. Sincronizar en abierto no crea ficha de la
  // imagen: los vídeos llevan groupId/groupTitle de su portada.
  const entries = [
    { id: '1', title: 'video1.mp4', type: 'video', groupId: 'g1', groupTitle: 'portada' },
    { id: '2', title: 'video2.mp4', type: 'video', groupId: 'g1', groupTitle: 'portada' },
    { id: '3', title: 'vide1.mkv', type: 'video', groupId: 'g2', groupTitle: 'archivo' },
    { id: '4', title: 'v2.mkv', type: 'video', groupId: 'g2', groupTitle: 'archivo' },
  ];
  const groups = service.multimediaGroups(entries);
  assert.deepEqual(groups.map(g => g.title), ['portada', 'archivo']);
  assert.deepEqual(groups[0].content.map(e => e.title), ['video1.mp4', 'video2.mp4']);
  assert.deepEqual(groups[1].content.map(e => e.title), ['vide1.mkv', 'v2.mkv']);
  assert.equal(groups[0].action, 'grupo');
  assert.equal(groups[1].action, 'grupo');
});

test('multimedia: un solo archivo dentro se reproduce directo', () => {
  const sync = service.multimediaGroups([
    { id: '1', title: 'pelicula.mp4', type: 'video', groupId: 'g1', groupTitle: 'portada' },
  ]);
  assert.equal(sync[0].action, 'reproducir');
  assert.equal(sync[0].entry.title, 'pelicula.mp4');
  // Portada subida desde la app: la imagen es ficha del grupo pero
  // no cuenta como contenido.
  const subida = service.multimediaGroups([
    { id: '0', title: 'portada.jpg', type: 'image', groupId: 'g1', groupTitle: 'portada' },
    { id: '1', title: 'pelicula.mp4', type: 'video', groupId: 'g1', groupTitle: 'portada' },
  ]);
  assert.equal(subida[0].content.length, 1);
  assert.equal(subida[0].action, 'reproducir');
  assert.equal(subida[0].entry.title, 'pelicula.mp4');
  // Disco: portada + canciones = pantalla del grupo.
  const disco = service.multimediaGroups([
    { id: '0', title: 'disco.jpg', type: 'image', groupId: 'g1', groupTitle: 'disco' },
    { id: '1', title: 'tema1.mp3', type: 'audio', groupId: 'g1', groupTitle: 'disco' },
    { id: '2', title: 'tema2.mp3', type: 'audio', groupId: 'g1', groupTitle: 'disco' },
  ]);
  assert.equal(disco[0].action, 'grupo');
  assert.deepEqual(disco[0].content.map(e => e.title), ['tema1.mp3', 'tema2.mp3']);
});
