'use strict';
// Ids de mensaje cruzados Android (TDLib) <-> Linux (teleproto).
// Autor: Ángel
const test = require('node:test');
const assert = require('node:assert');
const { toTdId, toServerId, normalizeCatalog } = require('../src/msgid');

test('id del servidor a id TDLib y vuelta', () => {
  assert.equal(toTdId(12345), 12345 * 1048576);
  assert.equal(toServerId(12345 * 1048576), 12345);
  assert.equal(toTdId(0), 0);
  assert.equal(toServerId(0), 0);
});
test('heredados de ambos lados se aceptan', () => {
  // Ficha escrita por Android/ytdltel: id TDLib ya, no se toca al
  // guardar y teleproto recibe el del servidor.
  assert.equal(toTdId(987 * 1048576), 987 * 1048576);
  assert.equal(toServerId(987 * 1048576), 987);
  // Ficha escrita por Linux <= 1.0.4: id del servidor, se
  // normaliza a TDLib y teleproto lo recibe tal cual.
  assert.equal(toTdId(987), 987 * 1048576);
  assert.equal(toServerId(987), 987);
  // Id de servidor grande no múltiplo de 2^20: no es TDLib.
  assert.equal(toServerId(2000001), 2000001);
  assert.equal(toTdId(2000001), 2000001 * 1048576);
});
test('catálogo heredado de Linux se normaliza entero', () => {
  const cat = { entries: [{ originalMessageId: 10, previewMessageId: 9,
    parts: [{ messageId: 10 }, { messageId: 11 * 1048576 }] }] };
  normalizeCatalog(cat);
  assert.equal(cat.entries[0].originalMessageId, 10 * 1048576);
  assert.equal(cat.entries[0].previewMessageId, 9 * 1048576);
  assert.equal(cat.entries[0].parts[0].messageId, 10 * 1048576);
  assert.equal(cat.entries[0].parts[1].messageId, 11 * 1048576);
});
