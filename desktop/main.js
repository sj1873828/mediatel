'use strict';
// mediatel Linux (Electron). Autor: Ángel
const { app, BrowserWindow, ipcMain, dialog, safeStorage, shell } = require('electron');
const path = require('path');
const fs = require('fs');
const http = require('http');
const crypto = require('crypto');
const store = require('./src/store');
const tg = require('./src/telegram');
const service = require('./src/service');
const backup = require('./src/backup');
const cli = require('./src/cli');
const cover = require('./src/cover');
const { serveRange } = require('./src/stream-server');
const codec = require('./src/codec');
const { spawn } = require('child_process');

// Modo terminal: «subir», «canales», «ayuda» sin abrir ventana.
let cliArgs = process.argv.slice(app.isPackaged ? 1 : 2);
if (!app.isPackaged && cliArgs.length && (cliArgs[0] === '.' || cliArgs[0].endsWith('.js'))) cliArgs = cliArgs.slice(1);
cliArgs = cliArgs.filter(a => a !== '--no-sandbox');
const cliMode = cli.isCli(cliArgs);
if (cliMode) {
  app.disableHardwareAcceleration();
  app.commandLine.appendSwitch('disable-gpu');
  // Sin servidor gráfico también funciona: la CLI no abre ventana.
  if (!process.env.DISPLAY && !process.env.WAYLAND_DISPLAY) {
    app.commandLine.appendSwitch('ozone-platform', 'headless');
  }
}

let win = null;
const streams = new Map(); // token -> {chatId, entry}
const localFiles = new Map(); // token -> ruta (captura de portada)
let serverPort = 0;

function mimeOf(entry) {
  if (entry.mimeType && entry.mimeType !== 'application/octet-stream') return entry.mimeType;
  const ext = (entry.title.split('.').pop() || '').toLowerCase();
  return { mp4: 'video/mp4', webm: 'video/webm', mkv: 'video/x-matroska', mov: 'video/quicktime',
    mp3: 'audio/mpeg', flac: 'audio/flac', ogg: 'audio/ogg', opus: 'audio/opus', m4a: 'audio/mp4',
    jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', webp: 'image/webp', gif: 'image/gif' }[ext] || 'application/octet-stream';
}
function startServer() {
  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url, 'http://127.0.0.1');
      const [, kind, token] = url.pathname.split('/');
      if (kind === 'local' && localFiles.has(token)) {
        const file = localFiles.get(token);
        const size = fs.statSync(file).size;
        return serveRange(req, res, size, 'application/octet-stream',
          (off, len) => { const fd = fs.openSync(file, 'r'); const b = Buffer.alloc(len);
            fs.readSync(fd, b, 0, len, off); fs.closeSync(fd); return Promise.resolve(b); });
      }
      const st = streams.get(token);
      if (kind !== 'stream' || !st) { res.writeHead(404); return res.end(); }
      const total = st.entry.size || (st.entry.parts || []).reduce((a, p) => a + (p.size || 0), 0);
      return serveRange(req, res, total, mimeOf(st.entry),
        (off, len, signal) => service.readEntryRange(st.chatId, st.entry, off, len, signal));
    } catch (e) {
      if (win) win.webContents.send('progress', 'Error reproduciendo: ' + (e.message || e));
      try { if (!res.headersSent) res.writeHead(500); res.end(String(e.message || e)); } catch (x) {}
    }
  });
  return new Promise(resolve => server.listen(0, '127.0.0.1', () => { serverPort = server.address().port; resolve(serverPort); }));
}
function progress(text) { if (win) win.webContents.send('progress', text); }
function publicSettings() {
  const s = store.get();
  // El verificador de acceso nunca sale al renderer: solo si hay.
  const channels = s.channels.map(c => { const { accessHash, ...rest } = c;
    return { ...rest, hasAccess: !!accessHash }; });
  return { ...s, channels, rawPrefs: undefined, rawSecure: undefined, session: s.session ? 'guardada' : '' };
}
const handlers = {
  settings: async () => publicSettings(),
  saveSettings: async patch => { store.update(patch); return publicSettings(); },
  tgState: async () => tg.state(),
  tgConnect: async () => { const ok = await tg.connect(); return { ok, ...tg.state() }; },
  tgLogin: async () => {
    const p = tg.login(kind => { if (win) win.webContents.send('auth-prompt', kind); });
    p.catch(() => {});
    return { started: true };
  },
  tgSubmitCode: async code => { tg.submitCode(code); return true; },
  tgSubmitPassword: async p => { tg.submitPassword(p); return true; },
  tgLogout: async () => { await tg.logout(); return true; },
  listChats: async limit => tg.listChats(limit || 200),
  checkAccess: async (chatId, pass) => store.checkAccess(chatId, pass),
  loadChannel: async chatId => service.loadChannel(chatId),
  pushCatalog: async (chatId, cat) => service.pushCatalog(chatId, cat),
  saveCatalogLocal: async (chatId, cat) => { store.saveCatalog(chatId, cat); return true; },
  syncOpen: async (chatId, cat, firstImageCover) => service.syncOpen(chatId, cat, firstImageCover, progress),
  deleteEntries: async (chatId, cat, ids) => service.deleteEntries(chatId, cat, ids),
  fetchPreview: async (chatId, entry) => { const ok = await service.fetchPreview(chatId, entry); return { ok, entry }; },
  completeCovers: async (chatId, cat) => {
    let done = 0;
    for (const e of cat.entries) {
      if (!e.coverSmall && !e.coverNormal) { progress(`Completando portadas: ${e.title}`); if (await service.fetchPreview(chatId, e)) done++; }
    }
    if (done) await service.pushCatalog(chatId, cat);
    return { done, catalog: cat };
  },
  webdavRestore: async chatId => service.webdavRestore(chatId),
  pickFiles: async () => {
    const r = await dialog.showOpenDialog(win, { properties: ['openFile', 'multiSelections'] });
    return r.canceled ? [] : r.filePaths;
  },
  localFileUrl: async filePath => {
    const token = crypto.randomUUID();
    localFiles.set(token, filePath);
    return `http://127.0.0.1:${serverPort}/local/${token}`;
  },
  upload: async (chatId, cat, filePath, coverB64, durationSec) =>
    service.upload(chatId, cat, filePath, coverB64, durationSec, progress),
  streamUrl: async (chatId, entry) => {
    const token = crypto.randomUUID();
    streams.set(token, { chatId, entry });
    const url = `http://127.0.0.1:${serverPort}/stream/${token}`;
    // Códec real desde la cabecera ya descifrada: si es HEVC u otro
    // que Chromium no reproduce, la interfaz avisa y ofrece el
    // reproductor externo en vez de un play que no hace nada.
    let info = { video: null, audio: null, playable: null };
    try {
      const head = await service.readEntryRange(chatId, entry, 0, Math.min(1024 * 1024, entry.size || 1024 * 1024));
      info = codec.sniff(head, entry);
    } catch (e) { info = { ...info, error: e.message || String(e) }; }
    return { url, ...info };
  },
  externalPlayer: async (chatId, entry) => {
    const token = crypto.randomUUID();
    streams.set(token, { chatId, entry });
    const url = `http://127.0.0.1:${serverPort}/stream/${token}`;
    for (const player of ['mpv', 'vlc', 'celluloid', 'totem', 'ffplay']) {
      const ok = await new Promise(resolve => {
        const p = spawn(player, [url], { detached: true, stdio: 'ignore' });
        p.on('error', () => resolve(false));
        p.on('spawn', () => { p.unref(); resolve(true); });
      });
      if (ok) return player;
    }
    throw new Error('No se encontró mpv, VLC ni otro reproductor externo en el sistema');
  },
  downloadEntry: async (chatId, entry) => {
    const r = await dialog.showOpenDialog(win, { properties: ['openDirectory'], defaultPath: app.getPath('downloads') });
    if (r.canceled) return null;
    return service.downloadEntry(chatId, entry, r.filePaths[0], progress);
  },
  downloadGroup: async (chatId, cat, groupId) => {
    const r = await dialog.showOpenDialog(win, { properties: ['openDirectory'], defaultPath: app.getPath('downloads') });
    if (r.canceled) return null;
    return service.downloadGroup(chatId, cat, groupId, r.filePaths[0], progress);
  },
  pickBackup: async () => {
    const r = await dialog.showOpenDialog(win, { properties: ['openFile'], filters: [{ name: 'Copia cifrada', extensions: ['wdfotos'] }, { name: 'Todos', extensions: ['*'] }] });
    return r.canceled ? null : r.filePaths[0];
  },
  importBackup: async (filePath, password) => backup.importBytes(fs.readFileSync(filePath), password),
  exportBackup: async password => {
    const r = await dialog.showSaveDialog(win, { defaultPath: path.join(app.getPath('downloads'), 'mediatel.wdfotos') });
    if (r.canceled) return null;
    fs.writeFileSync(r.filePath, backup.exportBytes(password));
    return r.filePath;
  },
  openExternal: async url => { await shell.openExternal(url); return true; },
};
app.whenReady().then(async () => {
  store.init(process.env.MEDIATEL_DATOS || app.getPath('userData'), safeStorage);
  if (cliMode) {
    let code = 1;
    try {
      code = await cli.run(cliArgs, { store, tg, service, cover,
        log: t => console.log(t), error: t => console.error(t),
        version: app.getVersion(), env: process.env });
    } catch (e) { console.error('Error: ' + (e.message || e)); }
    app.exit(code === null ? 0 : code);
    return;
  }
  await startServer();
  for (const [name, fn] of Object.entries(handlers)) {
    ipcMain.handle(name, async (_e, ...args) => {
      try { return { ok: true, data: await fn(...args) }; }
      catch (e) { return { ok: false, error: e.message || String(e) }; }
    });
  }
  win = new BrowserWindow({
    width: 1280, height: 800, backgroundColor: '#0d1117', title: 'mediatel',
    icon: path.join(__dirname, 'build', 'icon.png'),
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, nodeIntegration: false },
  });
  win.setMenuBarVisibility(false);
  win.loadFile(path.join(__dirname, 'renderer', 'index.html'));
  // Conectar solo si ya hay sesión guardada; sin telemetría ni
  // comprobación de actualizaciones: solo Telegram del usuario.
  if (store.get().session && store.get().apiId) tg.connect().catch(() => {});
});
app.on('window-all-closed', () => app.quit());
