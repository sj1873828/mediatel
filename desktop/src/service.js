'use strict';
// Servicio wdcat/canales de mediatel Linux, mismos formatos que
// ytdltel/wdFotos/mediatel Android. Autor: Ángel
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const C = require('./crypto');
const store = require('./store');
const tg = require('./telegram');
const { toTdId, toServerId, normalizeCatalog } = require('./msgid');

const nowIso = () => new Date().toISOString().replace(/\.\d+Z$/, 'Z');
function typeOf(name, mime) {
  const n = (name || '').toLowerCase(), ext = n.includes('.') ? n.split('.').pop() : '';
  if ((mime || '').startsWith('video/') || ['mp4','m4v','mkv','webm','mov','avi','ts','m2ts','mts','mpg','mpeg','mpe','wmv','flv','ogv','ogm','f4v','vob','asf','rm','rmvb','divx','3g2','3gp','qt','mxf','wtv'].includes(ext)) return 'video';
  if ((mime || '').startsWith('audio/') || ['mp3','flac','ogg','opus','m4a','aac','wav','oga','mka','wma','aif','aiff','amr','awb'].includes(ext)) return 'audio';
  if ((mime || '').startsWith('image/') || ['jpg','jpeg','png','webp','gif','bmp','heic','heif'].includes(ext)) return 'image';
  return 'other';
}
// Modo Multimedia (misma regla en Android y Linux, probada con
// tests): orden ascendente del canal por message_id (mensaje
// original o primer trozo, normalizando ids heredados de Linux
// a id TDLib), cada imagen abre grupo y es su portada, y todos
// los archivos no-imagen siguientes quedan dentro hasta la
// próxima imagen. La galería muestra SOLO portadas: imagen,
// vídeo, imagen, vídeo en «todos» son dos portadas en Multimedia,
// cada una con su vídeo dentro; imagen + cinco vídeos es una
// portada con los cinco. Con un solo archivo dentro se reproduce
// directo y con varios se abre el detalle del grupo. Archivos
// antes de la primera imagen quedan sueltos o en su grupo sin
// portada, sin colapsar el resto.
//
// Por qué fallaba en real aunque los tests pasaban: las fichas
// reales no siempre traen type «image». Una imagen cifrada o
// heredada puede venir como «other», sin MIME y con el trozo
// opaco «….bin» como remoteName; antes se miraba solo ese nombre
// y nunca el título («portada.jpg»), así que la imagen no abría
// grupo y la galería enseñaba imagen, vídeo, imagen, vídeo.
// Ahora se miran tipo, MIME y TODOS los nombres (título y trozos),
// y una portada heredada sin ninguna señal se reconoce porque
// su groupTitle es su propio título y los siguientes comparten
// su groupId. Además: el número inicial «NNN_» ya no ordena todo
// el canal (con series que reinician la numeración entrelazaba
// los grupos; solo ordena dentro del grupo y como último recurso
// sin message_id), y las fichas duplicadas del mismo mensaje
// (caché local antigua fusionada con el wdcat) se deduplican por
// mensaje al leer, sin exigir resincronizar.
const IMAGE_EXTS = ['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp', 'heic', 'heif', 'avif', 'tif', 'tiff', 'jfif'];
const VIDEO_EXTS = ['mp4', 'm4v', 'mkv', 'webm', 'mov', 'avi', 'ts', 'm2ts', 'mts', 'mpg', 'mpeg', 'mpe', 'wmv', 'flv', 'ogv', 'ogm', 'f4v', 'vob', 'asf', 'rm', 'rmvb', 'divx', '3g2', '3gp', 'qt', 'mxf', 'wtv'];
const AUDIO_EXTS = ['mp3', 'flac', 'ogg', 'opus', 'm4a', 'aac', 'wav', 'oga', 'mka', 'wma', 'aif', 'aiff', 'amr', 'awb', 'm4b'];
function nameExt(name) {
  let n = String(name || '').trim().toLowerCase().split(/[?#]/)[0];
  n = n.replace(/\.part\d+$/, '');
  const i = n.lastIndexOf('.');
  return i > 0 ? n.slice(i + 1).replace(/[^a-z0-9]/g, '') : '';
}
function entryNames(e) {
  return [e && e.title, ...(((e && e.parts) || []).map(p => p && p.remoteName))]
    .filter(Boolean);
}
function episodeNumber(title) {
  const m = String(title || '').match(/^(\d+)_/);
  return m ? parseInt(m[1], 10) : 0;
}
function cleanEpisodeTitle(title) {
  return String(title || '').replace(/^\d+_/, '').replace(/\.[^/.]+$/, '');
}
function isCoverImage(e) {
  if (!e) return false;
  const t = String(e.type || '').trim().toLowerCase();
  if (['image', 'photo', 'imagen', 'picture'].includes(t)) return true;
  if (t === 'video' || t === 'audio') return false;
  const mime = String(e.mimeType || '').trim().toLowerCase();
  if (mime.startsWith('image/')) return true;
  if (mime.startsWith('video/') || mime.startsWith('audio/')) return false;
  // Título y trozos: el trozo cifrado es «….bin» y no dice nada;
  // el título «portada.jpg» sí. Antes mandaba el trozo y la
  // imagen heredada no abría grupo.
  return entryNames(e).some(n => IMAGE_EXTS.includes(nameExt(n)));
}
// Portada heredada sin señal de imagen (type «other», título sin
// extensión, trozo .bin): al sincronizar/subir se guardó con
// groupTitle = su propio título y los archivos de su grupo
// comparten su groupId. Un vídeo no cumple esto (type, MIME,
// extensión, duración o streaming lo delatan).
function isStoredHead(e, groupCounts) {
  if (!e || !e.groupId || !e.groupTitle) return false;
  if ((groupCounts.get(e.groupId) || 0) < 2) return false;
  const t = String(e.type || '').trim().toLowerCase();
  if (t === 'video' || t === 'audio') return false;
  const mime = String(e.mimeType || '').trim().toLowerCase();
  if (mime.startsWith('video/') || mime.startsWith('audio/')) return false;
  if (e.durationSec > 0 || e.streaming) return false;
  if (entryNames(e).some(n => VIDEO_EXTS.includes(nameExt(n)) ||
      AUDIO_EXTS.includes(nameExt(n)))) return false;
  const own = cleanEpisodeTitle(e.title).trim().toLowerCase();
  return own !== '' &&
    own === cleanEpisodeTitle(e.groupTitle).trim().toLowerCase();
}
// Posición real en el canal: el mensaje más antiguo de la ficha
// (original o trozos), normalizado a id TDLib para que fichas
// heredadas de Linux (id de servidor) no se entrelacen con las
// de Android/ytdltel (id << 20).
function channelOrderKey(e) {
  const ids = [e && e.originalMessageId,
    ...(((e && e.parts) || []).map(p => p && p.messageId))]
    .map(id => toTdId(id)).filter(Boolean);
  return ids.length ? Math.min(...ids) : Infinity;
}
function entryScore(e) {
  const t = String((e && e.type) || '').trim().toLowerCase();
  return (e.coverSmall ? 2 : 0) + (e.coverNormal ? 2 : 0) +
    (e.groupId ? 1 : 0) +
    (['image', 'photo', 'video', 'audio'].includes(t) ? 1 : 0);
}
function absorbEntry(dst, src) {
  if (!dst.coverSmall && src.coverSmall) dst.coverSmall = src.coverSmall;
  if (!dst.coverNormal && src.coverNormal) dst.coverNormal = src.coverNormal;
  if (src.favorite) dst.favorite = true;
  if ((src.lastPlayedAt || '') > (dst.lastPlayedAt || '')) {
    dst.lastPlayedAt = src.lastPlayedAt;
    dst.positionSec = src.positionSec || 0;
  } else if (!dst.lastPlayedAt && (src.positionSec || 0) > (dst.positionSec || 0)) {
    dst.positionSec = src.positionSec;
  }
  return dst;
}
// Una ficha por mensaje: la caché local antigua y el wdcat
// pueden traer el mismo archivo con ids de ficha distintos y la
// galería lo enseñaba dos veces, rompiendo la secuencia
// imagen/vídeo. Manda la ficha más completa y se le conservan
// portadas, favorito y posición de la otra.
function dedupeEntries(entries) {
  const out = [], byKey = new Map(), byId = new Map();
  for (const e of entries || []) {
    if (!e) continue;
    const key = channelOrderKey(e);
    let slot = key !== Infinity ? byKey.get(key) : undefined;
    if (!slot && e.id) slot = byId.get(e.id);
    if (!slot) {
      slot = { index: out.length, entry: e };
      out.push(e);
      if (key !== Infinity) byKey.set(key, slot);
      if (e.id) byId.set(e.id, slot);
      continue;
    }
    if (entryScore(e) > entryScore(slot.entry)) {
      absorbEntry(e, slot.entry);
      out[slot.index] = e;
      slot.entry = e;
    } else {
      absorbEntry(slot.entry, e);
    }
    if (key !== Infinity) byKey.set(key, slot);
    if (e.id) byId.set(e.id, slot);
  }
  return out;
}
function seriesOrder(entries) {
  const list = dedupeEntries(entries);
  const indexed = list.map((e, i) => [e, i]);
  if (list.some(e => channelOrderKey(e) !== Infinity)) {
    // Manda el canal, nunca el número inicial: dos series con
    // 000_/001_… se entrelazaban si ordenaba el número.
    return indexed.sort((a, b) => {
      const ka = channelOrderKey(a[0]), kb = channelOrderKey(b[0]);
      if (ka !== kb) return ka < kb ? -1 : 1;
      return String(a[0].uploadedAt || '').localeCompare(
        String(b[0].uploadedAt || '')) || a[1] - b[1];
    }).map(x => x[0]);
  }
  if (list.length > 1 && list.every(e => e.uploadedAt) &&
      new Set(list.map(e => e.uploadedAt)).size > 1) {
    return indexed.sort((a, b) =>
      String(a[0].uploadedAt).localeCompare(String(b[0].uploadedAt)) ||
      a[1] - b[1]).map(x => x[0]);
  }
  if (list.length > 1 && list.every(e => /^\d+_/.test(e.title || ''))) {
    return indexed.sort((a, b) =>
      episodeNumber(a[0].title) - episodeNumber(b[0].title) ||
      a[1] - b[1]).map(x => x[0]);
  }
  return list;
}
function sortEpisodes(content) {
  // Solo manda el número si TODOS lo llevan; mezclados, el orden
  // del canal (antes un archivo sin número saltaba al principio).
  if (!(content.length > 1 && content.every(e => /^\d+_/.test(e.title || ''))))
    return [...content];
  return [...content].map((e, i) => [e, i])
    .sort((a, b) => episodeNumber(a[0].title) - episodeNumber(b[0].title) || a[1] - b[1])
    .map(x => x[0]);
}
function multimediaGroups(entries) {
  const list = seriesOrder(entries);
  const groupCounts = new Map();
  for (const e of list) if (e.groupId)
    groupCounts.set(e.groupId, (groupCounts.get(e.groupId) || 0) + 1);
  const groups = new Map();
  let current = null, currentIsCover = false;
  const groupFor = (key, head, headIsCover) => {
    if (!groups.has(key))
      groups.set(key, { key, head, headIsCover, members: [] });
    return groups.get(key);
  };
  for (const e of list) {
    if (isCoverImage(e) || isStoredHead(e, groupCounts)) {
      // Cada imagen abre SU grupo, siempre, aunque comparta el
      // groupId guardado con la anterior (colapso antiguo).
      current = groupFor('portada-' + e.id, e, true);
      currentIsCover = true;
      current.members.push(e);
    } else if (current && currentIsCover) {
      current.members.push(e);
    } else if (e.groupId) {
      // Sin imagen previa (portada consumida al sincronizar en
      // versiones antiguas): manda el groupId guardado.
      current = groupFor(e.groupId, e, false);
      currentIsCover = false;
      current.members.push(e);
    } else if (current) {
      current.members.push(e);
    } else {
      // Antes de la primera imagen: suelto, sin perderlo y sin
      // colapsar lo que venga después.
      groupFor('solo-' + e.id, e, false).members.push(e);
    }
  }
  return [...groups.values()].map(g => {
    const members = g.members;
    const head = g.head;
    const content = sortEpisodes(members.filter(e =>
      !(e === head && g.headIsCover) && !isCoverImage(e)));
    const rawTitle = g.headIsCover ? head.title
      : (head.groupTitle || members[0].groupTitle || head.title);
    return { groupId: g.key, key: g.key, head, headIsCover: g.headIsCover,
      title: cleanEpisodeTitle(rawTitle) || rawTitle,
      members, content,
      action: content.length > 1 ? 'grupo' : 'reproducir',
      entry: content.length === 1 ? content[0] : head };
  });
}
// Tipo de canal normalizado: Android guarda «todos» y Linux
// «all» para lo mismo; una copia importada del otro lado no
// debe dejar el canal sin tipo o con un filtro imposible.
function normalizeTypeFilter(t) {
  const v = String(t || '').trim().toLowerCase();
  if (['all', 'todos', 'todo'].includes(v)) return 'all';
  return ['video', 'image', 'audio', 'other', 'multimedia'].includes(v)
    ? v : 'video';
}
// Secciones del detalle según el último reproducido: ese archivo
// es «Continuar viendo», los anteriores en el orden de episodios
// son «Vistos» y los siguientes «Pendientes». El último se sabe
// por lastPlayedAt (guardado al reproducir, también en wdcat); en
// catálogos anteriores sin ese dato manda la posición guardada:
// el episodio más avanzado con positionSec > 0. Contador como
// wdMedia: Total | Vistos | Pendientes (el de continuar cuenta
// como pendiente hasta terminarlo).
function groupSections(content) {
  const ordered = sortEpisodes(content || []);
  let lastIndex = -1, best = '';
  ordered.forEach((e, i) => {
    if (e.lastPlayedAt && e.lastPlayedAt > best) { best = e.lastPlayedAt; lastIndex = i; }
  });
  if (lastIndex < 0) ordered.forEach((e, i) => {
    if ((e.positionSec || 0) > 0) lastIndex = i;
  });
  const vistos = lastIndex > 0 ? ordered.slice(0, lastIndex) : [];
  const continuar = lastIndex >= 0 ? [ordered[lastIndex]] : [];
  const pendientes = lastIndex >= 0 ? ordered.slice(lastIndex + 1) : ordered;
  return { ordered, continuar, pendientes, vistos, lastIndex,
    total: ordered.length, vistosCount: vistos.length,
    pendientesCount: ordered.length - vistos.length,
    focus: continuar[0] || pendientes[0] || vistos[0] || null };
}
let lastCatalogError = '';
let lastCatalogFound = 0;
let lastCatalogCreated = false;
function maxSync(chatId) {
  const c = store.get().channels.find(x => String(x.chatId) === String(chatId));
  return Math.min(100000, Math.max(10, (c && c.maxSync) || 1000));
}
function isDeadName(name) {
  const n = (name || '').toLowerCase();
  return n === 'preview.bin' || n === 'preview.jpg' ||
    /^[0-9a-f]{32}\.bin$/.test(n) || /\.part\d{3}$/.test(n);
}
async function fetchCatalog(chatId) {
  const password = store.effectivePassword(chatId);
  let best = null, offsetId = 0, scanned = 0, found = 0, firstFoundAt = -1;
  lastCatalogError = ''; lastCatalogCreated = false;
  while (scanned < maxSync(chatId)) {
    const msgs = await tg.history(chatId, offsetId, 100);
    if (!msgs.length) break;
    for (const m of msgs) {
      scanned++; offsetId = m.id;
      const info = tg.docInfo(m);
      const name = info && info.name && info.name.trim().toLowerCase();
      if (name === 'wdcat.bin' || (m.message || '').trim().toLowerCase() === 'wdcat.bin') {
        found++; if (firstFoundAt < 0) firstFoundAt = scanned;
        // Como mucho tres copias descifradas y parada tras una
        // tanda más: antes se escaneaban hasta 1000 mensajes y se
        // descargaba/descifraba cada wdcat (con todas las
        // portadas dentro) y abrir el canal se hacía eterno.
        if (found <= 3) try {
          const cat = normalizeCatalog(JSON.parse(C.wdcatDecode(await tg.downloadWhole(chatId, m.id), password)));
          if (!best || cat.revision > best.revision || (cat.revision === best.revision && cat.updatedAt > best.updatedAt)) best = cat;
        } catch (e) {
          lastCatalogError = !password
            ? 'Hay wdcat.bin en el canal pero falta la contraseña de cifrado (la propia del canal o la general) en Ajustes'
            : `No se pudo descifrar wdcat.bin: revisa la contraseña de este canal en Ajustes (${e.message})`;
        }
      }
    }
    if (msgs.length < 100) break;
    if (best && firstFoundAt > 0 && scanned >= firstFoundAt + 100) break;
  }
  lastCatalogFound = found;
  return best;
}
async function loadChannel(chatId, options) {
  const local = store.loadCatalog(chatId);
  if (options && options.localOnly) return { catalog: local, error: '' };
  let remote = null;
  try { remote = await fetchCatalog(chatId); }
  catch (e) { lastCatalogError = 'Error buscando wdcat.bin: ' + e.message; }
  if (!remote) {
    // Canal nuevo sin wdcat.bin: no es un error ni un impedimento.
    // Al entrar (no al listar en inicio) se crea el catálogo y al
    // sincronizar/subir se va modificando.
    const create = !options || options.create !== false;
    if (create && lastCatalogFound === 0 && !lastCatalogError) {
      try {
        const cat = await pushCatalog(chatId, local);
        lastCatalogCreated = true;
        return { catalog: cat, error: '', created: true,
          info: 'Canal nuevo: wdcat.bin creado. Sincroniza o sube archivos y se irá llenando.' };
      } catch (e) {
        return { catalog: local, created: false,
          error: `Canal nuevo sin wdcat.bin todavía (no se pudo crear: ${e.message}). Puedes sincronizar o subir archivos igualmente.` };
      }
    }
    return { catalog: local, error: lastCatalogError, created: false };
  }
  const merged = mergeCatalogs(local, remote);
  store.saveCatalog(chatId, merged);
  return { catalog: merged, error: '' };
}
// Fusión wdcat: manda el remoto; se conservan fichas solo locales,
// portadas, favoritos y posición de ambos lados.
function mergeCatalogs(local, remote) {
  // Manda el remoto; lo solo local se conserva, pero una ficha
  // local antigua del mismo mensaje con otro id de ficha no se
  // duplica (eso rompía la secuencia imagen/vídeo en Multimedia).
  const localById = new Map((local.entries || []).map(e => [e.id, e]));
  const merged = [];
  for (const e of remote.entries || []) {
    const old = localById.get(e.id);
    if (old) absorbEntry(e, old);
    merged.push(e);
  }
  const remoteIds = new Set((remote.entries || []).map(e => e.id));
  for (const e of local.entries || [])
    if (!remoteIds.has(e.id)) merged.push(e);
  const entries = dedupeEntries(merged);
  const src = (remote.revision || 0) >= (local.revision || 0) ? remote : local;
  return {
    format: 'wdcat', version: 1,
    syncCursor: src.syncCursor || 0, syncScanned: src.syncScanned || 0,
    syncComplete: !!src.syncComplete, syncGroupId: src.syncGroupId || null,
    syncGroupTitle: src.syncGroupTitle || null,
    syncGroupSmall: src.syncGroupSmall || null, syncGroupNormal: src.syncGroupNormal || null,
    revision: Math.max(remote.revision || 0, local.revision || 0),
    updatedAt: [remote.updatedAt || '', local.updatedAt || ''].sort().pop(),
    entries,
    playlists: (remote.playlists && remote.playlists.length) ? remote.playlists : (local.playlists || []),
  };
}
// «Actualizar»: relee wdcat.bin remoto ignorando la caché local
// (p. ej. tras subir desde otro dispositivo), fusiona sin perder
// favoritos/posición. Si no hay wdcat o no descifra, error claro
// y el catálogo local queda intacto (no se crea nada).
async function refreshChannel(chatId) {
  const local = store.loadCatalog(chatId);
  const before = new Set((local.entries || []).map(e => e.id));
  let remote = null;
  try { remote = await fetchCatalog(chatId); }
  catch (e) { throw new Error(`No se pudo leer wdcat.bin del canal: ${e.message}. Se mantiene la galería local.`); }
  if (!remote) throw new Error((lastCatalogFound === 0
    ? 'Este canal aún no tiene wdcat.bin: sube un archivo o sincroniza para crearlo.'
    : (lastCatalogError || 'No se pudo descifrar wdcat.bin: revisa la contraseña de este canal en Ajustes')) +
    ' Se mantiene la galería local.');
  const merged = mergeCatalogs(local, remote);
  store.saveCatalog(chatId, merged);
  const nuevas = (remote.entries || []).filter(e => !before.has(e.id)).length;
  return { catalog: merged, total: merged.entries.length, nuevas,
    message: `Actualizado desde wdcat.bin: ${merged.entries.length} fichas en total, ${nuevas} nueva(s).` };
}
function webdavName(chatId) {
  const first = store.get().channels[0];
  return first && String(first.chatId) === String(chatId) ? 'wdcat.bin' : `wdcat-${chatId}.bin`;
}
async function webdav(chatId, method, body) {
  const s = store.get();
  if (!s.webdavUrl) return null;
  const headers = {};
  if (s.webdavUser) headers.Authorization = 'Basic ' + Buffer.from(`${s.webdavUser}:${s.webdavPassword}`).toString('base64');
  const res = await fetch(s.webdavUrl.replace(/\/$/, '') + '/' + webdavName(chatId), { method, headers, body });
  return res;
}
async function pushCatalog(chatId, cat) {
  normalizeCatalog(cat); // ids TDLib en wdcat, como Android/ytdltel
  cat.revision = (cat.revision || 0) + 1; cat.updatedAt = nowIso();
  const bytes = C.wdcatEncode(JSON.stringify(cat), store.effectivePassword(chatId));
  const oldIds = []; let offsetId = 0, scanned = 0;
  try {
    // Solo cerca de la cabeza (máx. 300 y una tanda tras el
    // primero): escanear 1000 en cada guardado saturaba los
    // canales grandes; un wdcat viejo que quede no manda.
    while (scanned < Math.min(maxSync(chatId), 300)) {
      const msgs = await tg.history(chatId, offsetId, 100);
      if (!msgs.length) break;
      for (const m of msgs) { scanned++; offsetId = m.id; const i = tg.docInfo(m); if (i && i.name === 'wdcat.bin') oldIds.push(m.id); }
      if (msgs.length < 100) break;
      if (oldIds.length && scanned >= 200) break;
    }
  } catch (e) {}
  await tg.sendDocument(chatId, bytes, 'wdcat.bin');
  try { await tg.deleteMessages(chatId, oldIds); } catch (e) {}
  store.saveCatalog(chatId, cat);
  try { await webdav(chatId, 'PUT', bytes); } catch (e) {}
  return cat;
}
// Botón de Ajustes «Crear wdcat vacío»: solo si no existe.
async function createWdcatIfMissing(chatId) {
  const remote = await fetchCatalog(chatId);
  if (remote || lastCatalogFound > 0) {
    return { created: false, entries: remote ? (remote.entries || []).length : 0,
      message: `Este canal ya tiene wdcat.bin (${remote ? (remote.entries || []).length : 0} fichas): no se ha tocado.` };
  }
  const cat = await pushCatalog(chatId, store.loadCatalog(chatId));
  lastCatalogCreated = true;
  return { created: true, entries: (cat.entries || []).length,
    message: 'wdcat.bin vacío creado en el canal. Ya puedes subir archivos o sincronizar.' };
}
async function webdavRestore(chatId) {
  const res = await webdav(chatId, 'GET');
  if (!res || !res.ok) return null;
  const cat = JSON.parse(C.wdcatDecode(Buffer.from(await res.arrayBuffer()), store.effectivePassword(chatId)));
  store.saveCatalog(chatId, cat);
  return cat;
}

// Lectura por rangos de una ficha (streaming): trozos WDF2/WDF1/claro.
const partCache = new Map(); // chatId:msgId -> {head, dec, whole}
async function partState(chatId, part, entry, password, signal) {
  const k = chatId + ':' + part.messageId;
  if (partCache.has(k)) return partCache.get(k);
  const head = await tg.downloadRange(chatId, part.messageId, 0, 44, signal);
  const st = { format: C.isWdf2(head) ? 'WDF2' : C.isWdf1(head) ? 'WDF1' : null, head };
  if (st.format === 'WDF2') { st.h = C.parse2(head, part.remoteSize || -1); st.dec = new C.Dec2(st.h, password); }
  if (partCache.size > 32) partCache.clear();
  partCache.set(k, st);
  return st;
}
const blockCache = new Map(); // chatId:msgId:bloque -> bloque en claro (metadatos y saltos no redescargan)
function cacheBlock(k, v) {
  if (blockCache.has(k)) blockCache.delete(k);
  blockCache.set(k, v);
  while (blockCache.size > 32) blockCache.delete(blockCache.keys().next().value);
}
function prefetchBlock(chatId, part, entry, password, index) {
  // Precarga del siguiente bloque sin bloquear la respuesta.
  const bk = chatId + ':' + part.messageId + ':' + index;
  if (blockCache.has(bk)) return;
  readPartRange(chatId, part, entry, password, index * 1048576, 1048576, null, false)
    .catch(() => {});
}
async function readPartRange(chatId, part, entry, password, offset, length, signal, prefetch = true) {
  const st = await partState(chatId, part, entry, password, signal);
  if (st.format === 'WDF2') {
    const out = []; let pos = offset, left = length;
    while (left > 0) {
      const i = Math.floor(pos / st.h.chunk), within = pos - i * st.h.chunk;
      const bk = chatId + ':' + part.messageId + ':' + i;
      let plain = blockCache.get(bk);
      if (!plain) {
        const cipher = await tg.downloadRange(chatId, part.messageId, st.h.cipherOff(i), st.h.plainLen(i) + 16, signal);
        plain = st.dec.chunk(i, cipher);
        cacheBlock(bk, plain);
        if (prefetch) prefetchBlock(chatId, part, entry, password, i + 1);
      }
      const take = Math.min(left, plain.length - within);
      out.push(plain.subarray(within, within + take)); pos += take; left -= take;
    }
    return Buffer.concat(out);
  }
  if (st.format === 'WDF1') {
    if (!st.whole) st.whole = C.decrypt1(await tg.downloadWhole(chatId, part.messageId), password);
    return st.whole.subarray(offset, offset + length);
  }
  // Sin cifrar también con caché de bloques de 1 MiB alineados:
  // Chromium pide metadatos y rangos repetidos (moov al final en
  // MP4, cues en MKV) y antes cada lectura volvía a Telegram.
  const out = []; let pos = offset, left = length;
  while (left > 0) {
    const i = Math.floor(pos / 1048576), within = pos - i * 1048576;
    const bk = chatId + ':' + part.messageId + ':' + i;
    let plain = blockCache.get(bk);
    if (!plain) {
      const want = Math.min(1048576, Math.max(left + within, 1048576));
      plain = await tg.downloadRange(chatId, part.messageId, i * 1048576, want, signal);
      cacheBlock(bk, plain);
      if (prefetch) prefetchBlock(chatId, part, entry, password, i + 1);
    }
    const take = Math.min(left, plain.length - within);
    if (take <= 0) break;
    out.push(plain.subarray(within, within + take)); pos += take; left -= take;
  }
  return Buffer.concat(out);
}
function entryParts(entry) {
  if (entry.parts && entry.parts.length) return entry.parts;
  return [{ messageId: entry.originalMessageId, size: entry.size, remoteSize: entry.size, format: entry.format }];
}
async function readEntryRange(chatId, entry, offset, length, signal) {
  const password = store.effectivePassword(chatId);
  const parts = entryParts(entry);
  const out = []; let pos = offset, left = length, base = 0;
  for (const part of parts) {
    const partLen = part.size || 0;
    if (left <= 0) break;
    if (pos < base + partLen) {
      const within = pos - base, take = Math.min(left, partLen - within);
      out.push(await readPartRange(chatId, part, entry, password, within, take, signal));
      pos += take; left -= take;
    }
    base += partLen;
  }
  return Buffer.concat(out);
}
async function downloadEntry(chatId, entry, destDir, progress) {
  fs.mkdirSync(destDir, { recursive: true });
  const dest = path.join(destDir, entry.title.replace(/[/\\]/g, '_'));
  const total = entry.size || entryParts(entry).reduce((a, p) => a + (p.size || 0), 0);
  const fd = fs.openSync(dest, 'w');
  try {
    let pos = 0;
    while (pos < total) {
      const n = Math.min(4 * 1024 * 1024, total - pos);
      fs.writeSync(fd, await readEntryRange(chatId, entry, pos, n));
      pos += n;
      if (progress) progress(`Descargando ${entry.title}: ${Math.round(pos / total * 100)} %`);
    }
  } finally { fs.closeSync(fd); }
  return dest;
}
async function downloadGroup(chatId, cat, groupId, destBase, progress) {
  let members = cat.entries.filter(e => e.groupId === groupId);
  if (!members.length) {
    // Grupo derivado de la secuencia (sin groupId en wdcat).
    const g = multimediaGroups(cat.entries).find(x => x.key === groupId);
    if (g) members = g.members;
  }
  if (!members.length) throw new Error('Grupo vacío');
  const name = (members[0].groupTitle || members[0].title.replace(/\.[^.]*$/, '') || 'grupo').replace(/[^A-Za-z0-9._ -]/g, '_').trim() || 'grupo';
  const dir = path.join(destBase, name);
  fs.mkdirSync(dir, { recursive: true });
  if (members[0].coverNormal) { try { fs.writeFileSync(path.join(dir, 'portada.webp'), Buffer.from(members[0].coverNormal.replace(/\s/g, ''), 'base64')); } catch (e) {} }
  for (const e of members) await downloadEntry(chatId, e, dir, progress);
  return dir;
}

async function upload(chatId, cat, filePath, coverB64, durationSec, progress, options) {
  const s = store.get();
  const name = path.basename(filePath);
  // Nunca leer el archivo entero: Node rechaza >2 GiB y el límite de
  // Telegram es por mensaje/trozo, no del original. Se lee cada trozo
  // por su posición (64 bits) y se sube como mensaje independiente.
  const totalSize = fs.statSync(filePath).size;
  const type = typeOf(name, null);
  const encrypt = options && options.encrypt !== undefined ? !!options.encrypt : !!s.encrypt;
  const password = store.effectivePassword(chatId);
  if (encrypt && !password) throw new Error('Falta la contraseña de cifrado de este canal (propia o general) en Ajustes');
  const chunkMb = Math.min(1900, Math.max(1, (options && options.chunkMb) || s.chunkMb || 1));
  const chunkBytes = chunkMb * 1024 * 1024;
  const entry = {
    id: crypto.randomUUID(), title: name, artist: null, type, durationSec: durationSec || 0,
    size: totalSize, uploadedAt: nowIso(), encrypted: encrypt, chunkMb, mimeType: null,
    chatId: Number(chatId) || chatId, viaClient: true, format: null,
    streaming: type === 'video' || type === 'audio', originalMessageId: 0, previewMessageId: 0,
    tags: [], userText: '', parts: [], coverSmall: coverB64 || null, coverNormal: coverB64 || null,
    favorite: false, positionSec: 0, lastPlayedAt: '', playlists: [], groupId: null, groupTitle: null,
  };
  if (coverB64) {
    try {
      const jpeg = Buffer.from(coverB64.replace(/\s/g, ''), 'base64');
      const sent = await tg.sendDocument(chatId, encrypt ? C.encrypt1(jpeg, password) : jpeg, encrypt ? 'preview.bin' : 'preview.jpg');
      entry.previewMessageId = sent.messageId;
    } catch (e) {}
  }
  const sentIds = [];
  const startedAt = Date.now();
  const emitProgress = (doneParts, partFraction = 0) => {
    if (!progress) return;
    const bytesDone = Math.min(totalSize, doneParts * chunkBytes + partFraction * chunkBytes);
    const elapsed = (Date.now() - startedAt) / 1000;
    const speedBps = elapsed > 0.5 && bytesDone > 0 ? bytesDone / elapsed : 0;
    const partsCount = totalSize <= chunkBytes ? 1 : Math.ceil(totalSize / chunkBytes);
    progress({ kind: 'upload', file: name, part: doneParts, parts: partsCount,
      percent: totalSize ? Math.round(bytesDone / totalSize * 100) : 100,
      bytesDone, bytesTotal: totalSize, speedBps,
      etaSec: speedBps > 0 ? Math.max(0, Math.round((totalSize - bytesDone) / speedBps)) : null });
  };
  try {
    const partsCount = totalSize <= chunkBytes ? 1 : Math.ceil(totalSize / chunkBytes);
    emitProgress(0);
    entry.format = partsCount > 1 ? 'PARTS' : encrypt && entry.streaming ? 'WDF2' : encrypt ? 'WDF1' : null;
    const fd = fs.openSync(filePath, 'r');
    try {
    for (let idx = 0; idx < partsCount; idx++) {
      emitProgress(idx);
      const plainLen = Math.min(chunkBytes, totalSize - idx * chunkBytes);
      const plain = Buffer.alloc(plainLen);
      let read = 0;
      while (read < plainLen) {
        const n = fs.readSync(fd, plain, read, plainLen - read, idx * chunkBytes + read);
        if (n <= 0) throw new Error(`No se pudo leer el trozo ${idx + 1} de ${name}`);
        read += n;
      }
      let toSend, remoteName, fmt;
      if (encrypt) {
        remoteName = crypto.randomUUID().replace(/-/g, '') + '.bin';
        if (entry.streaming) { fmt = 'WDF2'; toSend = C.encrypt2(plain, password); }
        else { fmt = 'WDF1'; toSend = C.encrypt1(plain, password); }
      } else {
        fmt = null; toSend = plain;
        remoteName = partsCount > 1 ? `${name}.part${String(idx + 1).padStart(3, '0')}` : name;
      }
      const sent = await tg.sendDocument(chatId, toSend, remoteName, f => emitProgress(idx, f));
      sentIds.push(sent.messageId);
      entry.parts.push({ messageId: sent.messageId, fileId: sent.fileId, fileUniqueId: null, remoteName, size: plain.length, remoteSize: toSend.length, format: fmt });
      if (idx === 0) entry.originalMessageId = sent.messageId;
      emitProgress(idx + 1);
    }
    } finally { fs.closeSync(fd); }
  } catch (e) {
    try { await tg.deleteMessages(chatId, [...sentIds, entry.previewMessageId]); } catch (x) {}
    throw e;
  }
  // Canal Multimedia: la primera imagen abre grupo y es la
  // portada; los archivos siguientes entran en ese grupo con esa
  // portada, cifrados o no, hasta que otra imagen abra otro grupo.
  const channelType = normalizeTypeFilter(
    (s.channels.find(c => String(c.chatId) === String(chatId)) || {}).typeFilter);
  if (channelType === 'multimedia') {
    if (type === 'image') {
      entry.groupId = crypto.randomUUID();
      entry.groupTitle = name.replace(/\.[^.]*$/, '');
    } else {
      // Último grupo por orden de canal, no el último del
      // catálogo (que puede venir de nuevo a viejo).
      const groups = multimediaGroups(cat.entries);
      const last = groups.length ? groups[groups.length - 1] : null;
      if (last && last.headIsCover) {
        entry.groupId = last.head.groupId || last.key;
        entry.groupTitle = last.title;
        if (last.head.coverSmall) entry.coverSmall = last.head.coverSmall;
        if (last.head.coverNormal) entry.coverNormal = last.head.coverNormal;
      } else {
        entry.groupId = crypto.randomUUID();
        entry.groupTitle = name.replace(/\.[^.]*$/, '');
      }
    }
  }
  cat.entries.push(entry);
  await pushCatalog(chatId, cat);
  return entry;
}
async function deleteEntries(chatId, cat, ids) {
  let ok = 0, fail = 0;
  for (const e of cat.entries.filter(x => ids.includes(x.id))) {
    try {
      const msgIds = [...(e.parts || []).map(p => p.messageId), e.previewMessageId, e.originalMessageId];
      await tg.deleteMessages(chatId, msgIds);
      cat.entries = cat.entries.filter(x => x.id !== e.id);
      (cat.playlists || []).forEach(p => { p.entryIds = p.entryIds.filter(id => id !== e.id); });
      ok++;
    } catch (x) { fail++; }
  }
  if (ok) await pushCatalog(chatId, cat);
  return { ok, fail };
}
// Sincronizar por tandas con cursor en wdcat (comportamiento de
// siempre, restaurado): la primera sincronización indexa hasta
// «Número máximo de sincronizados» mensajes (defecto 1000) desde
// el más reciente, guarda el cursor (mensaje más antiguo de la
// tanda) y al volver a sincronizar sigue con los siguientes 1000
// más antiguos, y así hasta el principio, sin duplicar (lo
// indexado se reconoce por su mensaje) ni saltar ninguno (el
// cursor solo avanza sobre mensajes ya revisados). Además se
// miran primero los mensajes más recientes por si hay archivos
// nuevos desde la última sesión (hasta 100, o hasta el límite si
// no queda tanda antigua) sin tocar el cursor antiguo.
// Multimedia igual cifrado y sin cifrar: la imagen que abre
// grupo es una ficha más (como en la subida cifrada) y los
// archivos siguientes entran en su grupo hasta la próxima
// imagen; tras cada tanda se ordena por mensaje y se reagrupa
// por secuencia, porque las tandas llegan de nuevo a viejo.
async function syncOpen(chatId, cat, firstImageCoverIn, progress) {
  const firstImageCover = firstImageCoverIn ||
    normalizeTypeFilter((store.get().channels.find(c => String(c.chatId) === String(chatId)) || {}).typeFilter) === 'multimedia';
  const limit = maxSync(chatId);
  const known = new Set(); const knownByMsg = new Map();
  for (const e of cat.entries) { (e.parts || []).forEach(p => { known.add(p.messageId); knownByMsg.set(p.messageId, e); });
    known.add(e.originalMessageId); known.add(e.previewMessageId); knownByMsg.set(e.originalMessageId, e); }
  const maxKnownServer = known.size ? Math.max(...[...known].map(id => toServerId(id))) : 0;
  const collected = new Map();
  let scannedNew = 0, scannedOld = 0, reachedFrontier = false, reachedEnd = false;
  let newOldest = 0, oldOldest = 0;
  const newCap = !cat.syncCursor ? limit : Math.min(100, limit);
  {
    let offsetId = 0;
    while (scannedNew < newCap) {
      const want = Math.min(100, newCap - scannedNew);
      const batch = await tg.history(chatId, offsetId, want);
      if (!batch.length) { reachedEnd = true; break; }
      let stop = false;
      for (const m of batch) {
        scannedNew++; offsetId = m.id; newOldest = m.id;
        if (maxKnownServer > 0 && m.id <= maxKnownServer) { reachedFrontier = true; stop = true; break; }
        collected.set(m.id, m);
      }
      if (stop) break;
      if (batch.length < want) { reachedEnd = true; break; }
    }
  }
  if (cat.syncCursor) {
    let offsetId = toServerId(cat.syncCursor);
    while (scannedOld < limit) {
      const want = Math.min(100, limit - scannedOld);
      const batch = await tg.history(chatId, offsetId, want);
      if (!batch.length) { reachedEnd = true; break; }
      for (const m of batch) {
        scannedOld++; offsetId = m.id; oldOldest = m.id;
        collected.set(m.id, m);
      }
      if (batch.length < want) { reachedEnd = true; break; }
    }
  }
  const msgs = [...collected.values()].sort((a, b) => a.id - b.id);
  let added = 0;
  let groupId = cat.syncGroupId || null, groupTitle = cat.syncGroupTitle || null;
  let groupCover = cat.syncGroupNormal || cat.syncGroupSmall || null;
  for (const m of msgs) {
    if (known.has(toTdId(m.id))) {
      const ke = knownByMsg.get(toTdId(m.id));
      if (firstImageCover && ke && isCoverImage(ke)) {
        groupId = ke.groupId || ('g-' + ke.id);
        groupTitle = ke.groupTitle || cleanEpisodeTitle(ke.title);
        groupCover = ke.coverNormal || ke.coverSmall;
      } else if (firstImageCover && ke && ke.groupId) {
        groupId = ke.groupId; groupTitle = ke.groupTitle;
        groupCover = ke.coverNormal || ke.coverSmall;
      }
      continue;
    }
    const info = tg.docInfo(m);
    if (!info || info.name === 'wdcat.bin') continue;
    if (isDeadName(info.name)) continue;
    const isImage = info.kind === 'photo' || typeOf(info.name || '', info.mime) === 'image';
    const title = (info.caption || '').trim() || info.name || `Archivo ${m.id}`;
    // Foto de Telegram sin nombre ni extensión: type «image» y
    // MIME de imagen, o al leer no abriría grupo en Multimedia.
    const type = isImage ? 'image' : typeOf(info.name || title, info.mime);
    const mime = info.mime || (isImage ? 'image/jpeg' : null);
    let cover = null;
    if (isImage) {
      try { const b = await tg.downloadWhole(chatId, m.id);
        if (b && b.length < 3000000) cover = b.toString('base64'); } catch (e) {}
      if (!cover) { try { const th = await tg.downloadThumb(chatId, m.id);
        if (th) cover = th.toString('base64'); } catch (e) {} }
    } else {
      try { const th = await tg.downloadThumb(chatId, m.id); if (th) cover = th.toString('base64'); } catch (e) {}
    }
    if (firstImageCover && isImage) {
      groupId = 'g-' + toTdId(m.id);
      groupTitle = title.replace(/\.[^.]*$/, '');
      groupCover = cover;
    } else if (firstImageCover && groupId && groupCover) {
      cover = groupCover;
    }
    cat.entries.push({
      id: crypto.randomUUID(), title, artist: info.performer || null, type,
      durationSec: info.duration || 0, size: info.size || 0, uploadedAt: nowIso(),
      encrypted: false, chunkMb: 1, mimeType: mime, chatId: Number(chatId) || chatId,
      viaClient: true, format: null, streaming: type === 'video' || type === 'audio',
      originalMessageId: toTdId(m.id), previewMessageId: 0, tags: [], userText: '',
      parts: [{ messageId: toTdId(m.id), fileId: info.fileId, fileUniqueId: null, remoteName: info.name, size: info.size || 0, remoteSize: info.size || 0, format: null }],
      coverSmall: cover, coverNormal: cover, favorite: false, positionSec: 0, lastPlayedAt: '', playlists: [],
      groupId: firstImageCover ? groupId : null, groupTitle: firstImageCover ? groupTitle : null,
    });
    known.add(toTdId(m.id)); added++;
    if (progress && added % 25 === 0)
      progress(`Sincronizando: ${added} añadidos (${msgs.length} mensajes en esta tanda)`);
  }
  cat.entries = seriesOrder(cat.entries);
  if (firstImageCover) {
    let curId = null, curTitle = null, curCover = null;
    for (const e of cat.entries) {
      const isImg = isCoverImage(e);
      if (isImg && (!e.encrypted || !e.groupId)) {
        curId = 'g-' + e.id; curTitle = (e.title || '').replace(/\.[^.]*$/, '');
        curCover = e.coverNormal || e.coverSmall;
        e.groupId = curId; e.groupTitle = curTitle;
      } else if (!e.encrypted || !e.groupId) {
        if (curId) { e.groupId = curId; e.groupTitle = curTitle;
          if (curCover) { e.coverSmall = curCover; e.coverNormal = curCover; } }
      } else if (e.groupId) {
        curId = e.groupId; curTitle = e.groupTitle;
        curCover = e.coverNormal || e.coverSmall;
      }
    }
    groupId = curId; groupTitle = curTitle; groupCover = curCover;
  }
  const scanned = scannedNew + scannedOld;
  cat.syncScanned = (cat.syncScanned || 0) + scanned;
  let message;
  const complete = reachedEnd || (!cat.syncCursor && reachedFrontier);
  if (complete) {
    message = `Sincronización completa: ${cat.syncScanned} mensajes revisados en total, ${added} nuevos en esta tanda.`;
    cat.syncCursor = 0; cat.syncComplete = true; cat.syncScanned = 0;
  } else {
    cat.syncCursor = toTdId(oldOldest || newOldest); cat.syncComplete = false;
    message = `Tanda de ${scanned} mensajes (${added} nuevos; ${cat.syncScanned} revisados en total). ` +
      'Quedan mensajes más antiguos por sincronizar: vuelve a sincronizar para seguir desde donde quedó.';
  }
  cat.syncGroupId = groupId; cat.syncGroupTitle = groupTitle;
  cat.syncGroupSmall = groupCover; cat.syncGroupNormal = groupCover;
  await pushCatalog(chatId, cat);
  return { added, message, complete };
}
async function findDead(chatId, cat, progress) {
  const refs = new Set();
  for (const e of cat.entries) { (e.parts || []).forEach(p => refs.add(p.messageId));
    refs.add(e.originalMessageId); refs.add(e.previewMessageId); }
  const limit = maxSync(chatId);
  const out = []; let offsetId = 0, scanned = 0;
  while (scanned < limit) {
    const batch = await tg.history(chatId, offsetId, Math.min(100, limit - scanned));
    if (!batch.length) break;
    for (const m of batch) {
      scanned++; offsetId = m.id;
      if (refs.has(toTdId(m.id))) continue;
      const info = tg.docInfo(m);
      if (!info || info.name === 'wdcat.bin') continue;
      if (!isDeadName(info.name)) continue;
      out.push({ messageId: toTdId(m.id), name: info.name || '(sin nombre)',
        size: info.size || 0,
        date: m.date ? new Date(m.date * 1000).toISOString().slice(0, 16).replace('T', ' ') : '' });
    }
    if (progress) progress(`Buscando archivos muertos: ${scanned} mensajes revisados, ${out.length} encontrados`);
    if (batch.length < 100) break;
  }
  return out;
}
async function deleteDead(chatId, cat, ids) {
  const refs = new Set();
  for (const e of cat.entries) { (e.parts || []).forEach(p => refs.add(p.messageId));
    refs.add(e.originalMessageId); refs.add(e.previewMessageId); }
  const safe = ids.filter(id => !refs.has(id));
  if (safe.length) await tg.deleteMessages(chatId, safe);
  return safe.length;
}
async function fetchPreview(chatId, entry) {
  const password = store.effectivePassword(chatId);
  try {
    if (entry.previewMessageId) {
      const f = await tg.downloadWhole(chatId, entry.previewMessageId);
      const bytes = C.isWdf1(f) ? C.decrypt1(f, password) : f;
      entry.coverSmall = entry.coverNormal = bytes.toString('base64');
      return true;
    }
  } catch (e) {}
  const ids = [entry.originalMessageId, ...(entry.parts || []).map(p => p.messageId)].filter(Boolean);
  for (const id of [...new Set(ids)]) {
    try {
      const t = await tg.downloadThumb(chatId, id);
      if (t) { entry.coverSmall = entry.coverNormal = t.toString('base64'); return true; }
    } catch (e) {}
  }
  return false;
}
module.exports = { typeOf, loadChannel, refreshChannel, mergeCatalogs, createWdcatIfMissing, catalogCreated: () => lastCatalogCreated, pushCatalog, webdavRestore, readEntryRange, downloadEntry, downloadGroup, upload, deleteEntries, syncOpen, findDead, deleteDead, isDeadName, maxSync, fetchPreview, multimediaGroups, groupSections, cleanEpisodeTitle, episodeNumber, isCoverImage, channelOrderKey, dedupeEntries, normalizeTypeFilter, lastError: () => lastCatalogError };
