'use strict';
// CLI de mediatel Linux: subir desde terminal sin abrir la interfaz,
// con la misma sesión, ajustes, troceo, cifrado y wdcat que la
// aplicación gráfica. Autor: Ángel
const fs = require('fs');
const path = require('path');

const AYUDA = `mediatel — galería de canales de Telegram con wdcat

Uso:
  mediatel                         Abre la interfaz gráfica
  mediatel canales                 Lista los canales guardados (número, nombre, id)
  mediatel subir <archivo...> --canal <número|nombre|id>
                                   Sube archivos al canal sin abrir la ventana
  mediatel ayuda                   Esta ayuda

Opciones de «subir»:
  --canal <número|nombre|id>  Canal destino. Obligatorio si hay varios
                              canales guardados; si solo hay uno, puede
                              omitirse. Acepta el número de «mediatel
                              canales», el nombre visible, el nombre
                              original o el id.
  --troceo-mb <N>             Tamaño de troceo en MB (por defecto, el de Ajustes)
  --segundo-captura <N>       Segundo del fotograma de portada (por defecto, el de Ajustes: 30)
  --sin-cifrar                Sube sin cifrar aunque Ajustes diga cifrar
  --cifrar                    Sube cifrado aunque Ajustes diga no cifrar
  --clave-acceso <clave>      Si el canal está protegido con contraseña de acceso

Variables de entorno equivalentes:
  MEDIATEL_CANAL, MEDIATEL_TROCEO_MB, MEDIATEL_SEGUNDO_CAPTURA,
  MEDIATEL_SIN_CIFRAR=1, MEDIATEL_CLAVE_ACCESO

Ejemplos:
  ./mediatel-linux-1.0.2.AppImage canales
  ./mediatel-linux-1.0.2.AppImage subir pelicula.mp4 --canal 2
  MEDIATEL_CANAL="Videoclips" ./mediatel-linux-1.0.2.AppImage subir *.mp4
  ffmpeg -i entrada.mkv -c copy salida.mp4 && ./mediatel-linux-1.0.2.AppImage subir salida.mp4 --canal 1

La subida hace lo mismo que la interfaz: preview primero, troceo
configurable, cifrado con la contraseña del canal o la general,
ficha con portada en el wdcat.bin del canal y copia en WebDAV si
está configurada. Usa la sesión y los ajustes ya guardados por la
aplicación gráfica; si falta sesión, abre mediatel una vez, importa
tu copia .wdfotos o inicia sesión en Ajustes.

Códigos de salida: 0 bien, 1 fallo de subida, 2 uso incorrecto,
3 falta configuración, sesión o canal.
`;

function parseArgs(argv, env) {
  const out = { cmd: null, files: [], canal: env.MEDIATEL_CANAL || '',
    troceoMb: env.MEDIATEL_TROCEO_MB || '', segundoCaptura: env.MEDIATEL_SEGUNDO_CAPTURA || '',
    sinCifrar: env.MEDIATEL_SIN_CIFRAR === '1', cifrar: false,
    claveAcceso: env.MEDIATEL_CLAVE_ACCESO || '', error: '' };
  const args = [...argv];
  if (!args.length) return out;
  const first = args[0];
  if (['ayuda', '--help', '-h', 'help'].includes(first)) { out.cmd = 'ayuda'; return out; }
  if (['version', '--version', '-v'].includes(first)) { out.cmd = 'version'; return out; }
  if (first === 'canales') { out.cmd = 'canales'; return out; }
  if (first !== 'subir') { out.error = `Comando no conocido: ${first}. Prueba «mediatel ayuda».`; return out; }
  out.cmd = 'subir';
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
    log('No hay canales guardados. Abre mediatel, importa tu copia .wdfotos o añade canales en Ajustes.');
    return 3;
  }
  channels.forEach((c, i) => {
    const extra = c.customName && c.customName !== c.title ? ` (original: ${c.title})` : '';
    log(`${i + 1}. ${visibleName(c)}${extra} — id ${c.chatId}`);
  });
  return 0;
}
// Selección de canal: id exacto manda; si no, número de la lista;
// si no, nombre visible u original. Varios con el mismo nombre:
// error con candidatos e id.
function resolveChannel(channels, wanted) {
  if (!channels.length) return { error: 'No hay canales guardados. Abre mediatel, importa tu copia .wdfotos o añade canales en Ajustes.' };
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
  const { store, tg, service, cover, log, error, version, env } = deps;
  const opts = parseArgs(argv, env || process.env);
  if (opts.error) { error(opts.error); return 2; }
  if (!opts.cmd) return null; // interfaz gráfica
  if (opts.cmd === 'ayuda') { log(AYUDA); return 0; }
  if (opts.cmd === 'version') { log('mediatel Linux ' + version); return 0; }
  const s = store.get();
  if (opts.cmd === 'canales') return listChannels(s.channels || [], log);
  // subir
  if (!opts.files.length) { error('Falta el archivo: mediatel subir <archivo...> --canal <número|nombre|id>'); return 2; }
  for (const f of opts.files) {
    if (!fs.existsSync(f) || !fs.statSync(f).isFile()) { error(`No existe el archivo: ${f}`); return 2; }
  }
  const resolved = resolveChannel(s.channels || [], opts.canal);
  if (resolved.error) { error(resolved.error); return 3; }
  const channel = resolved.channel;
  if (channel.accessHash && !store.checkAccess(channel.chatId, opts.claveAcceso)) {
    error(`El canal «${visibleName(channel)}» está protegido: pasa su contraseña con --clave-acceso o MEDIATEL_CLAVE_ACCESO.`);
    return 3;
  }
  if (!s.apiId || !s.apiHash || !s.session) {
    error('Falta la sesión de Telegram. Abre mediatel una vez, importa tu copia .wdfotos o inicia sesión en Ajustes, y repite el comando.');
    return 3;
  }
  const troceoMb = opts.troceoMb ? parseInt(opts.troceoMb, 10) : null;
  if (opts.troceoMb && !(troceoMb >= 1 && troceoMb <= 1900)) { error('--troceo-mb debe ser un número entre 1 y 1900'); return 2; }
  const segundo = opts.segundoCaptura ? parseInt(opts.segundoCaptura, 10) : (s.captureSec ?? 30);
  if (opts.segundoCaptura && !(segundo >= 0 && segundo <= 3600)) { error('--segundo-captura debe ser un número entre 0 y 3600'); return 2; }
  const encrypt = opts.cifrar ? true : opts.sinCifrar ? false : !!s.encrypt;
  log(`Canal: ${visibleName(channel)} (id ${channel.chatId}) · ${encrypt ? 'cifrado' : 'sin cifrar'} · troceo ${troceoMb || s.chunkMb || 1} MB`);
  try {
    if (!await tg.connect()) {
      error('La sesión guardada no está autorizada. Abre mediatel e inicia sesión en Ajustes, y repite el comando.');
      return 3;
    }
  } catch (e) { error('No se pudo conectar con Telegram: ' + e.message); return 1; }
  const loaded = await service.loadChannel(channel.chatId);
  const catalog = loaded.catalog;
  if (loaded.error) log('Aviso: ' + loaded.error);
  let failures = 0;
  for (const file of opts.files) {
    const name = path.basename(file);
    if ((catalog.entries || []).some(e => e.title === name)) log(`Aviso: ya hay un archivo llamado «${name}» en este canal; se sube igualmente.`);
    try {
      const type = service.typeOf(name, null);
      const { coverB64, durationSec, aviso } = await cover.coverAndDuration(file, segundo, type);
      if (aviso) log(`${name}: ${aviso}`);
      const entry = await service.upload(channel.chatId, catalog, file, coverB64, durationSec,
        t => log(t), { encrypt, chunkMb: troceoMb || undefined });
      log(`Subido ${name} a «${visibleName(channel)}»: ${entry.parts.length} trozo(s), ficha en wdcat.bin.`);
    } catch (e) {
      failures++;
      error(`Error subiendo ${name}: ${e.message}`);
    }
  }
  return failures ? 1 : 0;
}
const isCli = argv => {
  const first = argv.find(a => !a.startsWith('--ozone') && !a.startsWith('--no-sandbox'));
  return !!first && ['subir', 'canales', 'ayuda', '--help', '-h', 'help', 'version', '--version', '-v'].includes(first);
};
module.exports = { AYUDA, parseArgs, resolveChannel, listChannels, run, isCli, visibleName };
