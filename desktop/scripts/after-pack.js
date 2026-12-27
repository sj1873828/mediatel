'use strict';
// Tras empaquetar: el ejecutable de Electron pasa a mediatel-bin y
// el lanzador (launcher.sh) queda como mediatel, para que los
// comandos de terminal no inicialicen X11 por SSH. Autor: Ángel
const fs = require('fs');
const path = require('path');

exports.default = async function afterPack(context) {
  if (context.electronPlatformName !== 'linux') return;
  const dir = context.appOutDir;
  const bin = path.join(dir, 'mediatel');
  const real = path.join(dir, 'mediatel-bin');
  if (!fs.existsSync(bin)) throw new Error('afterPack: no existe el ejecutable mediatel');
  fs.renameSync(bin, real);
  fs.copyFileSync(path.join(__dirname, '..', 'launcher.sh'), bin);
  fs.chmodSync(bin, 0o755);
  fs.chmodSync(real, 0o755);
};
