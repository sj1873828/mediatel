'use strict';
// Ajustes y catálogos locales de mediatel Linux. Autor: Ángel
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { normalizeCatalog } = require('./msgid');

let dir = null, safeStorage = null;
const defaults = () => ({
  apiId: '', apiHash: '', phone: '', botToken: '', botChatId: '', session: '',
  encrypt: true, chunkMb: 1, captureSec: 30, generalPassword: '',
  channels: [], webdavUrl: '', webdavUser: '', webdavPassword: '',
  view: 'caratula', sort: 'recent', firstImageCover: false, deviceId: crypto.randomUUID(),
  rawPrefs: {}, rawSecure: {},
});
let settings = defaults();
let secretUnreadable = false;
const SECRET_KEYS = ['apiHash', 'botToken', 'session', 'generalPassword', 'webdavPassword'];

function init(userDataDir, electronSafeStorage, legacyDirs) {
  dir = userDataDir; safeStorage = electronSafeStorage;
  fs.mkdirSync(dir, { recursive: true });
  // Migración: si los datos estaban en otra carpeta (userData de
  // Electron según nombre/versión de la AppImage), se traen aquí
  // para que gráfica y terminal compartan siempre la sesión.
  if (!fs.existsSync(path.join(dir, 'settings.json')) && legacyDirs) {
    for (const legacy of legacyDirs) {
      try {
        if (!legacy || legacy === dir || !fs.existsSync(path.join(legacy, 'settings.json'))) continue;
        for (const name of fs.readdirSync(legacy)) {
          if (name === 'settings.json' || /^catalog-.*\.json$/.test(name)) {
            fs.copyFileSync(path.join(legacy, name), path.join(dir, name));
          }
        }
        const td = path.join(legacy, 'tdlib-preserved');
        if (fs.existsSync(td)) fs.cpSync(td, path.join(dir, 'tdlib-preserved'), { recursive: true });
        break;
      } catch (e) {}
    }
  }
  const f = path.join(dir, 'settings.json');
  if (fs.existsSync(f)) {
    try {
      const raw = JSON.parse(fs.readFileSync(f, 'utf8'));
      settings = Object.assign(defaults(), raw);
      for (const k of SECRET_KEYS) settings[k] = unprotect(raw['sec_' + k] || '');
      settings.channels = (raw.channels || []).map(c => ({ ...c, password: unprotect(c.sec_password || ''), accessHash: unprotect(c.sec_access || '') })); delete settings.channels.forEach(c => delete c.sec_access);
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
  } catch (e) { secretUnreadable = true; return ''; }
  if (v.startsWith('enc:')) secretUnreadable = true;
  return '';
}
function save() {
  const raw = { ...settings };
  for (const k of SECRET_KEYS) { raw['sec_' + k] = protect(settings[k]); delete raw[k]; }
  raw.channels = settings.channels.map(c => { const { password, accessHash, accessPassword, accessEnabled, hasAccess, ...rest } = c; return { ...rest, sec_password: protect(password || ''), sec_access: protect(accessHash || '') }; });
  raw.rawSecure = {};
  for (const [k, v] of Object.entries(settings.rawSecure || {})) raw.rawSecure[k] = protect(v);
  fs.writeFileSync(path.join(dir, 'settings.json'), JSON.stringify(raw, null, 1), { mode: 0o600 });
}
const get = () => settings;
// Contraseña de acceso al canal: solo verificador PBKDF2 con sal,
// nunca la contraseña en claro. Independiente de la de cifrado.
function hashAccess(pass) {
  const salt = crypto.randomBytes(16);
  const hash = crypto.pbkdf2Sync(pass, salt, 120000, 32, 'sha256');
  return 'v1:' + salt.toString('base64') + ':' + hash.toString('base64');
}
function checkAccess(chatId, pass) {
  const ch = settings.channels.find(c => String(c.chatId) === String(chatId));
  if (!ch || !ch.accessHash) return true;
  const parts = ch.accessHash.split(':');
  if (parts.length !== 3 || parts[0] !== 'v1') return false;
  const expected = Buffer.from(parts[2], 'base64');
  const got = crypto.pbkdf2Sync(pass || '', Buffer.from(parts[1], 'base64'), 120000, 32, 'sha256');
  return expected.length === got.length && crypto.timingSafeEqual(expected, got);
}
function update(patch) {
  if (patch.channels) {
    patch = { ...patch, channels: patch.channels.map(c => {
      const old = settings.channels.find(x => String(x.chatId) === String(c.chatId));
      const { accessPassword, accessEnabled, hasAccess, ...rest } = c;
      let accessHash = c.accessHash || (old && old.accessHash) || '';
      if (accessEnabled === false) accessHash = '';
      else if (accessPassword) accessHash = hashAccess(accessPassword);
      return { ...rest, accessHash };
    }) };
  }
  Object.assign(settings, patch); save(); return settings;
}
function effectivePassword(chatId) {
  const ch = settings.channels.find(c => String(c.chatId) === String(chatId));
  return (ch && ch.password) || settings.generalPassword || '';
}
function catalogFile(chatId) { return path.join(dir, `catalog-${chatId}.json`); }
function loadCatalog(chatId) {
  try { return normalizeCatalog(JSON.parse(fs.readFileSync(catalogFile(chatId), 'utf8'))); }
  catch (e) { return { format: 'wdcat', version: 1, revision: 0, updatedAt: '', entries: [], playlists: [] }; }
}
function saveCatalog(chatId, cat) { fs.writeFileSync(catalogFile(chatId), JSON.stringify(normalizeCatalog(cat))); }
function tdlibPreservedDir() { return path.join(dir, 'tdlib-preserved'); }
module.exports = { init, get, secretUnreadable: () => secretUnreadable, update, save, effectivePassword, checkAccess, hashAccess, loadCatalog, saveCatalog, tdlibPreservedDir, dataDir: () => dir };
