'use strict';
// Copia mediatel (.mediatel; antes .wdfotos), idéntica por
// dentro a ytdltel/wdFotos/mediatel Android:
// zip cifrado entero WDF1 con meta.json, wdfotos_telegram.json y
// tdlib/**. En Linux la sesión es MTProto propia, pero los tdlib/**
// importados se conservan tal cual para reexportar sin perder la
// sesión Android. Autor: Ángel
const fs = require('fs');
const path = require('path');
const AdmZip = require('adm-zip');
const C = require('./crypto');
const store = require('./store');
const { typeOf, isCoverImage, dedupeEntries } = require('./service');
const { normalizeEntry } = require('./msgid');

// Canales a exportar: null = todos; si viene la lista de ids
// marcados en el selector, solo esos, con sus contraseñas y
// ajustes por canal y su histórico. Los desmarcados no viajan.
function selectedChannels(selectedIds) {
  const all = store.get().channels || [];
  if (!Array.isArray(selectedIds)) return all;
  const wanted = new Set(selectedIds.map(String));
  return all.filter(c => wanted.has(String(c.chatId)));
}
function historyEntries(selectedIds) {
  const out = [];
  for (const ch of selectedChannels(selectedIds)) {
    for (const e of store.loadCatalog(ch.chatId).entries || []) {
      out.push({
        key: e.id, localId: e.id, name: e.title, date: e.uploadedAt, uploadedAt: e.uploadedAt,
        deviceId: store.get().deviceId, deviceName: 'mediatel', encrypted: !!e.encrypted,
        topicId: null, size: e.size, mimeType: e.mimeType || null,
        originalMessageId: e.originalMessageId || null, originalFileId: null, originalFileUniqueId: null,
        previewMessageId: e.previewMessageId || null, previewFileId: null,
        remoteName: (e.parts && e.parts[0] && e.parts[0].remoteName) || null,
        chatId: Number(ch.chatId) || ch.chatId, chatTitle: ch.title, thumbFile: null,
        viaClient: e.viaClient !== false, tags: (e.tags || []).join(','), userText: e.userText || '',
        format: e.format || null, streaming: !!e.streaming, parts: e.parts || [],
        partSizeMb: e.chunkMb || 1, artist: e.artist || null, durationSec: e.durationSec || 0,
        favorite: !!e.favorite, positionSec: e.positionSec || 0, lastPlayedAt: e.lastPlayedAt || '', playlists: e.playlists || [],
        groupId: e.groupId || null, groupTitle: e.groupTitle || null,
        coverSmall: e.coverSmall || null, coverNormal: e.coverNormal || null,
      });
    }
  }
  return out;
}
function collectMeta(selectedIds) {
  const s = store.get();
  const channels = selectedChannels(selectedIds);
  const prefs = { ...(s.rawPrefs || {}) };
  const put = (k, t, v) => { prefs[k] = { t, v }; };
  const first = channels[0];
  put('wd_telegram_target_chat_id', 's', first ? String(first.chatId) : '');
  put('wd_telegram_target_chat_title', 's', first ? first.title : '');
  put('wd_telegram_encrypt', 'b', !!s.encrypt);
  put('wd_device_id', 's', s.deviceId);
  put('mediatel_channels', 's', JSON.stringify(channels.map(c => ({
    chatId: Number(c.chatId) || c.chatId, title: c.title, customName: c.customName || '', typeFilter: c.typeFilter || 'video', maxSync: c.maxSync || 1000,
  }))));
  put('mediatel_chunk_mb', 'i', s.chunkMb || 1);
  put('mediatel_capture_sec', 'i', s.captureSec ?? 30);
  put('mediatel_webdav_url', 's', s.webdavUrl || '');
  put('mediatel_webdav_user', 's', s.webdavUser || '');
  const secure = {};
  for (const [k, v] of Object.entries(s.rawSecure || {})) {
    if (v && !k.startsWith('mediatel_channel_password_') && !k.startsWith('mediatel_channel_access_')) secure[k] = v;
  }
  for (const c of channels) if (c.password) secure[`mediatel_channel_password_${c.chatId}`] = c.password;
  // Acceso: viaja solo el verificador PBKDF2, nunca la contraseña.
  for (const c of channels) if (c.accessHash) secure[`mediatel_channel_access_${c.chatId}`] = c.accessHash;
  if (s.botToken) secure.telegram_bot_token = s.botToken;
  if (s.apiId) secure.telegram_api_id = String(s.apiId);
  if (s.apiHash) secure.telegram_api_hash = s.apiHash;
  if (s.phone) secure.telegram_phone = s.phone;
  if (s.generalPassword) secure.encryption_password_secure = s.generalPassword;
  if (s.webdavPassword) secure.mediatel_webdav_password = s.webdavPassword;
  if (s.botChatId) secure.telegram_chat_id = s.botChatId;
  return { app: 'wdFotos', kind: 'full-backup', version: 1, appVersion: 'mediatel-linux-1.0.19', prefs, secure };
}
function exportBytes(password, selectedIds) {
  if (!password) throw new Error('Falta la contraseña para cifrar la copia .mediatel');
  const zip = new AdmZip();
  zip.addFile('meta.json', Buffer.from(JSON.stringify(collectMeta(selectedIds))));
  zip.addFile('wdfotos_telegram.json', Buffer.from(JSON.stringify({
    app: 'wdFotos', kind: 'telegram-history', version: 1, entries: historyEntries(selectedIds),
  })));
  const td = store.tdlibPreservedDir();
  if (fs.existsSync(td)) {
    const walk = (d, rel) => {
      for (const name of fs.readdirSync(d)) {
        const p = path.join(d, name), r = rel ? rel + '/' + name : name;
        if (fs.statSync(p).isDirectory()) walk(p, r);
        else zip.addFile('tdlib/' + r, fs.readFileSync(p));
      }
    };
    walk(td, '');
  }
  return C.encrypt1(zip.toBuffer(), password);
}
function importBytes(data, password) {
  if (!C.isWdf1(data)) throw new Error('El archivo no es una copia cifrada mediatel/.wdfotos (falta la cabecera WDF1)');
  let zipBuf;
  try { zipBuf = C.decrypt1(data, password); }
  catch (e) { throw new Error('Contraseña de la copia incorrecta: no se ha importado nada'); }
  let meta = null, history = null;
  const tdlibFiles = [];
  try {
    const zip = new AdmZip(zipBuf);
    for (const entry of zip.getEntries()) {
      if (entry.isDirectory) continue;
      if (entry.entryName === 'meta.json') meta = JSON.parse(entry.getData().toString('utf8'));
      else if (entry.entryName === 'wdfotos_telegram.json' || entry.entryName === 'mediatel_telegram.json') history = JSON.parse(entry.getData().toString('utf8'));
      else if (entry.entryName.startsWith('tdlib/')) tdlibFiles.push([entry.entryName.slice(6), entry.getData()]);
    }
  } catch (e) { throw new Error('Copia dañada o no reconocida: ' + e.message); }
  if (!meta) throw new Error('Copia no reconocida: falta meta.json');
  if (meta.app !== 'wdFotos' && meta.app !== 'mediatel') throw new Error('Copia no reconocida: no es de wdFotos/ytdltel/mediatel');

  // Conservar tdlib/** tal cual para reexportar (sesión Android).
  if (tdlibFiles.length) {
    const base = store.tdlibPreservedDir();
    fs.rmSync(base, { recursive: true, force: true });
    for (const [rel, bytes] of tdlibFiles) {
      const target = path.join(base, rel);
      if (!target.startsWith(base)) continue;
      fs.mkdirSync(path.dirname(target), { recursive: true });
      fs.writeFileSync(target, bytes);
    }
  }
  const s = store.get();
  const prefs = meta.prefs || {};
  s.rawPrefs = prefs;
  const val = k => (prefs[k] ? prefs[k].v : undefined);
  if (val('wd_telegram_encrypt') !== undefined) s.encrypt = val('wd_telegram_encrypt') !== false;
  if (val('wd_device_id')) s.deviceId = String(val('wd_device_id'));
  if (val('mediatel_chunk_mb') !== undefined) s.chunkMb = Math.min(1900, Math.max(1, Number(val('mediatel_chunk_mb')) || 1));
  if (val('mediatel_capture_sec') !== undefined) s.captureSec = Math.min(3600, Math.max(0, Number(val('mediatel_capture_sec')) || 0));
  if (val('mediatel_webdav_url') !== undefined) s.webdavUrl = String(val('mediatel_webdav_url') || '');
  if (val('mediatel_webdav_user') !== undefined) s.webdavUser = String(val('mediatel_webdav_user') || '');
  let savedChannels = null;
  try {
    const text = val('mediatel_channels');
    if (text) {
      const list = JSON.parse(text).map(o => ({
        chatId: String(o.chatId), title: o.title || '', customName: o.customName || '',
        typeFilter: store.normalizeTypeFilter(o.typeFilter), maxSync: Math.min(100000, Math.max(10, o.maxSync || 1000)), password: '',
      }));
      if (list.length) savedChannels = list;
    }
  } catch (e) {}
  const targetId = val('wd_telegram_target_chat_id');
  if (savedChannels) {
    // Conservar contraseñas por canal que ya hubiera en Linux.
    for (const c of savedChannels) {
      const old = s.channels.find(x => String(x.chatId) === c.chatId);
      if (old && old.password) c.password = old.password;
      if (old && old.accessHash) c.accessHash = old.accessHash;
    }
    s.channels = savedChannels;
  } else if (targetId) {
    const head = { chatId: String(targetId), title: String(val('wd_telegram_target_chat_title') || 'Canal'), customName: '', typeFilter: 'video', password: '' };
    s.channels = [head, ...s.channels.filter(c => String(c.chatId) !== head.chatId)];
  }
  const secure = meta.secure || {};
  s.rawSecure = { ...secure };
  if (secure.telegram_bot_token) s.botToken = secure.telegram_bot_token;
  if (secure.telegram_api_id) s.apiId = String(secure.telegram_api_id);
  if (secure.telegram_api_hash) s.apiHash = secure.telegram_api_hash;
  if (secure.telegram_phone) s.phone = secure.telegram_phone;
  if (secure.encryption_password_secure) s.generalPassword = secure.encryption_password_secure;
  else if (secure.encryption_password) s.generalPassword = secure.encryption_password;
  if (secure.mediatel_webdav_password) s.webdavPassword = secure.mediatel_webdav_password;
  if (secure.telegram_chat_id) s.botChatId = String(secure.telegram_chat_id);
  for (const [k, v] of Object.entries(secure)) {
    if (k.startsWith('mediatel_channel_password_')) {
      const id = k.slice('mediatel_channel_password_'.length);
      const ch = s.channels.find(c => String(c.chatId) === id);
      if (ch) ch.password = v;
    }
    if (k.startsWith('mediatel_channel_access_')) {
      const id = k.slice('mediatel_channel_access_'.length);
      const ch = s.channels.find(c => String(c.chatId) === id);
      if (ch) ch.accessHash = v;
    }
  }
  store.save();

  let entries = 0;
  if (history && Array.isArray(history.entries)) {
    const byChat = new Map();
    for (const o of history.entries) {
      const chatId = o.chatId;
      if (!chatId) continue;
      const entry = {
        id: o.key || o.localId || `hist-${o.originalMessageId}`,
        title: o.name || o.title || '', artist: o.artist || null,
        type: typeOf(o.name || o.title || '', o.mimeType), durationSec: o.durationSec || 0,
        size: o.size || 0, uploadedAt: o.uploadedAt || o.date || '', encrypted: !!o.encrypted,
        chunkMb: o.partSizeMb || 1, mimeType: o.mimeType || null, chatId,
        viaClient: o.viaClient !== false, format: o.format || null, streaming: !!o.streaming,
        originalMessageId: o.originalMessageId || 0, previewMessageId: o.previewMessageId || 0,
        tags: String(o.tags || '').split(',').map(x => x.trim()).filter(Boolean),
        userText: o.userText || '', parts: o.parts || [],
        coverSmall: o.coverSmall || null, coverNormal: o.coverNormal || null,
        favorite: !!o.favorite, positionSec: o.positionSec || 0, lastPlayedAt: o.lastPlayedAt || '', playlists: o.playlists || [],
        groupId: o.groupId || null, groupTitle: o.groupTitle || null,
      };
      if (!byChat.has(String(chatId))) byChat.set(String(chatId), store.loadCatalog(chatId));
      const cat = byChat.get(String(chatId));
      normalizeEntry(entry); // ids TDLib, vengan de Android o de Linux heredado
      // Imagen heredada «other» con título .jpg y trozo .bin:
      // queda como imagen para abrir grupo en Multimedia.
      if (isCoverImage(entry)) entry.type = 'image';
      const ix = (cat.entries || []).findIndex(e => e.id === entry.id);
      if (ix >= 0) {
        if (!entry.coverSmall) entry.coverSmall = cat.entries[ix].coverSmall;
        if (!entry.coverNormal) entry.coverNormal = cat.entries[ix].coverNormal;
        cat.entries[ix] = entry;
      } else cat.entries.push(entry);
      entries++;
    }
    for (const [chatId, cat] of byChat) {
    cat.entries = dedupeEntries(cat.entries || []);
    store.saveCatalog(chatId, cat);
  }
  }
  return { channels: s.channels.length, entries, hasTdlibSession: tdlibFiles.length > 0 };
}
// Verificación real de una copia recién exportada: se descifra
// con su contraseña y se comprueba que dentro van exactamente
// los canales marcados (ni uno desmarcado, con sus contraseñas
// por canal solo de los marcados) y su histórico.
function verifyBytes(data, password, selectedIds) {
  if (!C.isWdf1(data)) throw new Error('La copia exportada no tiene cabecera WDF1');
  const zip = new AdmZip(C.decrypt1(data, password));
  const metaEntry = zip.getEntry('meta.json');
  if (!metaEntry) throw new Error('La copia exportada no lleva meta.json');
  const meta = JSON.parse(metaEntry.getData().toString('utf8'));
  const wanted = selectedChannels(selectedIds).map(c => String(c.chatId));
  const inside = JSON.parse(meta.prefs.mediatel_channels.v || '[]')
    .map(c => String(c.chatId));
  if (JSON.stringify(inside) !== JSON.stringify(wanted))
    throw new Error('La copia exportada no lleva los canales marcados');
  for (const k of Object.keys(meta.secure || {})) {
    const m = k.match(/^mediatel_channel_(?:password|access)_(.+)$/);
    if (m && !wanted.includes(m[1]))
      throw new Error('La copia exportada lleva secretos de un canal desmarcado');
  }
  const histEntry = zip.getEntry('wdfotos_telegram.json');
  const entries = histEntry
    ? (JSON.parse(histEntry.getData().toString('utf8')).entries || []) : [];
  if (entries.some(e => !wanted.includes(String(e.chatId))))
    throw new Error('La copia exportada lleva histórico de un canal desmarcado');
  return { channels: inside.length, entries: entries.length };
}
module.exports = { exportBytes, importBytes, collectMeta, verifyBytes, selectedChannels };
