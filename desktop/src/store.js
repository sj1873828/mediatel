'use strict';
// Ajustes y catálogos locales de mediatel Linux. Autor: Ángel
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

let dir = null, safeStorage = null;
const defaults = () => ({
  apiId: '', apiHash: '', phone: '', botToken: '', botChatId: '', session: '',
  encrypt: true, chunkMb: 1, captureSec: 30, generalPassword: '',
  channels: [], webdavUrl: '', webdavUser: '', webdavPassword: '',
  view: 'caratula', sort: 'recent', firstImageCover: false, deviceId: crypto.randomUUID(),
  rawPrefs: {}, rawSecure: {},
});
let settings = defaults();
const SECRET_KEYS = ['apiHash', 'botToken', 'session', 'generalPassword', 'webdavPassword'];

function init(userDataDir, electronSafeStorage) {
  dir = userDataDir; safeStorage = electronSafeStorage;
  fs.mkdirSync(dir, { recursive: true });
  const f = path.join(dir, 'settings.json');
  if (fs.existsSync(f)) {
    try {
      const raw = JSON.parse(fs.readFileSync(f, 'utf8'));
      settings = Object.assign(defaults(), raw);
      for (const k of SECRET_KEYS) settings[k] = unprotect(raw['sec_' + k] || '');
      settings.channels = (raw.channels || []).map(c => ({ ...c, password: unprotect(c.sec_password || '') }));
      settings.rawSecure = {};
      for (const [k, v] of Object.entries(raw.rawSecure || {})) settings.rawSecure[k] = unprotect(v);
    } catch (e) { settings = defaults(); }
  }
  return settings;
}
function protect(v) {
  if (!v) return '';
  if (safeStorage && safeStorage.isEncryptionAvailable()) return 'enc:' + safeStorage.encryptString(v).toString('base64');
  return 'b64:' + Buffer.from(v, 'utf8').toString('base64');
}
function unprotect(v) {
  if (!v) return '';
  try {
    if (v.startsWith('enc:')) return safeStorage.decryptString(Buffer.from(v.slice(4), 'base64'));
    if (v.startsWith('b64:')) return Buffer.from(v.slice(4), 'base64').toString('utf8');
  } catch (e) { return ''; }
  return '';
}
function save() {
  const raw = { ...settings };
  for (const k of SECRET_KEYS) { raw['sec_' + k] = protect(settings[k]); delete raw[k]; }
  raw.channels = settings.channels.map(c => { const { password, ...rest } = c; return { ...rest, sec_password: protect(password || '') }; });
  raw.rawSecure = {};
  for (const [k, v] of Object.entries(settings.rawSecure || {})) raw.rawSecure[k] = protect(v);
  fs.writeFileSync(path.join(dir, 'settings.json'), JSON.stringify(raw, null, 1), { mode: 0o600 });
}
const get = () => settings;
function update(patch) { Object.assign(settings, patch); save(); return settings; }
function effectivePassword(chatId) {
  const ch = settings.channels.find(c => String(c.chatId) === String(chatId));
  return (ch && ch.password) || settings.generalPassword || '';
}
function catalogFile(chatId) { return path.join(dir, `catalog-${chatId}.json`); }
function loadCatalog(chatId) {
  try { return JSON.parse(fs.readFileSync(catalogFile(chatId), 'utf8')); }
  catch (e) { return { format: 'wdcat', version: 1, revision: 0, updatedAt: '', entries: [], playlists: [] }; }
}
function saveCatalog(chatId, cat) { fs.writeFileSync(catalogFile(chatId), JSON.stringify(cat)); }
function tdlibPreservedDir() { return path.join(dir, 'tdlib-preserved'); }
module.exports = { init, get, update, save, effectivePassword, loadCatalog, saveCatalog, tdlibPreservedDir, dataDir: () => dir };
