'use strict';
// Cliente Telegram (MTProto, teleproto) de mediatel Linux. Autor: Ángel
const { TelegramClient, Api, utils } = require('teleproto');
const { StringSession } = require('teleproto/sessions');
const { CustomFile } = require('teleproto/client/uploads');
const store = require('./store');
const { toTdId, toServerId } = require('./msgid');

let client = null;
let entities = new Map(); // chatId marcado (string) -> entidad
let meId = null;
let pendingCode = null, pendingPassword = null;
let authState = 'closed', lastError = '';
let builtWith = '';

function fingerprint() { const s = store.get(); return [s.apiId, s.apiHash, s.session].join('|'); }
function build() {
  const s = store.get(); builtWith = fingerprint();
  if (!s.apiId || !s.apiHash) throw new Error('Faltan api_id y api_hash en Ajustes');
  client = new TelegramClient(new StringSession(s.session || ''), parseInt(s.apiId, 10), s.apiHash, {
    connectionRetries: 5, deviceModel: 'mediatel Linux', systemVersion: 'Linux',
    appVersion: '1.0.17', langCode: 'es',
  });
  client.setLogLevel('error');
  return client;
}
function saveSession() { try { store.update({ session: client.session.save() }); } catch (e) {} }
async function connect() {
  if (client && authState === 'ready') return true;
  // Si la sesión/ajustes cambiaron desde que se creó el cliente
  // (importar copia, iniciar sesión en terminal…), se recrea: un
  // cliente viejo con sesión vacía pedía iniciar sesión en bucle
  // aunque ya hubiera sesión guardada.
  if (client && builtWith !== fingerprint()) { try { await client.disconnect(); } catch (e) {} client = null; entities.clear(); }
  if (!client) build();
  await client.connect();
  if (await client.checkAuthorization()) {
    authState = 'ready'; saveSession();
    try { const me = await client.getMe(); meId = String(utils.getPeerId(me)); } catch (e) {}
    return true;
  }
  authState = 'waitLogin';
  return false;
}
const ready = () => authState === 'ready';
const state = () => ({ authState, lastError });

// Inicio de sesión interactivo: el código y la contraseña 2FA se
// piden a la interfaz con promesas que resuelven submitCode/Password.
async function login(onPrompt) {
  if (await connect().catch(() => false)) return true; // ya había sesión
  if (client && builtWith !== fingerprint()) { try { await client.disconnect(); } catch (e) {} client = null; }
  if (!client) build();
  const s = store.get();
  if (!s.phone) throw new Error('Falta el teléfono en Ajustes');
  authState = 'loggingIn'; lastError = '';
  try {
    await client.start({
      phoneNumber: s.phone,
      phoneCode: async () => { onPrompt('code'); return new Promise(r => { pendingCode = r; }); },
      password: async () => { onPrompt('password'); return new Promise(r => { pendingPassword = r; }); },
      onError: e => { lastError = e.message || String(e); },
    });
    authState = 'ready'; saveSession();
    try { const me = await client.getMe(); meId = String(utils.getPeerId(me)); } catch (e) {}
    return true;
  } catch (e) { authState = 'waitLogin'; lastError = e.message || String(e); throw e; }
}
function submitCode(code) { if (pendingCode) { pendingCode(code.trim()); pendingCode = null; } }
function submitPassword(p) { if (pendingPassword) { pendingPassword(p); pendingPassword = null; } }
async function logout() {
  try { if (client) await client.invoke(new Api.auth.LogOut()); } catch (e) {}
  authState = 'closed'; client = null; entities.clear();
  store.update({ session: '' });
}

async function listChats(limit = 200) {
  await ensure();
  const dialogs = await client.getDialogs({ limit });
  const out = [];
  if (meId) out.push({ chatId: meId, title: 'Mensajes guardados' });
  for (const d of dialogs) {
    const id = String(d.id);
    entities.set(id, d.entity);
    if (id === meId) continue;
    const title = (d.title || d.name || '').trim();
    if (title) out.push({ chatId: id, title });
  }
  return out;
}
async function ensure() {
  if (!ready()) { const ok = await connect(); if (!ok) throw new Error('Telegram no conectado: inicia sesión en Ajustes'); }
}
async function entity(chatId) {
  const id = String(chatId);
  if (entities.has(id)) return entities.get(id);
  if (id === meId) return 'me';
  await listChats(500);
  if (entities.has(id)) return entities.get(id);
  // Último recurso: que teleproto resuelva el id marcado.
  return client.getInputEntity(BigInt(id));
}
async function history(chatId, offsetId = 0, limit = 100) {
  await ensure();
  const msgs = await client.getMessages(await entity(chatId), { limit, offsetId });
  return [...msgs].filter(m => m && m.id);
}
const messageCache = new Map(); // chatId:id -> mensaje (evita un getMessages por trozo al reproducir)
async function message(chatId, id) {
  id = toServerId(id); // wdcat guarda id TDLib; teleproto quiere el del servidor
  await ensure();
  const k = chatId + ':' + id;
  if (messageCache.has(k)) return messageCache.get(k);
  const msgs = await client.getMessages(await entity(chatId), { ids: [Number(id)] });
  const m = [...msgs][0];
  if (!m) throw new Error('Mensaje no encontrado en Telegram');
  if (messageCache.size > 128) messageCache.clear();
  messageCache.set(k, m);
  return m;
}
function docInfo(msg) {
  const media = msg && msg.media;
  if (!media) return null;
  if (media.className === 'MessageMediaPhoto' && media.photo) {
    const sizes = media.photo.sizes || [];
    const big = sizes[sizes.length - 1];
    return { kind: 'photo', name: null, mime: 'image/jpeg', size: big && big.size ? Number(big.size) : 0, duration: 0, caption: msg.message || '' };
  }
  const doc = media.document;
  if (!doc || doc.className === 'DocumentEmpty') return null;
  let name = null, duration = 0, title = null, performer = null;
  for (const a of doc.attributes || []) {
    if (a.className === 'DocumentAttributeFilename') name = a.fileName;
    if (a.className === 'DocumentAttributeVideo' || a.className === 'DocumentAttributeAudio') duration = a.duration || 0;
    if (a.className === 'DocumentAttributeAudio') { title = a.title; performer = a.performer; }
  }
  return {
    kind: 'document', name, mime: doc.mimeType || null, size: Number(doc.size || 0),
    duration, title, performer, caption: msg.message || '',
    fileId: doc.id ? String(doc.id) : null, hasThumb: !!(doc.thumbs && doc.thumbs.length),
  };
}
async function downloadWhole(chatId, messageId) {
  const msg = await message(chatId, messageId);
  const buf = await client.downloadMedia(msg);
  if (!buf) throw new Error('El mensaje no contiene archivo descargable');
  return Buffer.isBuffer(buf) ? buf : Buffer.from(buf);
}
async function downloadThumb(chatId, messageId) {
  const msg = await message(chatId, messageId);
  const buf = await client.downloadMedia(msg, { thumb: 0 });
  return buf ? (Buffer.isBuffer(buf) ? buf : Buffer.from(buf)) : null;
}
// Rango exacto de un mensaje, para streaming sin bajar el archivo.
// La señal aborta la descarga en cuanto el reproductor cierra el rango.
async function downloadRange(chatId, messageId, offset, length, signal) {
  const msg = await message(chatId, messageId);
  const chunks = []; let got = 0;
  for await (const chunk of client.iterDownload(msg, { offset, limit: length, requestSize: 512 * 1024, signal })) {
    chunks.push(chunk); got += chunk.length;
    if (got >= length) break;
  }
  return Buffer.concat(chunks).subarray(0, length);
}
async function sendDocument(chatId, buffer, name, onProgress) {
  await ensure();
  const file = new CustomFile(name, buffer.length, '', buffer);
  const msg = await client.sendFile(await entity(chatId), { file, forceDocument: true,
    progressCallback: onProgress ? (fraction) => { try { onProgress(Math.max(0, Math.min(1, Number(fraction) || 0))); } catch (e) {} } : undefined });
  const info = docInfo(msg);
  return { messageId: toTdId(msg.id), fileId: info && info.fileId, uniqueId: null }; // a wdcat, id TDLib
}
async function deleteMessages(chatId, ids) {
  const list = [...new Set(ids.filter(x => x))].map(toServerId);
  if (list.length) await client.deleteMessages(await entity(chatId), list, { revoke: true });
}
module.exports = { toTdId, toServerId, connect, login, submitCode, submitPassword, logout, ready, state, listChats, history, message, docInfo, downloadWhole, downloadThumb, downloadRange, sendDocument, deleteMessages };
