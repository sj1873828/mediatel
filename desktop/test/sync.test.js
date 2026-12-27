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
  assert.deepEqual(groups[1].content.map(e => e.title),
    ['vide1.mkv', 'v2.mkv']);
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

// --- Sincronización por tandas con cursor (regresión) ---
const tg = require('../src/telegram');
function fakeChannel(messages) {
  tg.history = async (chatId, offsetId, limit) => messages
    .filter(m => !offsetId || m.id < offsetId)
    .sort((a, b) => b.id - a.id).slice(0, limit);
  tg.docInfo = m => ({ kind: m.kind || 'document', name: m.name,
    mime: m.mime || null, size: 1000, duration: 60, caption: '',
    fileId: String(m.id) });
  tg.downloadThumb = async () => null;
  tg.downloadWhole = async () => Buffer.from('imagen');
  tg.sendDocument = async () => ({ messageId: 999999, fileId: 'wdcat' });
  tg.deleteMessages = async () => {};
}
const freshCatalog = () => ({ format: 'wdcat', version: 1, revision: 0,
  updatedAt: '', entries: [], playlists: [], syncCursor: 0,
  syncScanned: 0, syncComplete: false });

test('sincronizar por tandas: 10 + 10 + resto, sin duplicar ni saltar, y novedades', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mediatel-tandas-'));
  store.init(dir, null, null);
  store.update({ channels: [{ chatId: '-2001', title: 'X', maxSync: 10, typeFilter: 'video' }] });
  const messages = [];
  for (let id = 1; id <= 25; id++) messages.push({ id, name: `video${id}.mp4`, mime: 'video/mp4' });
  fakeChannel(messages);
  const cat = freshCatalog();
  let r = await service.syncOpen('-2001', cat, false, null);
  assert.equal(r.added, 10);
  assert.equal(cat.entries.length, 10);
  assert.equal(cat.syncComplete, false);
  assert.equal(cat.syncCursor, 16 * 1048576);
  r = await service.syncOpen('-2001', cat, false, null);
  assert.equal(r.added, 10);
  assert.equal(cat.entries.length, 20);
  assert.equal(cat.syncCursor, 6 * 1048576);
  r = await service.syncOpen('-2001', cat, false, null);
  assert.equal(r.added, 5);
  assert.equal(cat.entries.length, 25);
  assert.equal(cat.syncComplete, true);
  assert.equal(cat.syncCursor, 0);
  const ids = cat.entries.map(e => e.originalMessageId / 1048576);
  assert.deepEqual(ids, Array.from({ length: 25 }, (_, i) => i + 1));
  r = await service.syncOpen('-2001', cat, false, null);
  assert.equal(r.added, 0);
  assert.equal(cat.entries.length, 25);
  messages.push({ id: 26, name: 'nuevo.mp4', mime: 'video/mp4' });
  r = await service.syncOpen('-2001', cat, false, null);
  assert.equal(r.added, 1);
  assert.equal(cat.entries.length, 26);
  assert.equal(new Set(cat.entries.map(e => e.originalMessageId)).size, 26);
  fs.rmSync(dir, { recursive: true, force: true });
});

test('multimedia sin cifrar entre tandas: cada imagen abre su grupo', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mediatel-multi-'));
  store.init(dir, null, null);
  store.update({ channels: [{ chatId: '-2002', title: 'M', maxSync: 10, typeFilter: 'multimedia' }] });
  fakeChannel([
    { id: 1, name: 'portada.jpg', mime: 'image/jpeg', kind: 'photo' },
    { id: 2, name: 'video1.mp4', mime: 'video/mp4' },
    { id: 3, name: 'video2.mp4', mime: 'video/mp4' },
    { id: 4, name: 'archivo.png', mime: 'image/png', kind: 'photo' },
    { id: 5, name: 'vide1.mkv', mime: 'video/x-matroska' },
    { id: 6, name: 'v2.mkv', mime: 'video/x-matroska' },
    { id: 7, name: 'v3.mkv', mime: 'video/x-matroska' },
    { id: 8, name: 'v4.mkv', mime: 'video/x-matroska' },
    { id: 9, name: 'v5.mkv', mime: 'video/x-matroska' },
    { id: 10, name: 'v6.mkv', mime: 'video/x-matroska' },
    { id: 11, name: 'v7.mkv', mime: 'video/x-matroska' },
    { id: 12, name: 'v8.mkv', mime: 'video/x-matroska' },
  ]);
  const cat = freshCatalog();
  let r = await service.syncOpen('-2002', cat, false, null);
  assert.equal(r.added, 10);
  r = await service.syncOpen('-2002', cat, false, null);
  assert.equal(r.added, 2);
  assert.equal(cat.entries.length, 12);
  assert.equal(cat.entries.filter(e => e.type === 'image').length, 2);
  const groups = service.multimediaGroups(cat.entries);
  assert.deepEqual(groups.map(g => g.title), ['portada', 'archivo']);
  assert.deepEqual(groups[0].content.map(e => e.title), ['video1.mp4', 'video2.mp4']);
  assert.deepEqual(groups[1].content.map(e => e.title), ['vide1.mkv', 'v2.mkv', 'v3.mkv', 'v4.mkv', 'v5.mkv', 'v6.mkv', 'v7.mkv', 'v8.mkv']);
  fs.rmSync(dir, { recursive: true, force: true });
});

test('multimedia sin cifrar no colapsa aunque compartan groupId guardado', () => {
  const mk = (id, title, type) => ({ id: String(id), title, type,
    groupId: 'mismo-grupo', groupTitle: 'primera',
    originalMessageId: id * 1048576 });
  const entries = [
    mk(6, 'v2.mkv', 'video'), mk(1, 'portada.jpg', 'image'),
    mk(3, 'video2.mp4', 'video'), mk(4, 'archivo.png', 'image'),
    mk(2, 'video1.mp4', 'video'), mk(5, 'vide1.mkv', 'video'),
    mk(7, 'otra.jpg', 'image'), mk(8, 'solo.mp4', 'video'),
  ];
  const groups = service.multimediaGroups(entries);
  assert.deepEqual(groups.map(g => g.title), ['portada', 'archivo', 'otra']);
  assert.deepEqual(groups.map(g => g.content.length), [2, 2, 1]);
  assert.equal(groups[2].action, 'reproducir');
});

test('multimedia: cifrado sin originalMessageId manda el primer trozo', () => {
  const groups = service.multimediaGroups([
    { id: '2', title: 'video2.mp4', type: 'video', encrypted: true,
      parts: [{ messageId: 300 }] },
    { id: '0', title: 'portada.jpg', type: 'image', encrypted: true,
      parts: [{ messageId: 100 }] },
    { id: '3', title: 'archivo.png', type: 'image', encrypted: true,
      parts: [{ messageId: 400 }] },
    { id: '1', title: 'video1.mp4', type: 'video', encrypted: true,
      parts: [{ messageId: 200 }] },
    { id: '4', title: 'vide1.mkv', type: 'video', encrypted: true,
      parts: [{ messageId: 500 }] },
  ]);
  assert.deepEqual(groups.map(g => g.title), ['portada', 'archivo']);
  assert.deepEqual(groups[0].content.map(e => e.title),
    ['video1.mp4', 'video2.mp4']);
  assert.deepEqual(groups[1].content.map(e => e.title), ['vide1.mkv']);
  assert.equal(groups[1].action, 'reproducir');
});

test('multimedia: desordenado por message_id e imagen other por trozo', () => {
  const groups = service.multimediaGroups([
    { id: '5', title: 'v2.mkv', type: 'video', originalMessageId: 60 },
    { id: '0', title: 'Portada', type: 'other', originalMessageId: 10,
      parts: [{ messageId: 10, remoteName: 'portada.jpg' }] },
    { id: '1', title: 'video1.mp4', type: 'video', originalMessageId: 20 },
    { id: '2', title: 'video2.mp4', type: 'video', originalMessageId: 30 },
  ]);
  assert.equal(groups.length, 1);
  assert.equal(groups[0].title, 'Portada');
  assert.deepEqual(groups[0].content.map(e => e.title),
    ['video1.mp4', 'video2.mp4', 'v2.mkv']);
  // Mezclados con/sin número: manda el canal, no salta el extra.
  const mezclados = service.multimediaGroups([
    { id: '0', title: 'portada.jpg', type: 'image', originalMessageId: 10 },
    { id: '1', title: '002_Dos.mp4', type: 'video', originalMessageId: 20 },
    { id: '2', title: 'extra.mp4', type: 'video', originalMessageId: 30 },
  ]);
  assert.deepEqual(mezclados[0].content.map(e => e.title),
    ['002_Dos.mp4', 'extra.mp4']);
});

// --- Multimedia 1.0.20: causa raíz en datos reales ---
test('multimedia: imagen,vídeo,imagen,vídeo cifrado heredado son 2 portadas', () => {
  // Fichas reales cifradas/heredadas: la imagen viene «other»,
  // sin MIME, título con extensión y trozo opaco .bin. Antes
  // mandaba el trozo y la galería enseñaba las cuatro sueltas.
  const bin = n => [{ messageId: n, remoteName: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4.bin' }];
  const groups = service.multimediaGroups([
    { id: 'v2', title: 'video2.mp4', type: 'other', encrypted: true, originalMessageId: 40, parts: bin(40) },
    { id: 'i1', title: 'portada.jpg', type: 'other', encrypted: true, originalMessageId: 10, parts: bin(10) },
    { id: 'v1', title: 'video1.mp4', type: 'other', encrypted: true, originalMessageId: 20, parts: bin(20) },
    { id: 'i2', title: 'archivo.png', type: 'other', encrypted: true, originalMessageId: 30, parts: bin(30) },
  ]);
  assert.equal(groups.length, 2);
  assert.deepEqual(groups.map(g => g.title), ['portada', 'archivo']);
  assert.deepEqual(groups.map(g => g.content.map(e => e.title)),
    [['video1.mp4'], ['video2.mp4']]);
  assert.deepEqual(groups.map(g => g.action), ['reproducir', 'reproducir']);
});

test('multimedia: imagen + 5 vídeos, una portada con los cinco', () => {
  const entries = [{ id: 'i', title: 'serie.jpg', type: 'image', originalMessageId: 1 }];
  for (let n = 1; n <= 5; n++)
    entries.push({ id: 'v' + n, title: `cap${n}.mkv`, type: 'video', originalMessageId: 1 + n });
  const groups = service.multimediaGroups([...entries].reverse());
  assert.equal(groups.length, 1);
  assert.equal(groups[0].title, 'serie');
  assert.deepEqual(groups[0].content.map(e => e.title),
    ['cap1.mkv', 'cap2.mkv', 'cap3.mkv', 'cap4.mkv', 'cap5.mkv']);
  assert.equal(groups[0].action, 'grupo');
});

test('multimedia: foto Telegram sin extensión y portada heredada sin señal', () => {
  const foto = service.multimediaGroups([
    { id: 'i', title: 'Mi película', type: 'other', mimeType: 'image/jpeg',
      originalMessageId: 10, parts: [{ messageId: 10, remoteName: null }] },
    { id: 'v', title: 'pelicula.mp4', type: 'video', originalMessageId: 20 },
  ]);
  assert.equal(foto.length, 1);
  assert.deepEqual(foto[0].content.map(e => e.title), ['pelicula.mp4']);
  // Sin type, sin MIME y sin extensión: manda groupTitle propio.
  const heredada = service.multimediaGroups([
    { id: 'i', title: 'Portada', type: 'other', encrypted: true,
      groupId: 'g1', groupTitle: 'Portada', originalMessageId: 10,
      parts: [{ messageId: 10, remoteName: 'aaaa.bin' }] },
    { id: 'v', title: 'video1.mp4', type: 'video', encrypted: true,
      groupId: 'g1', groupTitle: 'Portada', originalMessageId: 20 },
    { id: 'i2', title: 'Otra', type: 'other', encrypted: true,
      groupId: 'g2', groupTitle: 'Otra', originalMessageId: 30,
      parts: [{ messageId: 30, remoteName: 'bbbb.bin' }] },
    { id: 'v2', title: 'video2.mp4', type: 'video', encrypted: true,
      groupId: 'g2', groupTitle: 'Otra', originalMessageId: 40 },
  ]);
  assert.deepEqual(heredada.map(g => g.title), ['Portada', 'Otra']);
  assert.deepEqual(heredada.map(g => g.content.map(e => e.title)),
    [['video1.mp4'], ['video2.mp4']]);
});

test('multimedia: duplicados de caché local y ids mezclados no rompen la secuencia', () => {
  // Mismo mensaje con dos ids de ficha (caché antigua + wdcat) e
  // ids de servidor mezclados con ids TDLib.
  const groups = service.multimediaGroups([
    { id: 'i1-vieja', title: 'portada.jpg', type: 'other', originalMessageId: 10 },
    { id: 'v1', title: 'video1.mp4', type: 'video', originalMessageId: 11 * 1048576 },
    { id: 'i1', title: 'portada.jpg', type: 'image', originalMessageId: 10 * 1048576, coverSmall: 'x' },
    { id: 'i2', title: 'archivo.png', type: 'image', originalMessageId: 12 },
    { id: 'v2', title: 'video2.mp4', type: 'video', originalMessageId: 13 * 1048576 },
  ]);
  assert.deepEqual(groups.map(g => g.title), ['portada', 'archivo']);
  assert.deepEqual(groups.map(g => g.content.map(e => e.title)),
    [['video1.mp4'], ['video2.mp4']]);
  // Fusión: la ficha local antigua del mismo mensaje no duplica.
  const merged = service.mergeCatalogs(
    { revision: 1, entries: [{ id: 'vieja', title: 'portada.jpg', type: 'other', originalMessageId: 10 * 1048576 }] },
    { revision: 2, entries: [
      { id: 'i1', title: 'portada.jpg', type: 'image', originalMessageId: 10 * 1048576 },
      { id: 'v1', title: 'video1.mp4', type: 'video', originalMessageId: 11 * 1048576 }] });
  assert.equal(merged.entries.length, 2);
  assert.equal(service.multimediaGroups(merged.entries).length, 1);
});

test('multimedia: series numeradas que reinician no se entrelazan; sueltos antes de la primera imagen', () => {
  const groups = service.multimediaGroups([
    { id: 'a0', title: '000_SerieA.jpg', type: 'image', originalMessageId: 10 },
    { id: 'a1', title: '001_Uno.mp4', type: 'video', originalMessageId: 20 },
    { id: 'a2', title: '002_Dos.mp4', type: 'video', originalMessageId: 30 },
    { id: 'b0', title: '000_SerieB.jpg', type: 'image', originalMessageId: 40 },
    { id: 'b1', title: '001_Uno.mp4', type: 'video', originalMessageId: 50 },
  ]);
  assert.deepEqual(groups.map(g => g.title), ['SerieA', 'SerieB']);
  assert.deepEqual(groups.map(g => g.content.length), [2, 1]);
  const sueltos = service.multimediaGroups([
    { id: 'x', title: 'suelto.mp4', type: 'video', originalMessageId: 5 },
    { id: 'i', title: 'portada.jpg', type: 'image', originalMessageId: 10 },
    { id: 'v', title: 'video1.mp4', type: 'video', originalMessageId: 20 },
  ]);
  assert.equal(sueltos.length, 2);
  assert.deepEqual(sueltos[0].content.map(e => e.title), ['suelto.mp4']);
  assert.deepEqual(sueltos[1].content.map(e => e.title), ['video1.mp4']);
  assert.equal(service.normalizeTypeFilter('todos'), 'all');
  assert.equal(service.normalizeTypeFilter(' Multimedia '), 'multimedia');
});

test('multimedia sin cifrar: foto sin nombre queda imagen al sincronizar', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mediatel-foto-'));
  store.init(dir, null, null);
  store.update({ channels: [{ chatId: '-2003', title: 'M', maxSync: 100, typeFilter: 'multimedia' }] });
  tg.history = async (chatId, offsetId, limit) => [
    { id: 1, kind: 'photo', name: null, mime: 'image/jpeg', caption: 'Mi película' },
    { id: 2, name: 'pelicula.mp4', mime: 'video/mp4' },
    { id: 3, kind: 'photo', name: null, mime: 'image/jpeg', caption: 'Otra' },
    { id: 4, name: 'otra.mp4', mime: 'video/mp4' },
  ].filter(m => !offsetId || m.id < offsetId)
   .sort((a, b) => b.id - a.id).slice(0, limit);
  tg.docInfo = m => ({ kind: m.kind || 'document', name: m.name,
    mime: m.mime || null, size: 1000, duration: 60,
    caption: m.caption || '', fileId: String(m.id) });
  tg.downloadThumb = async () => null;
  tg.downloadWhole = async () => Buffer.from('imagen');
  tg.sendDocument = async () => ({ messageId: 999999, fileId: 'wdcat' });
  tg.deleteMessages = async () => {};
  const cat = freshCatalog();
  const r = await service.syncOpen('-2003', cat, false, null);
  assert.equal(r.added, 4);
  assert.deepEqual(cat.entries.filter(e => e.type === 'image').map(e => e.title),
    ['Mi película', 'Otra']);
  const groups = service.multimediaGroups(cat.entries);
  assert.deepEqual(groups.map(g => g.title), ['Mi película', 'Otra']);
  assert.deepEqual(groups.map(g => g.content.map(e => e.title)),
    [['pelicula.mp4'], ['otra.mp4']]);
  fs.rmSync(dir, { recursive: true, force: true });
});
