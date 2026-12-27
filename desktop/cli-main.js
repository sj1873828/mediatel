'use strict';
// Entrada de terminal de mediatel Linux: proceso Node puro, sin
// Electron ni servidor gráfico, para que funcione por SSH.
// El lanzador de la AppImage la ejecuta con ELECTRON_RUN_AS_NODE=1.
// Autor: Ángel
const os = require('os');
const path = require('path');
const store = require('./src/store');
const tg = require('./src/telegram');
const service = require('./src/service');
const cover = require('./src/cover');
const cli = require('./src/cli');
const pkg = require('./package.json');

async function main() {
  const configHome = process.env.XDG_CONFIG_HOME || path.join(os.homedir(), '.config');
  const dataDir = process.env.MEDIATEL_DATOS || path.join(configHome, 'mediatel');
  const legacyDirs = [path.join(configHome, 'Mediatel'),
    path.join(configHome, 'com.sj1873828.mediatel')];
  // Sin safeStorage: los secretos se guardan igual que en la
  // gráfica (archivo 0600), para compartir sesión por SSH.
  store.init(dataDir, null, legacyDirs);
  let code = 1;
  try {
    code = await cli.run(process.argv.slice(2), { store, tg, service, cover,
      log: t => console.log(t), error: t => console.error(t),
      version: pkg.version, env: process.env });
  } catch (e) { console.error('Error: ' + (e.message || e)); }
  process.exit(code === null ? 0 : code);
}
main();
