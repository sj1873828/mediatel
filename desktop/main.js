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
const plainBackup = require('./src/plain-backup');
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
// Diagnóstico de reproducción: último códec, errores y rangos, para
// que el usuario pueda copiarlo y pasarlo si algo sigue fallando.
const diag = { lastCodec: null, lastEntry: null, lastServerError: '', lastExternal: '', requests: [] };
function diagLog(line) {
  diag.requests.push(new Date().toISOString() + ' ' + line);
  if (diag.requests.length > 40) diag.requests.shift();
}
function findPlayers() {
  const dirs = (process.env.PATH || '').split(':').filter(Boolean);
  return ['mpv', 'vlc', 'celluloid', 'totem', 'ffplay'].filter(name =>
    dirs.some(d => { try { fs.accessSync(path.join(d, name), fs.constants.X_OK); return true; } catch (e) { return false; } }));
}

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
      diagLog(`${req.method} ${kind} rango=${req.headers.range || '-'} `);
      const st = streams.get(token);
      if (kind !== 'stream' || !st) { res.writeHead(404); return res.end(); }
      const total = st.entry.size || (st.entry.parts || []).reduce((a, p) => a + (p.size || 0), 0);
      return serveRange(req, res, total, mimeOf(st.entry),
        (off, len, signal) => service.readEntryRange(st.chatId, st.entry, off, len, signal));
    } catch (e) {
      diag.lastServerError = e.message || String(e); diagLog('ERROR servidor: ' + diag.lastServerError);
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
  loadChannel: async (chatId, create, localOnly) => service.loadChannel(chatId, { create: create !== false, localOnly: !!localOnly }),
  refreshChannel: async chatId => service.refreshChannel(chatId),
  pushCatalog: async (chatId, cat) => service.pushCatalog(chatId, cat),
  createWdcat: async chatId => service.createWdcatIfMissing(chatId),
  saveCatalogLocal: async (chatId, cat) => { store.saveCatalog(chatId, cat); return true; },
  syncOpen: async (chatId, cat, firstImageCover) => service.syncOpen(chatId, cat, firstImageCover, progress),
  findDead: async (chatId, cat) => service.findDead(chatId, cat, progress),
  deleteDead: async (chatId, cat, ids) => service.deleteDead(chatId, cat, ids),
  deleteEntries: async (chatId, cat, ids) => service.deleteEntries(chatId, cat, ids),
  fetchPreview: async (chatId, entry) => { const ok = await service.fetchPreview(chatId, entry); return { ok, entry }; },
  completeCovers: async (chatId, cat) => {
    let done = 0;
    const missing = cat.entries.filter(e => !e.coverSmall && !e.coverNormal);
    for (let i = 0; i < missing.length; i++) {
      if (await service.fetchPreview(chatId, missing[i])) done++;
      if (i % 12 === 11 || i === missing.length - 1)
        progress(`Cargando portadas… ${i + 1} de ${missing.length}`);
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
      info = await codec.sniffEntry((off, len) => service.readEntryRange(chatId, entry, off, len), entry);
    } catch (e) { info = { ...info, error: e.message || String(e) }; }
    diag.lastCodec = info; diag.lastEntry = { title: entry.title, type: entry.type, size: entry.size, encrypted: !!entry.encrypted };
    diagLog(`streamUrl ${entry.title} codec=${info.video || '?'}+${info.audio || '?'} playable=${info.playable}${info.error ? ' error=' + info.error : ''}`);
    return { url, ...info, players: findPlayers() };
  },
  externalPlayer: async (chatId, entry) => {
    const token = crypto.randomUUID();
    streams.set(token, { chatId, entry });
    const url = `http://127.0.0.1:${serverPort}/stream/${token}`;
    const found = findPlayers();
    for (const player of found) {
      const ok = await new Promise(resolve => {
        const p = spawn(player, [url], { detached: true, stdio: 'ignore' });
        p.on('error', () => resolve(false));
        p.on('spawn', () => { p.unref(); resolve(true); });
      });
      if (ok) { diag.lastExternal = player; diagLog('externo abierto: ' + player); return player; }
    }
    diag.lastExternal = 'ninguno encontrado';
    throw new Error('No hay reproductor externo instalado. En Arch instala mpv con: sudo pacman -S mpv');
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
    const r = await dialog.showOpenDialog(win, { properties: ['openFile'], filters: [{ name: 'Copia mediatel', extensions: ['mediatel', 'wdfotos'] }, { name: 'Todos', extensions: ['*'] }] });
    return r.canceled ? null : r.filePaths[0];
  },
  importBackup: async (filePath, password) => backup.importBytes(fs.readFileSync(filePath), password),
  exportBackup: async (password, selectedIds) => {
    // Contraseña vacía = la general de cifrado, como en Android;
    // antes no hacía nada en silencio y parecía que no exportaba.
    const pass = password || store.get().generalPassword;
    if (!pass) throw new Error('Escribe una contraseña para la copia o guarda primero ' +
      'la contraseña de cifrado general en Ajustes.');
    const r = await dialog.showSaveDialog(win, {
      defaultPath: path.join(app.getPath('downloads'), 'mediatel.mediatel'),
      filters: [{ name: 'Copia mediatel', extensions: ['mediatel'] }, { name: 'Todos', extensions: ['*'] }],
    });
    if (r.canceled || !r.filePath) return null;
    const bytes = backup.exportBytes(pass, selectedIds);
    // Verificar antes y después de escribir: descifrar la copia
    // y comprobar los canales marcados, y que el archivo en
    // disco es exactamente esa copia.
    const check = backup.verifyBytes(bytes, pass, selectedIds);
    fs.writeFileSync(r.filePath, bytes);
    const written = fs.readFileSync(r.filePath);
    if (written.length !== bytes.length || !written.equals(bytes))
      throw new Error('La copia no quedó bien escrita en ' + r.filePath);
    return { path: r.filePath, bytes: written.length, channels: check.channels, entries: check.entries };
  },
  exportPlainBackup: async () => {
    const r = await dialog.showSaveDialog(win, {
      defaultPath: path.join(app.getPath('downloads'), plainBackup.fileName()),
      filters: [{ name: 'Markdown', extensions: ['md'] }],
    });
    if (r.canceled) return null;
    fs.writeFileSync(r.filePath, plainBackup.markdown(store.get(), new Date(), app.getVersion()), { mode: 0o600 });
    try { fs.chmodSync(r.filePath, 0o600); } catch (e) {}
    return r.filePath;
  },
  diagnostics: async () => ({
    version: app.getVersion(), platform: process.platform, arch: process.arch,
    session: tg.state(), players: findPlayers(), serverPort,
    lastEntry: diag.lastEntry, lastCodec: diag.lastCodec,
    lastServerError: diag.lastServerError, lastExternal: diag.lastExternal,
    requests: diag.requests.slice(-25),
  }),
  openExternal: async url => { await shell.openExternal(url); return true; },
};
app.whenReady().then(async () => {
  // Directorio de datos fijo, igual en gráfica y terminal lance
  // desde donde se lance la AppImage: ~/.config/mediatel (o
  // $XDG_CONFIG_HOME/mediatel). Antes era el userData de Electron,
  // que puede variar con el nombre de la AppImage, y la terminal
  // no encontraba la sesión guardada por la gráfica.
  const configHome = process.env.XDG_CONFIG_HOME || path.join(app.getPath('home'), '.config');
  const dataDir = process.env.MEDIATEL_DATOS || path.join(configHome, 'mediatel');
  const legacyDirs = [app.getPath('userData'),
    path.join(configHome, 'Mediatel'), path.join(configHome, 'com.sj1873828.mediatel')];
  store.init(dataDir, safeStorage, legacyDirs);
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
  if (!process.env.DISPLAY && !process.env.WAYLAND_DISPLAY) {
    console.error('mediatel: no hay pantalla gráfica (DISPLAY vacío, p. ej. por SSH).');
    console.error('Usa los comandos de terminal: estado, canales, subir, ayuda.');
    app.exit(3); return;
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
