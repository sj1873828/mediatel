'use strict';
// CLI de mediatel Linux: subir desde terminal sin abrir la interfaz,
// con la misma sesión, ajustes, troceo, cifrado y wdcat que la
// aplicación gráfica. Autor: Ángel
const fs = require('fs');
const path = require('path');
const plainBackup = require('./plain-backup');

const AYUDA = `mediatel — canales de Telegram con wdcat (terminal)

Uso:
  mediatel                              Abre la interfaz gráfica
  mediatel canales                      Lista canales guardados
  mediatel estado                       Sesión, carpeta de datos y canales
  mediatel iniciar-sesion               Inicia sesión en la terminal
  mediatel subir <archivo...> --canal <número|nombre|id>
                                        Sube sin abrir la ventana
  mediatel sincronizar --canal <número|nombre|id>
                                        Cataloga lo que ya hay en el canal
  mediatel actualizar --canal <número|nombre|id>
                                        Relee wdcat.bin y refresca el catálogo local
  mediatel crear-wdcat --canal <número|nombre|id>
                                        Crea wdcat.bin vacío si no existe
  mediatel exportar-backup [ruta.md]    Backup Markdown EN CLARO con canales,
                                        credenciales y contraseñas (pide
                                        confirmación; --confirmo-en-claro
                                        para scripts/cron)
  mediatel ayuda                        Esta ayuda

Si el canal es nuevo y aún no tiene wdcat.bin, no pasa nada: se
crea vacío al entrar, sincronizar o subir, y se va llenando.

Opciones de «subir»:
  --canal <número|nombre|id>  Canal destino (obligatorio si hay varios)
  --troceo-mb <N>             Troceo en MB (por defecto, el de Ajustes)
  --segundo-captura <N>       Segundo de la portada (por defecto 30)
  --sin-cifrar / --cifrar     Fuerza sin cifrar / cifrado
  --clave-acceso <clave>      Si el canal está protegido

Opciones de «iniciar-sesion» (si no están en Ajustes):
  --telefono <+34…>  --api-id <N>  --api-hash <texto>

Variables equivalentes: MEDIATEL_CANAL, MEDIATEL_TROCEO_MB,
MEDIATEL_SEGUNDO_CAPTURA, MEDIATEL_SIN_CIFRAR=1, MEDIATEL_CLAVE_ACCESO,
MEDIATEL_TELEFONO, MEDIATEL_API_ID, MEDIATEL_API_HASH.
Datos en ~/.config/mediatel, los mismos en gráfica y terminal.
Por SSH funciona igual: la terminal no necesita pantalla (DISPLAY).

Ejemplos:
  ./mediatel-linux-1.0.13.AppImage canales
  ./mediatel-linux-1.0.13.AppImage estado
  ./mediatel-linux-1.0.13.AppImage iniciar-sesion
  ./mediatel-linux-1.0.13.AppImage subir pelicula.mp4 --canal 2
  ./mediatel-linux-1.0.13.AppImage subir *.mp4 --canal "Videoclips"
  MEDIATEL_CANAL=2 ./mediatel-linux-1.0.13.AppImage subir video.mp4
  ./mediatel-linux-1.0.13.AppImage sincronizar --canal 1
  ./mediatel-linux-1.0.13.AppImage actualizar --canal 1
  ./mediatel-linux-1.0.13.AppImage exportar-backup ~/mediatel-backup.md

La subida hace lo mismo que la interfaz: preview primero, troceo,
cifrado del canal o general, portada y ficha en wdcat.bin.
Códigos de salida: 0 bien, 1 fallo, 2 uso incorrecto,
3 falta sesión/configuración/canal.
`;

function parseArgs(argv, env) {
  const out = { cmd: null, files: [], canal: env.MEDIATEL_CANAL || '',
    troceoMb: env.MEDIATEL_TROCEO_MB || '', segundoCaptura: env.MEDIATEL_SEGUNDO_CAPTURA || '',
    sinCifrar: env.MEDIATEL_SIN_CIFRAR === '1', cifrar: false,
    claveAcceso: env.MEDIATEL_CLAVE_ACCESO || '', telefono: env.MEDIATEL_TELEFONO || '',
    apiId: env.MEDIATEL_API_ID || '', apiHash: env.MEDIATEL_API_HASH || '', confirmoEnClaro: false, error: '' };
  const args = [...argv];
  if (!args.length) return out;
  const first = args[0];
  if (['ayuda', '--help', '-h', 'help'].includes(first)) { out.cmd = 'ayuda'; return out; }
  if (['version', '--version', '-v'].includes(first)) { out.cmd = 'version'; return out; }
  if (first === 'canales') { out.cmd = 'canales'; return out; }
  if (first === 'estado') { out.cmd = 'estado'; return out; }
  if (!['subir', 'sincronizar', 'actualizar', 'crear-wdcat', 'iniciar-sesion', 'exportar-backup'].includes(first)) {
    out.error = `Comando no conocido: ${first}. Prueba «mediatel ayuda».`; return out; }
  out.cmd = first;
  for (let i = 1; i < args.length; i++) {
    const a = args[i];
    const eq = a.indexOf('=');
    const flag = eq > 0 ? a.slice(0, eq) : a;
    const inline = eq > 0 ? a.slice(eq + 1) : null;
    const value = () => inline !== null ? inline : args[++i];
    if (flag === '--canal') out.canal = value() || '';
    else if (flag === '--troceo-mb') out.troceoMb = value() || '';
    else if (flag === '--segundo-captura') out.segundoCaptura = value() || '';
    else if (flag === '--clave-acceso') out.claveAcceso = value() || '';
    else if (flag === '--telefono') out.telefono = value() || '';
    else if (flag === '--api-id') out.apiId = value() || '';
    else if (flag === '--api-hash') out.apiHash = value() || '';
    else if (a === '--confirmo-en-claro') out.confirmoEnClaro = true;
    else if (a === '--sin-cifrar') out.sinCifrar = true;
    else if (a === '--cifrar') out.cifrar = true;
    else if (a.startsWith('--')) { out.error = `Opción no conocida: ${a}. Prueba «mediatel ayuda».`; return out; }
    else out.files.push(a);
  }
  return out;
}
const visibleName = c => c.customName || c.title || String(c.chatId);
function listChannels(channels, log) {
  if (!channels.length) {
    log('No hay canales guardados. Abre mediatel, importa tu copia mediatel (.mediatel/.wdfotos) o añade canales en Ajustes.');
    return 3;
  }
  channels.forEach((c, i) => {
    const extra = c.customName && c.customName !== c.title ? ` (original: ${c.title})` : '';
    const tipo = { video: 'vídeos', image: 'imágenes', audio: 'audios', other: 'archivos', multimedia: 'multimedia', all: 'todo' }[c.typeFilter] || 'vídeos';
    log(`${i + 1}. ${i === 0 ? '★ ' : ''}${visibleName(c)}${extra} — id ${c.chatId} · ${tipo}${c.hasAccess || c.accessHash ? ' · 🔒 protegido' : ''}`);
  });
  log('Sube con: mediatel subir <archivo> --canal <número|nombre|id>');
  return 0;
}
// Selección de canal: id exacto manda; si no, número de la lista;
// si no, nombre visible u original. Varios con el mismo nombre:
// error con candidatos e id.
function resolveChannel(channels, wanted) {
  if (!channels.length) return { error: 'No hay canales guardados. Abre mediatel, importa tu copia mediatel (.mediatel/.wdfotos) o añade canales en Ajustes.' };
  if (!wanted) {
    if (channels.length === 1) return { channel: channels[0] };
    return { error: 'Hay varios canales guardados: indica cuál con --canal <número|nombre|id> o MEDIATEL_CANAL. Lista con «mediatel canales».' };
  }
  const byId = channels.find(c => String(c.chatId) === String(wanted));
  if (byId) return { channel: byId };
  if (/^\d+$/.test(wanted)) {
    const n = parseInt(wanted, 10);
    if (n >= 1 && n <= channels.length) return { channel: channels[n - 1] };
    return { error: `No hay canal número ${n}: hay ${channels.length}. Lista con «mediatel canales».` };
  }
  const norm = s => String(s || '').trim().toLowerCase();
  const matches = channels.filter(c => norm(visibleName(c)) === norm(wanted) || norm(c.title) === norm(wanted));
  if (matches.length === 1) return { channel: matches[0] };
  if (matches.length > 1) {
    const list = matches.map(c => `  ${channels.indexOf(c) + 1}. ${visibleName(c)} — id ${c.chatId}`).join('\n');
    return { error: `«${wanted}» coincide con varios canales; elige por número o id:\n${list}` };
  }
  return { error: `Canal no encontrado: «${wanted}». Lista con «mediatel canales».` };
}

async function run(argv, deps) {
  const { store, tg, service, cover, log, error, version, env, prompt, isTTY } = deps;
  const opts = parseArgs(argv, env || process.env);
  if (opts.error) { error(opts.error); return 2; }
  if (!opts.cmd) return null; // interfaz gráfica
  if (opts.cmd === 'ayuda') { log(AYUDA); return 0; }
  if (opts.cmd === 'version') { log('mediatel Linux ' + version); return 0; }
  const s = store.get();
  if (opts.cmd === 'canales') return listChannels(s.channels || [], log);
  if (opts.cmd === 'estado') {
    log('mediatel Linux ' + version);
    log('Carpeta de datos: ' + (store.dataDir ? store.dataDir() : '(desconocida)'));
    log('Sesión de Telegram: ' + (s.session ? 'guardada'
      : store.secretUnreadable && store.secretUnreadable()
        ? 'guardada con el llavero anterior y no legible por SSH (abre la gráfica 1.0.7 una vez para migrarla, o «iniciar-sesion»)'
        : 'no guardada'));
    log('api_id/api_hash: ' + (s.apiId && s.apiHash ? 'guardados' : 'faltan'));
    log('Canales guardados: ' + (s.channels || []).length);
    if (!s.session) log('Inicia sesión sin abrir la ventana con: mediatel iniciar-sesion');
    return s.session ? 0 : 3;
  }
  const ask = prompt || (async q => {
    const readline = require('readline');
    const rl = readline.createInterface({ input: process.stdin, output: process.stderr });
    const answer = await new Promise(r => rl.question(q, r));
    rl.close(); return answer.trim();
  });
  async function loginInteractive() {
    const patch = {};
    if (opts.apiId) patch.apiId = opts.apiId;
    if (opts.apiHash) patch.apiHash = opts.apiHash;
    if (opts.telefono) patch.phone = opts.telefono;
    if (Object.keys(patch).length && store.update) store.update(patch);
    const cur = store.get();
    if (!cur.apiId || !cur.apiHash || !cur.phone) {
      error('Faltan api_id, api_hash o teléfono. Pásalos así: mediatel iniciar-sesion --telefono +34… --api-id N --api-hash TEXTO');
      error('O impórtalos antes desde Ajustes con tu copia mediatel (.mediatel/.wdfotos).');
      return 3;
    }
    log('Iniciando sesión: Telegram te enviará un código.');
    try {
      await tg.login(kind => {
        (async () => {
          const v = await ask(kind === 'code' ? 'Código de Telegram: ' : 'Contraseña 2FA: ');
          if (kind === 'code') tg.submitCode(v); else tg.submitPassword(v);
        })().catch(e => error(e.message));
      });
    } catch (e) { error('No se pudo iniciar sesión: ' + e.message); return 1; }
    log('Sesión guardada en ' + (store.dataDir ? store.dataDir() : 'la carpeta de datos') +
      ': la gráfica y la terminal la comparten.');
    return 0;
  }
  if (opts.cmd === 'exportar-backup') {
    if (opts.files.length > 1) { error('Uso: mediatel exportar-backup [ruta.md] [--confirmo-en-claro]'); return 2; }
    const target = opts.files[0] || plainBackup.fileName();
    if (fs.existsSync(target)) { error('Ya existe ' + target + ': no lo piso. Elige otra ruta.'); return 1; }
    if (!opts.confirmoEnClaro) {
      const tty = isTTY !== undefined ? isTTY : !!(process.stdin && process.stdin.isTTY);
      if (!tty) {
        error('⚠️ El backup va EN CLARO con credenciales y contraseñas.');
        error('Si de verdad lo quieres, repite con --confirmo-en-claro.');
        return 2;
      }
      error('⚠️ Se generará un Markdown EN CLARO con canales, credenciales de Telegram,');
      error('la sesión y las contraseñas guardadas. No se sube a ningún servidor.');
      const answer = await ask('Escribe SI para generarlo en ' + target + ': ');
      if (answer !== 'SI') { error('Cancelado: no se ha generado nada.'); return 1; }
    }
    try {
      fs.writeFileSync(target, plainBackup.markdown(s, new Date(), version), { mode: 0o600, flag: 'wx' });
      try { fs.chmodSync(target, 0o600); } catch (e) {}
    } catch (e) { error('No se pudo guardar el backup: ' + e.message); return 1; }
    log('✓ Backup Markdown en claro guardado en ' + target + ' (permisos 600).');
    log('Contiene secretos: guárdalo en un sitio seguro y no lo compartas.');
    return 0;
  }
  if (opts.cmd === 'iniciar-sesion') return loginInteractive();
  // subir / sincronizar
  if (opts.cmd === 'subir') {
    if (!opts.files.length) { error('Falta el archivo: mediatel subir <archivo...> --canal <número|nombre|id>'); return 2; }
    for (const f of opts.files) {
      if (!fs.existsSync(f) || !fs.statSync(f).isFile()) { error(`No existe el archivo: ${f}\nSolución: revisa la ruta o entra en la carpeta del archivo.`); return 2; }
    }
  }
  const resolved = resolveChannel(s.channels || [], opts.canal);
  if (resolved.error) { error(resolved.error); return 3; }
  const channel = resolved.channel;
  if ((channel.accessHash || channel.hasAccess) && !store.checkAccess(channel.chatId, opts.claveAcceso)) {
    error(`El canal «${visibleName(channel)}» está protegido.\nSolución: añade --clave-acceso <clave> o MEDIATEL_CLAVE_ACCESO.`);
    return 3;
  }
  if (!s.apiId || !s.apiHash || !s.session) {
    const tty = isTTY !== undefined ? isTTY : !!(process.stdin && process.stdin.isTTY);
    if (tty && (s.apiId || opts.apiId) && (s.apiHash || opts.apiHash) && (s.phone || opts.telefono)) {
      log('No hay sesión guardada todavía: iniciamos sesión aquí mismo.');
      const code = await loginInteractive();
      if (code !== 0) return code;
    } else {
      error(store.secretUnreadable && store.secretUnreadable()
        ? 'La sesión está guardada con el llavero anterior y por SSH no se puede leer. Solución: abre la gráfica de mediatel 1.0.7 una vez (migra la sesión) o ejecuta «iniciar-sesion» aquí.'
        : 'Falta la sesión de Telegram en ' + (store.dataDir ? store.dataDir() : 'la carpeta de datos') + '.');
      error('Solución: ./mediatel-linux-' + version + '.AppImage iniciar-sesion');
      error('(La sesión de Linux es propia: importar la copia mediatel trae cuenta y canales, pero el código se pide una vez.)');
      return 3;
    }
  }
  const troceoMb = opts.troceoMb ? parseInt(opts.troceoMb, 10) : null;
  if (opts.troceoMb && !(troceoMb >= 1 && troceoMb <= 1900)) { error('--troceo-mb debe ser un número entre 1 y 1900'); return 2; }
  const segundo = opts.segundoCaptura ? parseInt(opts.segundoCaptura, 10) : (s.captureSec ?? 30);
  if (opts.segundoCaptura && !(segundo >= 0 && segundo <= 3600)) { error('--segundo-captura debe ser un número entre 0 y 3600'); return 2; }
  const encrypt = opts.cifrar ? true : opts.sinCifrar ? false : !!s.encrypt;
  log(`Canal: ${visibleName(channel)} (id ${channel.chatId}) · ${encrypt ? 'cifrado' : 'sin cifrar'} · troceo ${troceoMb || s.chunkMb || 1} MB`);
  try {
    if (!await tg.connect()) {
      error('La sesión guardada no está autorizada.\nSolución: mediatel iniciar-sesion');
      return 3;
    }
  } catch (e) { error('No se pudo conectar con Telegram: ' + e.message + '\nSolución: revisa la conexión y repite el comando.'); return 1; }
  if (opts.cmd === 'crear-wdcat') {
    try { const r = await service.createWdcatIfMissing(channel.chatId); log(r.message); return 0; }
    catch (e) { error('Error creando wdcat: ' + e.message); return 1; }
  }
  if (opts.cmd === 'actualizar') {
    try { const r = await service.refreshChannel(channel.chatId); log(r.message); return 0; }
    catch (e) { error(e.message); return 1; }
  }
  const loaded = await service.loadChannel(channel.chatId, { create: true });
  const catalog = loaded.catalog;
  if (loaded.created) log('Canal nuevo: wdcat.bin creado vacío; se irá llenando.');
  else if (loaded.info) log(loaded.info);
  if (loaded.error) log('Aviso: ' + loaded.error);
  if (opts.cmd === 'sincronizar') {
    try {
      const n = await service.syncOpen(channel.chatId, catalog, !!s.firstImageCover, t => log(t));
      log(`Sincronizado «${visibleName(channel)}»: ${n} archivo(s) nuevos en wdcat (${(catalog.entries || []).length} en total).`);
      return 0;
    } catch (e) { error('Error sincronizando: ' + e.message); return 1; }
  }
  let failures = 0;
  for (let fi = 0; fi < opts.files.length; fi++) {
    const file = opts.files[fi];
    const name = path.basename(file);
    const sizeMb = (fs.statSync(file).size / 1048576).toFixed(1);
    log(`[${fi + 1}/${opts.files.length}] ${name} (${sizeMb} MB)`);
    if ((catalog.entries || []).some(e => e.title === name)) log(`Aviso: ya hay un archivo llamado «${name}» en este canal; se sube igualmente.`);
    try {
      const type = service.typeOf(name, null);
      const { coverB64, durationSec, aviso } = await cover.coverAndDuration(file, segundo, type);
      if (aviso) log(`${name}: ${aviso}`);
      const tty = isTTY !== undefined ? isTTY : !!(process.stdout && process.stdout.isTTY);
      let lastBarAt = 0, lastBarPct = -1, lastBarPart = -1;
      const bar = (p) => {
        const now = Date.now();
        if (tty) { if (p.percent < 100 && now - lastBarAt < 200) return; }
        else if (p.percent < 100 && p.part === lastBarPart && p.percent - lastBarPct < 5 && now - lastBarAt < 5000) return;
        lastBarAt = now; lastBarPct = p.percent; lastBarPart = p.part;
        const width = 28;
        const filled = Math.round(width * p.percent / 100);
        const speed = p.speedBps >= 1048576 ? ` ${(p.speedBps / 1048576).toFixed(1)} MB/s`
          : p.speedBps ? ` ${Math.max(1, Math.round(p.speedBps / 1024))} KB/s` : '';
        const eta = p.etaSec === null || p.etaSec === undefined ? ''
          : p.etaSec >= 60 ? ` quedan ~${Math.floor(p.etaSec / 60)}m ${p.etaSec % 60}s` : ` quedan ~${p.etaSec}s`;
        const line = `  [${'█'.repeat(filled)}${'░'.repeat(width - filled)}] ${p.percent} %` +
          ` trozo ${Math.min(p.part + (p.percent < 100 ? 1 : 0), p.parts)}/${p.parts}${speed}${eta}`;
        if (tty && process.stdout.write) {
          process.stdout.write('\r' + line.padEnd(90) + (p.percent >= 100 ? '\n' : ''));
        } else log(line);
      };
      const entry = await service.upload(channel.chatId, catalog, file, coverB64, durationSec,
        t => { if (t && typeof t === 'object' && t.kind === 'upload') bar(t); else log('  ' + t); },
        { encrypt, chunkMb: troceoMb || undefined });
      log(`✓ Subido ${name} a «${visibleName(channel)}»: ${entry.parts.length} trozo(s), ficha en wdcat.bin.`);
    } catch (e) {
      failures++;
      error(`✗ Error subiendo ${name}: ${e.message}`);
    }
  }
  if (opts.files.length > 1) log(`Terminado: ${opts.files.length - failures} de ${opts.files.length} subidos.`);
  return failures ? 1 : 0;
}
const isCli = argv => {
  const first = argv.find(a => !a.startsWith('--ozone') && !a.startsWith('--no-sandbox'));
  return !!first && ['subir', 'canales', 'estado', 'iniciar-sesion', 'sincronizar', 'actualizar', 'crear-wdcat', 'exportar-backup', 'ayuda', '--help', '-h', 'help', 'version', '--version', '-v'].includes(first);
};
module.exports = { AYUDA, parseArgs, resolveChannel, listChannels, run, isCli, visibleName };
