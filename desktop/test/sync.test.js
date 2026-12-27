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

test('multimedia: ejemplo de Ángel sin groupId, por secuencia', () => {
  // wdcat antiguo o de otra app: la imagen abre grupo y los
  // archivos siguientes son de esa portada hasta la próxima.
  const entries = [
    { id: '0', title: 'portada.jpg', type: 'image' },
    { id: '1', title: 'video1.mp4', type: 'video' },
    { id: '2', title: 'video2.mp4', type: 'video' },
    { id: '3', title: 'archivo.png', type: 'image' },
    { id: '4', title: 'vide1.mkv', type: 'video' },
    { id: '5', title: 'v2.mkv', type: 'video' },
  ];
  const groups = service.multimediaGroups(entries);
  assert.deepEqual(groups.map(g => g.title), ['portada', 'archivo']);
  assert.deepEqual(groups[0].content.map(e => e.title), ['video1.mp4', 'video2.mp4']);
  assert.deepEqual(groups[1].content.map(e => e.title), ['vide1.mkv', 'v2.mkv']);
  assert.equal(groups[0].action, 'grupo');
  // Un solo archivo tras la portada: directo, sin pantalla nueva.
  const uno = service.multimediaGroups(entries.slice(0, 2));
  assert.equal(uno[0].action, 'reproducir');
  assert.equal(uno[0].entry.title, 'video1.mp4');
  // Audio tras portada también agrupa (disco con canciones).
  const disco = service.multimediaGroups([
    { id: '0', title: 'disco.webp', type: 'image' },
    { id: '1', title: 'tema1.m4b', type: 'audio' },
    { id: '2', title: 'tema2.flac', type: 'audio' },
  ]);
  assert.equal(disco[0].action, 'grupo');
  assert.equal(disco[0].content.length, 2);
});

test('multimedia: orden por número inicial y título limpio', () => {
  const groups = service.multimediaGroups([
    { id: '0', title: '000_Serie.jpg', type: 'image' },
    { id: '3', title: '003_Tres.mp4', type: 'video' },
    { id: '1', title: '001_Uno.mp4', type: 'video' },
    { id: '2', title: '002_Dos.mkv', type: 'video' },
  ]);
  assert.deepEqual(groups[0].content.map(e => e.title),
    ['001_Uno.mp4', '002_Dos.mkv', '003_Tres.mp4']);
  assert.equal(service.cleanEpisodeTitle('002_Dos.mkv'), 'Dos');
  assert.equal(service.cleanEpisodeTitle('video1.mp4'), 'video1');
  assert.equal(groups[0].title, 'Serie');
});

test('multimedia: secciones Continuar/Pendientes/Vistos y contador', () => {
  const content = [
    { id: '1', title: '001_Uno.mp4', type: 'video' },
    { id: '2', title: '002_Dos.mp4', type: 'video', lastPlayedAt: '2026-12-27T10:00:00Z', positionSec: 120 },
    { id: '3', title: '003_Tres.mp4', type: 'video' },
    { id: '4', title: '004_Cuatro.mp4', type: 'video' },
  ];
  const s = service.groupSections(content);
  assert.deepEqual(s.continuar.map(e => e.id), ['2']);
  assert.deepEqual(s.vistos.map(e => e.id), ['1']);
  assert.deepEqual(s.pendientes.map(e => e.id), ['3', '4']);
  assert.equal(s.total, 4); assert.equal(s.vistosCount, 1); assert.equal(s.pendientesCount, 3);
  assert.equal(s.focus.id, '2');
  // Sin lastPlayedAt (catálogo anterior) manda la posición guardada.
  const viejo = service.groupSections(content.map(e => ({ ...e, lastPlayedAt: '' })));
  assert.deepEqual(viejo.continuar.map(e => e.id), ['2']);
  // Sin reproducir nada: todo pendiente y foco en el primero.
  const nuevo = service.groupSections(content.map(e => ({ ...e, lastPlayedAt: '', positionSec: 0 })));
  assert.equal(nuevo.continuar.length, 0);
  assert.equal(nuevo.pendientes.length, 4);
  assert.equal(nuevo.vistosCount, 0); assert.equal(nuevo.pendientesCount, 4);
  assert.equal(nuevo.focus.id, '1');
});
