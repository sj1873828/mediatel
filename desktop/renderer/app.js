'use strict';
/* mediatel Linux. Autor: Ángel */
const $ = id => document.getElementById(id);
const call = (n, ...a) => window.api.call(n, ...a);
let S = null;               // ajustes
let screen = 'home';        // home | channel | settings
let channel = null, catalog = null;
let favOnly = false, query = '', typeFilter = 'video', listFilter = null;
let selecting = false; const selected = new Set();
let openGroup = null;
let playing = null, playQueue = [];
const unlocked = new Set();
function addEyes(root) {
  (root || document).querySelectorAll('input[type="password"]').forEach(inp => {
    if (inp.dataset.eye) return; inp.dataset.eye = '1';
    const b = document.createElement('button'); b.type = 'button'; b.className = 'btn eye'; b.textContent = '👁';
    b.title = 'Mostrar u ocultar la contraseña';
    b.onclick = () => { inp.type = inp.type === 'password' ? 'text' : 'password'; b.textContent = inp.type === 'password' ? '👁' : '🙈'; };
    inp.after(b);
  });
}
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const cover = e => (e.coverNormal || e.coverSmall)
  ? 'data:image/webp;base64,' + (e.coverNormal || e.coverSmall).replace(/\s/g, '') : '';
const fmtDur = s => !s ? '' : (s >= 3600 ? Math.floor(s/3600) + ':' : '') +
  String(Math.floor(s % 3600 / 60)).padStart(2, '0') + ':' + String(s % 60).padStart(2, '0');
function status(t) { $('status').textContent = t || ''; }
function fmtSpeed(bps) {
  if (!bps) return '';
  return bps >= 1048576 ? ` · ${(bps / 1048576).toFixed(1)} MB/s`
    : ` · ${Math.max(1, Math.round(bps / 1024))} KB/s`;
}
function fmtEta(sec) {
  if (sec === null || sec === undefined) return '';
  return sec >= 60 ? ` · quedan ~${Math.floor(sec / 60)} min ${sec % 60} s` : ` · quedan ~${sec} s`;
}
let uploadFileInfo = '';
window.api.onProgress(t => {
  if (t && typeof t === 'object' && t.kind === 'upload') {
    const bar = $('uploadBar');
    bar.classList.remove('hidden');
    bar.setAttribute('aria-valuenow', t.percent);
    $('uploadFill').style.width = t.percent + '%';
    $('uploadBarText').textContent =
      `⬆ ${uploadFileInfo}${t.file} — trozo ${Math.min(t.part + (t.percent < 100 ? 1 : 0), t.parts)} de ${t.parts} · ${t.percent} %` +
      fmtSpeed(t.speedBps) + fmtEta(t.etaSec);
    if (t.percent >= 100) setTimeout(() => bar.classList.add('hidden'), 2500);
  } else status(t);
});
window.api.onAuthPrompt(async kind => {
  if (kind === 'code') {
    const code = await promptModal('Código de Telegram', 'Escribe el código que te ha llegado a Telegram');
    if (code) await call('tgSubmitCode', code);
  } else {
    const p = await promptModal('Contraseña en dos pasos', 'Escribe tu contraseña de Telegram', true);
    if (p) await call('tgSubmitPassword', p);
  }
  setTimeout(refreshAuth, 1500);
});
async function refreshAuth() {
  const st = await call('tgState');
  if (st.authState === 'ready') { status('Telegram conectado'); if (screen === 'home') renderHome(); }
  else if (st.lastError) status('Telegram: ' + st.lastError);
}
function modal(html) {
  return new Promise(resolve => {
    $('modalBox').innerHTML = html;
    $('modal').classList.remove('hidden');
    $('modal').onclick = e => { if (e.target === $('modal')) close(null); };
    window._modalClose = v => close(v);
    function close(v) { $('modal').classList.add('hidden'); resolve(v); }
  });
}
async function promptModal(title, label, password, initial) {
  const p = modal(`<h2>${esc(title)}</h2><label>${esc(label)}</label>
    <input id="mInput" type="${password ? 'password' : 'text'}" value="${esc(initial || '')}">
    <div class="btnrow"><button class="btn primary" onclick="_modalClose(document.getElementById('mInput').value)">Aceptar</button>
    <button class="btn" onclick="_modalClose(null)">Cancelar</button></div>`);
  if (password) addEyes($('modalBox'));
  setTimeout(() => $('mInput') && $('mInput').focus(), 50);
  return p;
}
// Exportar .mediatel: listado de canales actuales marcados con
// check; se desmarcan los que no se quieran y la copia incluye
// solo los marcados, con sus contraseñas/ajustes por canal.
async function exportModal() {
  const rows = S.channels.map(c => `<label style="display:block;margin:6px 0">
      <input type="checkbox" class="expChan" value="${esc(String(c.chatId))}" checked style="width:auto">
      ${esc(c.customName || c.title)}${c.customName && c.customName !== c.title
        ? ` <span class="muted">(${esc(c.title)})</span>` : ''}</label>`).join('');
  const p = modal(`<h2>Exportar copia .mediatel</h2>
    <p class="muted">Canales que irán en la copia, marcados. Desmarca los que no
      quieras: la exportación incluirá solo los marcados, con sus contraseñas
      y ajustes por canal, además de la configuración general.</p>
    ${rows || '<p class="muted">Sin canales: se exportará solo la configuración.</p>'}
    <label>Contraseña para la copia (vacía = la general de cifrado)</label>
    <input id="mPass" type="password" value="">
    <div class="btnrow"><button class="btn primary"
      onclick="_modalClose({password:document.getElementById('mPass').value,ids:[...document.querySelectorAll('.expChan:checked')].map(x=>x.value)})">Exportar</button>
    <button class="btn" onclick="_modalClose(null)">Cancelar</button></div>`);
  addEyes($('modalBox'));
  return p;
}
async function confirmModal(title, text) {
  return modal(`<h2>${esc(title)}</h2><p>${esc(text)}</p>
    <div class="btnrow"><button class="btn primary" onclick="_modalClose(true)">Sí</button>
    <button class="btn" onclick="_modalClose(false)">Cancelar</button></div>`);
}
async function chooseModal(title, options) {
  return modal(`<h2>${esc(title)}</h2>` + options.map((o, i) =>
    `<div class="btnrow"><button class="btn" style="width:100%;text-align:left" onclick="_modalClose(${i})">${esc(o)}</button></div>`).join('') +
    `<div class="btnrow"><button class="btn" onclick="_modalClose(null)">Cancelar</button></div>`);
}
function showMenu(items) {
  const m = $('menu');
  m.innerHTML = items.map((it, i) => `<button data-i="${i}">${esc(it.label)}</button>`).join('');
  m.classList.remove('hidden');
  m.querySelectorAll('button').forEach(b => b.onclick = () => { m.classList.add('hidden'); items[+b.dataset.i].fn(); });
}
document.addEventListener('click', e => {
  if (!$('menu').contains(e.target) && e.target !== $('menuBtn')) $('menu').classList.add('hidden');
});
function header() {
  $('back').classList.toggle('hidden', screen === 'home');
  const inChannel = screen === 'channel';
  for (const id of ['favBtn', 'sortBtn', 'searchBtn', 'menuBtn']) $(id).classList.toggle('hidden', !inChannel);
  $('search').classList.toggle('hidden', !(inChannel && query !== null && $('search').dataset.open === '1'));
  $('title').textContent = inChannel && channel ? (channel.customName || channel.title)
    : screen === 'settings' ? 'Ajustes' : '';
  $('favBtn').classList.toggle('on', favOnly);
}
async function renderHome() {
  screen = 'home'; channel = null; catalog = null; header();
  const main = $('main');
  if (!S.channels.length) {
    main.innerHTML = `<div class="empty">Todavía no hay canales.<br><br>
      Importa tu copia cifrada mediatel (.mediatel/.wdfotos) o añade canales en Ajustes ⚙</div>`;
    return;
  }
  main.innerHTML = '<div class="grid channels">' + S.channels.map((c, i) => {
    const locked = c.hasAccess && !unlocked.has(String(c.chatId));
    return `<div class="card" data-i="${i}" tabindex="0">${locked
      ? '<div class="lockcard">🔒<div>Canal protegido</div></div>' : `<img id="chimg${i}" alt="">`}
     <div class="cap"><b>${esc(c.customName || c.title)}</b><div class="muted" id="chcount${i}">${locked ? 'Toca e introduce la contraseña' : ''}</div></div></div>`;
  }).join('') + '</div>';
  main.querySelectorAll('.card').forEach(card => {
    const open = async () => {
      const c = S.channels[+card.dataset.i];
      if (c.hasAccess && !unlocked.has(String(c.chatId))) {
        const pass = await promptModal('🔒 ' + (c.customName || c.title),
          'Este canal está protegido. Introduce su contraseña de acceso.', true);
        if (pass === null) return;
        if (!await call('checkAccess', c.chatId, pass)) { status('Contraseña incorrecta: no se ha entrado en el canal.'); return; }
        unlocked.add(String(c.chatId));
      }
      openChannel(c);
    };
    card.onclick = open;
    card.onkeydown = e => { if (e.key === 'Enter') open(); };
  });
  // Al abrir la aplicación: portada y contador locales al
  // instante y, en segundo plano de uno en uno, lectura del
  // wdcat de cada canal por si hay archivos nuevos desde la
  // última sesión. Sin bloquear el inicio ni saturar Telegram.
  const paintSummary = (i, cat) => {
    const first = (cat.entries || []).find(e => cover(e));
    const img = $('chimg' + i), count = $('chcount' + i);
    if (img && first) img.src = cover(first);
    if (count) count.textContent = (cat.entries || []).length + ' archivos';
  };
  for (let i = 0; i < S.channels.length; i++) {
    if (S.channels[i].hasAccess && !unlocked.has(String(S.channels[i].chatId))) continue;
    try { paintSummary(i, (await call('loadChannel', S.channels[i].chatId, false, true)).catalog); }
    catch (e) {}
  }
  for (let i = 0; i < S.channels.length; i++) {
    if (screen !== 'home') break;
    if (S.channels[i].hasAccess && !unlocked.has(String(S.channels[i].chatId))) continue;
    try { paintSummary(i, (await call('loadChannel', S.channels[i].chatId, false)).catalog); }
    catch (e) {}
  }
}
async function openChannel(c) {
  channel = c; screen = 'channel'; favOnly = false; query = ''; listFilter = null;
  selecting = false; selected.clear();
  typeFilter = normalizeTypeFilter(c.typeFilter); openGroup = null;
  header(); status('Leyendo wdcat.bin del canal…');
  try {
    catalog = (await call('loadChannel', c.chatId, false, true)).catalog;
    renderGallery(true);
    const r = await call('loadChannel', c.chatId, true);
    catalog = r.catalog;
    status(r.error || r.info || `${(catalog.entries || []).length} archivos`);
  } catch (e) { catalog = catalog || { entries: [], playlists: [] }; status(e.message); }
  renderGallery(true);
  // Portadas que falten, en segundo plano y progresivas.
  if ((catalog.entries || []).some(e => !e.coverSmall && !e.coverNormal)) {
    try {
      const r = await call('completeCovers', c.chatId, catalog);
      if (channel === c && r.done) { catalog = r.catalog; renderGallery();
        status(`${(catalog.entries || []).length} archivos · ${r.done} portadas nuevas`); }
    } catch (e) {}
  }
}

// Ids de mensaje a id TDLib (misma regla que src/msgid.js):
const toTdId = id => { const n = Number(id) || 0;
  return n === 0 || (n >= 1048576 && n % 1048576 === 0) ? n : n * 1048576; };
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
function groupSections(content) {
  const ordered = sortEpisodes(content || []);
  let lastIndex = -1, best = '';
  ordered.forEach((e, i) => {
    if (e.lastPlayedAt && e.lastPlayedAt > best) { best = e.lastPlayedAt; lastIndex = i; }
  });
  if (lastIndex < 0) ordered.forEach((e, i) => { if ((e.positionSec || 0) > 0) lastIndex = i; });
  const vistos = lastIndex > 0 ? ordered.slice(0, lastIndex) : [];
  const continuar = lastIndex >= 0 ? [ordered[lastIndex]] : [];
  const pendientes = lastIndex >= 0 ? ordered.slice(lastIndex + 1) : ordered;
  return { ordered, continuar, pendientes, vistos, lastIndex,
    total: ordered.length, vistosCount: vistos.length,
    pendientesCount: ordered.length - vistos.length,
    focus: continuar[0] || pendientes[0] || vistos[0] || null };
}
// Tipo efectivo al pintar/reproducir: una ficha heredada
// «other» con título .mp4/.jpg y trozo .bin es vídeo/imagen
// aunque su type guardado no lo diga.
function effType(e) {
  if (isCoverImage(e)) return 'image';
  const t = String((e && e.type) || '').trim().toLowerCase();
  if (t === 'video' || t === 'audio') return t;
  const mime = String((e && e.mimeType) || '').trim().toLowerCase();
  if (mime.startsWith('video/')) return 'video';
  if (mime.startsWith('audio/')) return 'audio';
  const exts = entryNames(e).map(nameExt);
  if (exts.some(x => VIDEO_EXTS.includes(x))) return 'video';
  if (exts.some(x => AUDIO_EXTS.includes(x))) return 'audio';
  return e && e.streaming ? 'video' : 'other';
}
function visibleEntries() {
  let list = [...(catalog.entries || [])];
  if (listFilter) {
    const pl = (catalog.playlists || []).find(p => p.id === listFilter);
    if (pl) { const byId = new Map(list.map(e => [e.id, e]));
      list = pl.entryIds.map(id => byId.get(id)).filter(Boolean); }
  }
  const multimediaGallery = typeFilter === 'multimedia' && !openGroup;
  if (typeFilter === 'multimedia' && !openGroup) {
    // Galería solo portadas: una tarjeta por grupo. La imagen que
    // abre el grupo es la portada, no contenido: con un solo
    // archivo dentro se reproduce directamente.
    list = multimediaGroups(list).map(g => {
      const base = g.content.length === 1 ? g.content[0] : g.head;
      return { ...base, title: g.title, groupId: g.key, _groupKey: g.key,
        coverSmall: g.head.coverSmall || base.coverSmall,
        coverNormal: g.head.coverNormal || base.coverNormal,
        favorite: g.members.some(e => e.favorite),
        uploadedAt: g.members.map(e => e.uploadedAt).sort().pop(),
        size: g.content.reduce((a, e) => a + (e.size || 0), 0),
        durationSec: g.content.length === 1 ? base.durationSec : 0,
        positionSec: g.content.length === 1 ? base.positionSec : 0,
        _search: g.members.map(e => e.title).join(' '),
        _members: g.content.length };
    });
  } else if (typeFilter !== 'all' && typeFilter !== 'multimedia') {
    list = list.filter(e => effType(e) === typeFilter);
  }
  if (favOnly) list = list.filter(e => e.favorite);
  if (query) {
    const q = query.toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '');
    list = list.filter(e => (e.title + ' ' + (e._search || '') + ' ' + (e.tags || []).join(' ') + ' ' + (e.userText || ''))
      .toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '').includes(q));
  }
  const sort = S.sort || 'recent';
  // Portadas Multimedia: descendente en recientes y ascendente
  // en antiguos por orden del canal, sin depender de uploadedAt.
  if (multimediaGallery && sort === 'recent') list.reverse();
  else if (multimediaGallery && sort === 'oldest') { /* ya ascendente */ }
  else if (!listFilter) list.sort((a, b) =>
    sort === 'name' ? a.title.localeCompare(b.title, 'es')
    : sort === 'oldest' ? String(a.uploadedAt).localeCompare(String(b.uploadedAt))
    : sort === 'duration' ? (b.durationSec || 0) - (a.durationSec || 0)
    : sort === 'size' ? (b.size || 0) - (a.size || 0)
    : String(b.uploadedAt).localeCompare(String(a.uploadedAt)));
  return list;
}
let galleryShown = 120, galleryObserver = null;
function renderGallery(reset) {
  if (reset) galleryShown = 120;
  header();
  const main0 = $('main');
  if (openGroup) {
    // Detalle tipo Series/Películas: portada de fondo y póster,
    // contador Total | Vistos | Pendientes y secciones Continuar
    // viendo / Pendientes / Vistos según el último reproducido.
    // Miniatura de cada episodio = la portada del grupo.
    const group = multimediaGroups(catalog.entries || []).find(g => g.key === openGroup);
    const head = group ? group.head : null;
    const sec = groupSections(group ? group.content : []);
    const members = sec.ordered;
    const thumb = head && cover(head) ? cover(head) : '';
    const row = (e, visto) => {
      const pct = e.durationSec && e.positionSec
        ? Math.min(100, e.positionSec / e.durationSec * 100) : 0;
      const meta = [{video:'Vídeo',image:'Imagen',audio:'Audio',other:'Archivo'}[effType(e)],
        fmtDur(e.durationSec), fmtSize(e.size), e.favorite ? '★' : '', visto ? '✓ Visto' : '']
        .filter(Boolean).join(' · ');
      return `<div class="row episode${visto ? ' visto' : ''}" data-id="${e.id}" tabindex="0">
        ${thumb || cover(e) ? `<img loading="lazy" decoding="async" src="${thumb || cover(e)}" alt="">` : '<img alt="">'}
        <div class="cap"><b>${esc(cleanEpisodeTitle(e.title) || e.title)}</b>
        <div class="muted">${esc(meta)}</div>
        ${pct ? `<div class="epprogress"><div style="width:${pct}%"></div></div>` : ''}</div></div>`;
    };
    const section = (title, items, visto) => items.length
      ? `<h3 class="sectiontitle">${title}</h3><div class="list">` +
        items.map(e => row(e, visto)).join('') + '</div>' : '';
    main0.innerHTML = `<div class="grouphero">
        ${thumb ? `<img class="backdrop" src="${thumb}" alt="">` : ''}
        <div class="grouphero-in">
          ${thumb ? `<img class="poster" src="${thumb}" alt="">` : ''}
          <div><h2>${esc(group ? group.title : 'Grupo')}</h2>
          <p class="muted">Total: ${sec.total} | Vistos: ${sec.vistosCount} | Pendientes: ${sec.pendientesCount}</p>
          <p class="muted">${members.length} archivo(s) en esta portada</p></div>
        </div></div>` +
      section('▶ Continuar viendo', sec.continuar, false) +
      section('Pendientes', sec.pendientes, false) +
      section('✓ Vistos', sec.vistos, true);
    main0.querySelectorAll('[data-id]').forEach(el => {
      const e = members.find(x => x.id === el.dataset.id);
      el.onclick = () => playEntry(e, members);
      el.oncontextmenu = ev => { ev.preventDefault(); entryMenu(e); };
      el.onkeydown = ev => { if (ev.key === 'Enter') el.click(); };
    });
    // Foco en «Continuar viendo» o, si no hay, en el primero.
    if (sec.focus) setTimeout(() => {
      const el = main0.querySelector(`[data-id="${CSS.escape(sec.focus.id)}"]`);
      if (el) el.focus();
    }, 50);
    return;
  }
  const view = S.view || 'caratula';
  const list = visibleEntries();
  const main = $('main');
  if (!list.length) {
    main.innerHTML = `<div class="empty">No hay archivos que mostrar con este filtro.<br>
      <span class="muted">Prueba el filtro de tipo en ⋮ o «Sincronizar».</span></div>`;
    return;
  }
  const card = e => {
    const pct = e.durationSec && e.positionSec ? Math.min(100, e.positionSec / e.durationSec * 100) : 0;
    const badge = effType(e) === 'audio' ? '♪ Audio' : effType(e) === 'image' ? '🖼' : fmtDur(e.durationSec);
    const check = selecting ? `<div class="check">${selected.has(e.id) ? '☑' : '☐'}</div>` : '';
    const img = cover(e) ? `<img loading="lazy" decoding="async" src="${cover(e)}" alt="">` : '<img alt="">';
    if (view === 'lista') return `<div class="row" data-id="${e.id}" tabindex="0">${img}
      <div class="cap"><b>${esc(e.title)}</b><div class="muted">${esc(badge)} ${e.favorite ? '★' : ''}</div></div>${check}</div>`;
    const cap = view === 'caratula' ? '' : `<div class="cap">${view === 'galeria' ? esc(e.title) :
      `<b>${esc(e.title)}</b><div class="muted">${esc(badge)}</div>`}</div>`;
    return `<div class="card" data-id="${e.id}" tabindex="0">${img}
      ${badge && view !== 'tarjeta' ? `<div class="badge">${esc(badge)}</div>` : ''}${check}${cap}
      ${pct ? `<div class="progress" style="width:${pct}%"></div>` : ''}</div>`;
  };
  // Paginación incremental (canales grandes): se pintan 120
  // tarjetas y se añaden tandas al acercarse al final (o con el
  // botón), sin construir miles de nodos ni decodificar todas
  // las portadas de golpe. Las imágenes van con loading=lazy.
  const byId = new Map(list.map(e => [e.id, e]));
  const bind = root => root.querySelectorAll('[data-id]').forEach(el => {
    const e = byId.get(el.dataset.id);
    el.onclick = () => {
      if (selecting) { selected.has(e.id) ? selected.delete(e.id) : selected.add(e.id); renderGallery(); return; }
      if (typeFilter === 'multimedia' && e._groupKey && e._members > 1) { openGroup = e._groupKey; renderGallery(true); return; }
      playEntry(e, list);
    };
    el.oncontextmenu = ev => { ev.preventDefault(); entryMenu(e); };
    el.onkeydown = ev => { if (ev.key === 'Enter') el.click(); };
  });
  const first = list.slice(0, galleryShown);
  main.innerHTML = (view === 'lista'
    ? '<div class="list" id="galleryList">' + first.map(card).join('') + '</div>'
    : `<div class="grid ${view}" id="galleryList">` + first.map(card).join('') + '</div>') +
    (list.length > galleryShown
      ? `<div style="text-align:center;padding:18px">
           <button class="btn" id="moreBtn">Mostrar más (${galleryShown} de ${list.length})</button>
           <div id="gallerySentinel"></div></div>` : '');
  bind(main);
  const showMore = () => {
    const from = galleryShown;
    galleryShown = Math.min(list.length, galleryShown + 120);
    const box = $('galleryList');
    if (!box) return;
    box.insertAdjacentHTML('beforeend', list.slice(from, galleryShown).map(card).join(''));
    bind(box);
    const btn = $('moreBtn');
    if (btn) btn.textContent = galleryShown >= list.length
      ? `Mostrando los ${list.length}` : `Mostrar más (${galleryShown} de ${list.length})`;
    if (galleryShown >= list.length && galleryObserver) galleryObserver.disconnect();
  };
  const moreBtn = $('moreBtn');
  if (moreBtn) moreBtn.onclick = showMore;
  if (galleryObserver) galleryObserver.disconnect();
  const sentinel = $('gallerySentinel');
  if (sentinel && window.IntersectionObserver) {
    galleryObserver = new IntersectionObserver(es => {
      if (es.some(e => e.isIntersecting)) showMore();
    }, { rootMargin: '600px' });
    galleryObserver.observe(sentinel);
  }
}
async function pushAndRender(msg) {
  try { catalog = await call('pushCatalog', channel.chatId, catalog); if (msg) status(msg); }
  catch (e) { status('Error guardando wdcat: ' + e.message); }
  renderGallery();
}
function entryMenu(e0) {
  const e = (catalog.entries || []).find(x => x.id === e0.id) || e0;
  const items = [
    { label: '▶ Reproducir', fn: () => playEntry(e, visibleEntries()) },
    { label: '🖥 Reproductor externo', fn: async () => { try { status('Abriendo en ' + await call('externalPlayer', channel.chatId, e) + '…'); } catch (x) { status(x.message); } } },
    { label: '⬇ Descargar', fn: async () => { try { const p = await call('downloadEntry', channel.chatId, e); if (p) status('Descargado en ' + p); } catch (x) { status(x.message); } } },
    { label: '✎ Cambiar título', fn: async () => { const t = await promptModal('Cambiar título', 'Título', false, e.title); if (t) { e.title = t; pushAndRender('Título cambiado'); } } },
    { label: '🖼 Cambiar portada', fn: () => changeCover(e) },
    { label: '⬇ Descargar previsualización', fn: async () => {
        const r = await call('fetchPreview', channel.chatId, e);
        if (r.ok) { Object.assign(e, r.entry); pushAndRender('Portada actualizada'); } else status('No se pudo obtener la previsualización'); } },
    { label: (e.favorite ? '★ Quitar de favoritos' : '☆ Favorito'), fn: () => { e.favorite = !e.favorite; pushAndRender(); } },
    { label: '☰ Añadir a lista', fn: () => addToList([e]) },
    { label: '🏷 Etiquetas', fn: async () => { const t = await promptModal('Etiquetas', 'Separadas por comas', false, (e.tags || []).join(', '));
        if (t !== null) { e.tags = t.split(',').map(x => x.trim()).filter(Boolean); pushAndRender('Etiquetas guardadas'); } } },
  ];
  const groupKey = (multimediaGroups(catalog.entries || [])
    .find(g => g.members.some(x => x.id === e.id) && g.content.length > 1) || {}).key || e.groupId;
  if (groupKey) items.push({ label: '⬇ Descargar grupo', fn: async () => {
    try { const p = await call('downloadGroup', channel.chatId, catalog, groupKey); if (p) status('Grupo descargado en ' + p); }
    catch (x) { status(x.message); } } });
  items.push({ label: '🗑 Eliminar', fn: async () => {
    if (await confirmModal('Eliminar', `Se borrarán «${e.title}», sus trozos, preview y ficha del wdcat en Telegram.`)) {
      const r = await call('deleteEntries', channel.chatId, catalog, [e.id]);
      status(r.ok ? 'Eliminado' : 'No se pudo eliminar'); renderGallery(); } } });
  showMenu(items);
}
async function changeCover(e) {
  const p = modal(`<h2>Cambiar portada</h2>
    <p class="muted">Pega una imagen con Ctrl+V, arrástrala aquí o elige un archivo.
      Se guardará embebida en la ficha del wdcat (320 y 720 px) y se verá en el
      otro dispositivo tras Actualizar.</p>
    <div id="coverDrop" style="border:2px dashed var(--muted,#888);border-radius:14px;
      padding:22px;text-align:center">Pega aquí la imagen (Ctrl+V) o suéltala</div>
    <img id="coverPreview" alt="" style="max-width:100%;border-radius:12px;margin-top:12px;display:none">
    <div class="btnrow">
      <button class="btn" id="coverPaste">📋 Pegar del portapapeles</button>
      <label class="btn">🖼 Elegir imagen…
        <input id="coverFile" type="file" accept="image/*" style="display:none"></label>
      <button class="btn primary" id="coverSave" disabled>Guardar portada</button>
      <button class="btn" onclick="_modalClose(null)">Cancelar</button>
    </div>`);
  let blob = null;
  const setBlob = b => {
    if (!b || !String(b.type || '').startsWith('image/')) { status('Eso no es una imagen'); return; }
    if (b.size > 30 * 1024 * 1024) { status('La imagen es demasiado grande (máximo 30 MB)'); return; }
    blob = b;
    const img = $('coverPreview');
    img.src = URL.createObjectURL(b); img.style.display = 'block';
    $('coverSave').disabled = false;
  };
  const onPaste = ev => {
    const item = [...(ev.clipboardData || {}).items || []].find(i => i.type.startsWith('image/'));
    if (item) { ev.preventDefault(); setBlob(item.getAsFile()); }
  };
  document.addEventListener('paste', onPaste);
  $('coverFile').onchange = ev => setBlob(ev.target.files[0]);
  const drop = $('coverDrop');
  drop.ondragover = ev => ev.preventDefault();
  drop.ondrop = ev => { ev.preventDefault(); setBlob(ev.dataTransfer.files[0]); };
  $('coverPaste').onclick = async () => {
    try {
      const items = await navigator.clipboard.read();
      for (const item of items) {
        const type = item.types.find(t => t.startsWith('image/'));
        if (type) { setBlob(await item.getType(type)); return; }
      }
      status('No hay ninguna imagen en el portapapeles');
    } catch (x) { status('No se pudo leer el portapapeles: pega con Ctrl+V o elige un archivo'); }
  };
  $('coverSave').onclick = () => window._modalClose(blob);
  const chosen = await p;
  document.removeEventListener('paste', onPaste);
  if (!chosen) return;
  try {
    const bmp = await createImageBitmap(chosen);
    const make = width => {
      const scale = Math.min(1, width / bmp.width);
      const c = document.createElement('canvas');
      c.width = Math.max(1, Math.round(bmp.width * scale));
      c.height = Math.max(1, Math.round(bmp.height * scale));
      c.getContext('2d').drawImage(bmp, 0, 0, c.width, c.height);
      return c.toDataURL('image/webp', 0.8).split(',')[1];
    };
    const small = make(320), normal = make(720);
    const grp = multimediaGroups(catalog.entries || []).find(g => g.members.some(x => x.id === e.id));
    const targets = grp ? grp.members
      : e.groupId ? catalog.entries.filter(x => x.groupId === e.groupId) : [e];
    for (const t of (targets.length ? targets : [e])) { t.coverSmall = small; t.coverNormal = normal; }
    await pushAndRender('Portada cambiada y guardada en wdcat: se verá en el otro dispositivo tras Actualizar');
  } catch (x) { status('No se pudo guardar la portada: ' + x.message); }
}
async function addToList(entries) {
  catalog.playlists = catalog.playlists || [];
  const names = [...catalog.playlists.map(p => p.name), '＋ Nueva lista…'];
  const i = await chooseModal('Añadir a lista', names);
  if (i === null) return;
  let pl;
  if (i === names.length - 1) {
    const name = await promptModal('Nueva lista', 'Nombre de la lista');
    if (!name) return;
    pl = { id: crypto.randomUUID(), name, entryIds: [] };
    catalog.playlists.push(pl);
  } else pl = catalog.playlists[i];
  for (const e of entries) {
    if (!pl.entryIds.includes(e.id)) pl.entryIds.push(e.id);
    e.playlists = [...new Set([...(e.playlists || []), pl.name])];
  }
  pushAndRender('Añadido a «' + pl.name + '»');
}

let lastPlayInfo = null, lastPlayerError = '';
async function openExternalAuto(e, reason) {
  try {
    const player = await call('externalPlayer', channel.chatId, e);
    status(`${reason} Abierto en ${player} (reproductor externo).`);
    return true;
  } catch (x) {
    status(x.message);
    await modal(`<h2>Reproductor externo</h2><p>${esc(reason)}</p><p>${esc(x.message)}</p>
      <p>En Arch puedes instalar mpv con este comando:</p>
      <p><code>sudo pacman -S mpv</code></p>
      <div class="btnrow"><button class="btn primary" onclick="_modalClose(true)">Entendido</button></div>`);
    return false;
  }
}
async function showDiagnostics() {
  let d = {};
  try { d = await call('diagnostics'); } catch (e) { d = { error: e.message }; }
  const text = [
    'mediatel Linux ' + (d.version || '?') + ' · ' + (d.platform || '') + '/' + (d.arch || ''),
    'Sesión Telegram: ' + JSON.stringify(d.session || {}),
    'Reproductores externos: ' + ((d.players || []).join(', ') || 'ninguno (instala mpv: sudo pacman -S mpv)'),
    'Último archivo: ' + JSON.stringify(d.lastEntry || lastPlayInfo || {}),
    'Códec detectado: ' + JSON.stringify(d.lastCodec || {}),
    'Último error del reproductor interno: ' + (lastPlayerError || '-'),
    'Último error del servidor local: ' + (d.lastServerError || '-'),
    'Último reproductor externo: ' + (d.lastExternal || '-'),
    'Últimos rangos:', ...((d.requests || [])),
  ].join('\n');
  const p = modal(`<h2>🩺 Diagnóstico</h2>
    <p class="muted">Copia este texto y pásalo si la reproducción sigue fallando.</p>
    <textarea id="diagText" rows="16" style="width:100%">${esc(text)}</textarea>
    <div class="btnrow"><button class="btn primary" id="diagCopy">Copiar</button>
    <button class="btn" onclick="_modalClose(null)">Cerrar</button></div>`);
  setTimeout(() => { const b = $('diagCopy'); if (b) b.onclick = async () => {
    try { await navigator.clipboard.writeText($('diagText').value); status('Diagnóstico copiado'); }
    catch (e) { $('diagText').select(); document.execCommand('copy'); status('Diagnóstico copiado'); } }; }, 50);
  return p;
}
async function playEntry(e, queue) {
  playing = e; playQueue = queue || [];
  if (effType(e) === 'video' || effType(e) === 'audio') e.lastPlayedAt = new Date().toISOString().replace(/\.\d+Z$/, 'Z');
  $('player').classList.remove('hidden');
  $('playerTitle').textContent = e.title;
  const video = $('video'), audio = $('audio'), photo = $('photo');
  video.classList.add('hidden'); audio.classList.add('hidden'); photo.classList.add('hidden');
  status('Cargando desde Telegram…');
  try {
    const info = await call('streamUrl', channel.chatId, e);
    lastPlayInfo = info; lastPlayerError = '';
    const media = effType(e) === 'audio' ? audio : effType(e) === 'image' ? photo : video;
    media.classList.remove('hidden');
    if (info.error) { status('No se pudo leer de Telegram: ' + info.error); return; }
    if (info.playable === false && media !== photo) {
      // Códec que Chromium no reproduce (HEVC y compañía): directo
      // al reproductor externo, sin que haya que buscar el botón.
      media.removeAttribute('src');
      await openExternalAuto(e, `Este archivo es ${[info.video, info.audio].filter(Boolean).join(' + ') || 'de un códec no compatible'} y el reproductor interno de Linux no lo reproduce (en Android sí, por hardware).`);
      return;
    }
    media.src = info.url;
    if (media !== photo) {
      let fellBack = false, startedAt = Date.now();
      const fallback = async why => {
        if (fellBack || playing !== e) return; fellBack = true;
        lastPlayerError = why;
        try { media.pause(); } catch (x) {}
        await openExternalAuto(e, why);
      };
      media.onerror = () => fallback('El reproductor interno falló' +
        (info.video ? ` con ${info.video}` : '') + (media.error ? ` (error ${media.error.code})` : '') + '.');
      media.onwaiting = () => status('Cargando desde Telegram…');
      media.onplaying = () => status('');
      media.onloadedmetadata = () => { if (e.positionSec && e.positionSec < (media.duration || 1e9) - 5) media.currentTime = e.positionSec;
        applyTrackPrefs(media, e); };
      media.onended = () => { e.positionSec = 0; savePosition(); nextInQueue(); };
      media.ontimeupdate = () => { e.positionSec = Math.floor(media.currentTime); };
      // Si en 8 segundos no está reproduciendo (cargando sin fin,
      // códec no detectado, GPU…), salto automático al externo.
      setTimeout(() => {
        if (playing === e && !fellBack && media.paused && media.readyState < 3)
          fallback('El reproductor interno se quedó cargando sin reproducir.');
        else if (playing === e && !fellBack && !media.paused && media.currentTime === 0 && Date.now() - startedAt > 8000)
          fallback('El reproductor interno no avanzó.');
      }, 8000);
      try { await media.play(); }
      catch (x) {
        // Autoplay bloqueado no es fallo de códec: queda el play
        // manual; cualquier otro error salta al externo.
        if (x.name !== 'NotAllowedError') await fallback('El reproductor interno no pudo arrancar: ' + x.message);
        else status('Pulsa ▶ para reproducir');
        return;
      }
    }
    status('');
  } catch (x) { status('No se pudo reproducir: ' + x.message); if (effType(e) !== 'image') await openExternalAuto(e, 'No se pudo reproducir dentro: ' + x.message); }
}

// Pistas de audio/subtítulos en el reproductor interno de
// Chromium (Electron): se usan audioTracks/textTracks si el
// contenedor las expone. Chromium no siempre expone las pistas
// incrustadas de un MKV/MP4; en ese caso se dice claramente y
// queda el reproductor externo (mpv/VLC), que sí las elige.
function trackLangName(code) {
  if (!code || code === 'und') return 'Idioma sin indicar';
  try { return new Intl.DisplayNames(['es'], { type: 'language' }).of(code) || code; }
  catch (e) { return code; }
}
function currentMedia() {
  return !$('video').classList.contains('hidden') ? $('video') : $('audio');
}
function applyTrackPrefs(media, e) {
  try {
    const prefs = (S && S.trackPrefs) || {};
    const saved = prefs[e.id] || {};
    const audioLang = saved.audio || (S && S.prefAudioLang) || 'es';
    if (media.audioTracks && media.audioTracks.length > 1) {
      for (let i = 0; i < media.audioTracks.length; i++)
        media.audioTracks[i].enabled = media.audioTracks[i].language === audioLang;
      if (![...media.audioTracks].some(tr => tr.enabled) && media.audioTracks[0])
        media.audioTracks[0].enabled = true;
    }
    if (media.textTracks && media.textTracks.length) {
      const textLang = saved.text !== undefined ? saved.text : (S && S.prefTextLang);
      if (textLang !== undefined && textLang !== null && textLang !== '') {
        for (let i = 0; i < media.textTracks.length; i++)
          media.textTracks[i].mode =
            textLang !== 'off' && media.textTracks[i].language === textLang
              ? 'showing' : 'disabled';
      }
    }
  } catch (x) {}
}
async function chooseTrack(kind) {
  const media = currentMedia();
  if (!playing || !media) { status('Abre primero un vídeo o audio'); return; }
  const isAudio = kind === 'audio';
  const tracks = isAudio ? media.audioTracks : media.textTracks;
  if (!tracks || !tracks.length) {
    await modal(`<h2>${isAudio ? 'Pista de audio' : 'Subtítulos'}</h2>
      <p>El reproductor interno de Linux (Chromium) no expone
      ${isAudio ? 'las pistas de audio' : 'los subtítulos incrustados'}
      de este archivo, así que aquí no se pueden elegir.</p>
      <p class="muted">Con el botón 🖥 se abre en el reproductor externo
      (mpv/VLC), donde sí se eligen idioma y subtítulos. En Android
      el selector 🎧/💬 del reproductor sí funciona con este archivo.</p>
      <div class="btnrow"><button class="btn primary" onclick="_modalClose(true)">Entendido</button></div>`);
    return;
  }
  const labels = [];
  if (!isAudio) labels.push('Desactivados');
  for (let i = 0; i < tracks.length; i++) {
    const tr = tracks[i];
    const active = isAudio ? tr.enabled : tr.mode === 'showing';
    labels.push((active ? '✓ ' : '') + (i + 1) + '. ' +
      (tr.label || trackLangName(tr.language)) +
      (tr.label && tr.language ? ' · ' + trackLangName(tr.language) : '') +
      (tr.kind && tr.kind !== 'main' && tr.kind !== 'subtitles' ? ' · ' + tr.kind : ''));
  }
  const i = await chooseModal(isAudio ? 'Pista de audio' : 'Subtítulos', labels);
  if (i === null) return;
  const prefs = { ...((S && S.trackPrefs) || {}) };
  const saved = { ...(prefs[playing.id] || {}) };
  if (isAudio) {
    for (let j = 0; j < tracks.length; j++) tracks[j].enabled = j === i;
    saved.audio = tracks[i].language || '';
    S = await call('saveSettings', { prefAudioLang: saved.audio,
      trackPrefs: { ...prefs, [playing.id]: saved } });
    status('Audio: ' + labels[i].replace(/^✓ /, ''));
  } else if (i === 0) {
    for (let j = 0; j < tracks.length; j++) tracks[j].mode = 'disabled';
    saved.text = 'off';
    S = await call('saveSettings', { prefTextLang: 'off',
      trackPrefs: { ...prefs, [playing.id]: saved } });
    status('Subtítulos desactivados');
  } else {
    for (let j = 0; j < tracks.length; j++)
      tracks[j].mode = j === i - 1 ? 'showing' : 'disabled';
    saved.text = tracks[i - 1].language || '';
    S = await call('saveSettings', { prefTextLang: saved.text,
      trackPrefs: { ...prefs, [playing.id]: saved } });
    status('Subtítulos: ' + labels[i].replace(/^✓ /, ''));
  }
}
$('audioBtn').onclick = () => chooseTrack('audio');
$('subBtn').onclick = () => chooseTrack('text');
function nextInQueue() {
  const i = playQueue.findIndex(e => playing && e.id === playing.id);
  const next = playQueue.slice(i + 1).find(e => effType(e) === 'video' || effType(e) === 'audio');
  if (next && (listFilter || openGroup)) playEntry(next, playQueue);
}
async function savePosition() {
  if (!channel || !catalog) return;
  try { await call('saveCatalogLocal', channel.chatId, catalog); } catch (e) {}
}
$('playerClose').onclick = async () => {
  for (const id of ['video', 'audio']) { const m = $(id); m.pause(); m.removeAttribute('src'); m.load(); }
  $('player').classList.add('hidden');
  if (document.fullscreenElement) document.exitFullscreen();
  await savePosition();
  try { catalog = await call('pushCatalog', channel.chatId, catalog); } catch (e) {}
  playing = null; renderGallery();
};
$('diagBtn').onclick = showDiagnostics;
$('extBtn').onclick = async () => {
  if (!playing || !channel) return;
  try { status('Abriendo en ' + await call('externalPlayer', channel.chatId, playing) + '…'); }
  catch (x) { status(x.message); }
};
$('fsBtn').onclick = () => {
  const v = $('video').classList.contains('hidden') ? $('player') : $('video');
  if (document.fullscreenElement) document.exitFullscreen(); else v.requestFullscreen();
};
$('back').onclick = () => { if (openGroup) { openGroup = null; renderGallery(); } else renderHome(); };
$('favBtn').onclick = () => { favOnly = !favOnly; renderGallery(); };
$('sortBtn').onclick = async () => {
  const opts = [['recent', 'Últimos agregados'], ['oldest', 'Más antiguos'], ['name', 'Nombre'],
    ['duration', 'Duración'], ['size', 'Tamaño']];
  const i = await chooseModal('Ordenar', opts.map(o => o[1]));
  if (i !== null) { S = await call('saveSettings', { sort: opts[i][0] }); renderGallery(true); }
};
$('searchBtn').onclick = () => {
  const s = $('search');
  s.dataset.open = s.dataset.open === '1' ? '0' : '1';
  if (s.dataset.open === '0') { query = ''; s.value = ''; renderGallery(); }
  header(); if (s.dataset.open === '1') s.focus();
};
let searchTimer = null;
$('search').oninput = e => { query = e.target.value;
  clearTimeout(searchTimer); searchTimer = setTimeout(() => renderGallery(true), 180); };
$('menuBtn').onclick = () => {
  const viewName = { caratula: 'Carátula', galeria: 'Galería', lista: 'Lista', tarjeta: 'Tarjeta' }[S.view || 'caratula'];
  const typeName = { video: 'Vídeo', image: 'Imagen', audio: 'Audio', other: 'Archivos', multimedia: 'Multimedia', all: 'Todo' }[typeFilter];
  showMenu([
    { label: '↻ Actualizar', fn: async () => {
        status('Leyendo wdcat.bin del canal…');
        try { const r = await call('refreshChannel', channel.chatId);
          catalog = r.catalog; status(r.message); renderGallery(); }
        catch (e) { status(e.message); } } },
    { label: '⬆ Subir', fn: uploadFiles },
    { label: selecting ? `☑ Borrar seleccionados (${selected.size})` : '☑ Seleccionar', fn: async () => {
        if (!selecting) { selecting = true; selected.clear(); renderGallery(); status('Toca los archivos y vuelve a ⋮'); return; }
        if (selected.size && await confirmModal('Borrar seleccionados', `Se borrarán ${selected.size} archivos de Telegram y del wdcat.`)) {
          const r = await call('deleteEntries', channel.chatId, catalog, [...selected]);
          status(`${r.ok} borrados${r.fail ? ', ' + r.fail + ' fallaron' : ''}`);
        }
        selecting = false; selected.clear(); renderGallery(); } },
    ...(selecting ? [{ label: '☰ Añadir seleccionados a lista', fn: () =>
        addToList(catalog.entries.filter(e => selected.has(e.id))) }] : []),
    { label: `▦ Vista: ${viewName}`, fn: async () => {
        const opts = [['caratula', 'Carátula'], ['galeria', 'Galería'], ['lista', 'Lista'], ['tarjeta', 'Tarjeta']];
        const i = await chooseModal('Vista', opts.map(o => o[1]));
        if (i !== null) { S = await call('saveSettings', { view: opts[i][0] }); renderGallery(true); } } },
    { label: `🎞 Tipo: ${typeName}`, fn: async () => {
        const opts = [['video', 'Vídeo'], ['image', 'Imagen'], ['audio', 'Audio'], ['other', 'Archivos'], ['multimedia', 'Multimedia'], ['all', 'Todo']];
        const i = await chooseModal('Filtrar por tipo', opts.map(o => o[1]));
        if (i !== null) { typeFilter = opts[i][0]; openGroup = null;
          // La elección queda guardada como tipo del canal: al
          // volver a entrar se aplica igual (Multimedia incluido).
          channel.typeFilter = typeFilter;
          S = await call('saveSettings', { channels: S.channels.map(c =>
            String(c.chatId) === String(channel.chatId)
              ? { ...c, typeFilter } : c) });
          renderGallery(true); } } },
    { label: '☰ Listas', fn: async () => {
        const pls = catalog.playlists || [];
        const i = await chooseModal('Listas', ['Todo el canal', ...pls.map(p => p.name)]);
        if (i !== null) { listFilter = i === 0 ? null : pls[i - 1].id; renderGallery(true); } } },
    { label: '⟳ Sincronizar', fn: async () => {
        try { const r = await call('syncOpen', channel.chatId, catalog, S.firstImageCover);
          status(r.message); renderGallery(); }
        catch (e) { status(e.message); } } },
    { label: (S.firstImageCover ? '☑' : '☐') + ' La primera imagen es la portada', fn: async () => {
        S = await call('saveSettings', { firstImageCover: !S.firstImageCover }); } },
    { label: '🧹 Buscar archivos muertos', fn: async () => {
        try {
          status('Buscando archivos muertos…');
          const dead = await call('findDead', channel.chatId, catalog);
          if (!dead.length) { status('No se encontraron archivos muertos en los mensajes revisados'); return; }
          const list = dead.slice(0, 100).map(d =>
            `• ${esc(d.name)} · ${(d.size / 1048576).toFixed(1)} MB · ${esc(d.date)}`).join('<br>');
          const ok = await modal(`<h2>Archivos muertos (${dead.length})</h2>
            <p class="muted">Mensajes del canal que no están en el wdcat y no se pueden indexar
            (trozos cifrados huérfanos o previews sueltas). Nunca se borra nada referenciado
            por el wdcat ni el propio wdcat.</p><p>${list}${dead.length > 100 ? `<br>… y ${dead.length - 100} más` : ''}</p>
            <div class="btnrow"><button class="btn primary" onclick="_modalClose(true)">Borrar ${dead.length}</button>
            <button class="btn" onclick="_modalClose(false)">Cancelar</button></div>`);
          if (!ok) { status('Cancelado: no se ha borrado nada'); return; }
          const n = await call('deleteDead', channel.chatId, catalog, dead.map(d => d.messageId));
          status(`Borrados ${n} archivos muertos del canal`);
        } catch (e) { status(e.message); } } },
    { label: '🩺 Diagnóstico', fn: showDiagnostics },
    { label: '🖼 Completar portadas', fn: async () => {
        try { const r = await call('completeCovers', channel.chatId, catalog); catalog = r.catalog;
          status(`${r.done} portadas completadas`); renderGallery(); } catch (e) { status(e.message); } } },
  ]);
};
async function captureCover(filePath) {
  // Portada: imagen tal cual o fotograma en el segundo configurado.
  const ext = filePath.split('.').pop().toLowerCase();
  const isImage = ['jpg','jpeg','png','webp','gif','bmp'].includes(ext);
  const isVideo = ['mp4','webm','mov','mkv','avi','ts','m2ts','mpg','mpeg','wmv','flv','ogv'].includes(ext);
  if (!isImage && !isVideo) return { cover: null, duration: 0 };
  const url = await call('localFileUrl', filePath);
  return new Promise(resolve => {
    const done = (cover, duration) => resolve({ cover, duration: duration || 0 });
    if (isImage) {
      const img = new Image();
      img.onload = () => done(canvasJpeg(img, img.naturalWidth, img.naturalHeight), 0);
      img.onerror = () => done(null, 0);
      img.src = url;
    } else {
      const v = document.createElement('video');
      v.muted = true; v.preload = 'metadata';
      v.onloadedmetadata = () => {
        let at = S.captureSec ?? 30;
        if (v.duration && at >= v.duration) at = v.duration / 2;
        v.currentTime = Math.max(0, at);
      };
      v.onseeked = () => done(canvasJpeg(v, v.videoWidth, v.videoHeight), Math.floor(v.duration || 0));
      v.onerror = () => done(null, 0);
      v.src = url;
      setTimeout(() => done(null, Math.floor(v.duration || 0)), 15000);
    }
  });
}
function canvasJpeg(source, w, h) {
  try {
    const scale = Math.min(1, 720 / Math.max(1, w));
    const c = document.createElement('canvas');
    c.width = Math.max(1, Math.round(w * scale)); c.height = Math.max(1, Math.round(h * scale));
    c.getContext('2d').drawImage(source, 0, 0, c.width, c.height);
    return c.toDataURL('image/jpeg', 0.85).split(',')[1];
  } catch (e) { return null; }
}
async function uploadFiles() {
  const files = await call('pickFiles');
  for (let fi = 0; fi < files.length; fi++) {
    const f = files[fi];
    uploadFileInfo = files.length > 1 ? `[${fi + 1}/${files.length}] ` : '';
    const name = f.split('/').pop();
    const dup = (catalog.entries || []).some(e => e.title === name);
    if (dup && !await confirmModal('Posible duplicado', `Ya hay un archivo llamado «${name}» en este canal. ¿Subirlo igualmente?`)) continue;
    try {
      const { cover, duration } = await captureCover(f);
      await call('upload', channel.chatId, catalog, f, cover, duration);
      status('Subido ' + name);
    } catch (e) { status('Error subiendo ' + name + ': ' + e.message); }
  }
  uploadFileInfo = '';
  if (files.length) { const r = await call('loadChannel', channel.chatId); catalog = r.catalog; renderGallery(); }
}
$('settingsBtn').onclick = renderSettings;
async function renderSettings() {
  screen = 'settings'; header();
  const st = await call('tgState');
  const chanRows = S.channels.map((c, i) => `<div class="chanrow" data-i="${i}">
    <input class="cname" value="${esc(c.customName || '')}" placeholder="${esc(c.title)}" title="Nombre mostrado">
    <span class="muted">${esc(c.title)}</span>
    <select class="ctype">${['video','image','audio','other','multimedia','all'].map(t =>
      `<option value="${t}" ${c.typeFilter === t ? 'selected' : ''}>${{video:'Vídeos',image:'Imágenes',audio:'Audios',other:'Archivos',multimedia:'Multimedia',all:'Todo'}[t]}</option>`).join('')}</select>
    <label class="muted">Número máximo de sincronizados
      <input class="cmaxsync" type="number" min="10" max="100000" value="${c.maxSync || 1000}"></label>
    <input class="cpass" type="password" value="${esc(c.password || '')}" placeholder="Contraseña de cifrado propia (vacío = general)">
    <label class="muted"><input type="checkbox" class="caccessOn" ${c.hasAccess ? 'checked' : ''} style="width:auto"> Proteger con contraseña de acceso (sin imagen en inicio)</label>
    <input class="caccessPass" type="password" value="" placeholder="${c.hasAccess ? 'Ya tiene contraseña de acceso: escribe una nueva para cambiarla' : 'Contraseña de acceso a este canal'}">
    <button class="btn ccreate">Crear wdcat vacío</button>
    <button class="btn cfirst" title="Hacer primero (por defecto)">${i === 0 ? '★' : '☆'}</button>
    <button class="btn cuse">Usar</button>
    <button class="btn danger cdel">Quitar</button></div>`).join('');
  $('main').innerHTML = `<div class="settings">
    <h2>Cuenta de Telegram</h2>
    <p class="muted">Estado: ${esc(st.authState)}${st.lastError ? ' · ' + esc(st.lastError) : ''}</p>
    <label>Tipo de dispositivo</label>
    <div class="btnrow" id="deviceTypeRow">
      ${[['movil','Móvil'],['tv','Android TV'],['firetv','Fire TV']].map(([v,label]) =>
        `<button class="btn ${(S.deviceType || 'movil') === v ? 'primary' : ''}" data-device="${v}">${label}</button>`).join('')}
    </div>
    <label>api_id</label><input id="apiId" value="${esc(S.apiId)}">
    <label>api_hash</label><input id="apiHash" type="password" value="${esc(S.apiHash)}">
    <label>Teléfono (con prefijo, ej. +34…)</label><input id="phone" value="${esc(S.phone)}">
    <label>Token del bot de respaldo</label><input id="botToken" type="password" value="${esc(S.botToken)}">
    <div class="btnrow"><button class="btn primary" id="loginBtn">Iniciar sesión</button>
      <button class="btn" id="connectBtn">Conectar</button>
      <button class="btn danger" id="logoutBtn">Cerrar sesión</button></div>
    <h2>Copia cifrada mediatel (.mediatel)</h2>
    <p class="muted">Archivo .mediatel, compatible con las copias .wdfotos de ytdltel/wdFotos
      (por dentro sigue el mismo formato, con app wdFotos, para poder importarla allí).
      Al importar se aplican
      cuenta, canales y ajustes; en Linux la sesión es propia, así que la primera vez te pedirá
      el código de Telegram una vez. Al exportar aparecen tus canales marcados con
      check: desmarca los que no quieras y la copia llevará solo los marcados,
      con sus contraseñas y ajustes por canal.</p>
    <div class="btnrow"><button class="btn primary" id="importBtn">Importar copia</button>
      <button class="btn" id="exportBtn">Exportar copia</button></div>
    <h2>Backup en claro (Markdown)</h2>
    <p class="muted">Descarga un archivo .md en texto plano con canales, credenciales de
      Telegram, sesión y contraseñas guardadas, para guardarlo en local como backup.
      Va en claro: te pedirá confirmación antes de generarlo y no se sube a ningún servidor.</p>
    <div class="btnrow"><button class="btn" id="plainBackupBtn">Descargar backup Markdown en claro</button></div>
    <h2>Canales de destino</h2>
    <p class="muted">El primero ★ es el de por defecto. Cada canal puede tener nombre propio,
      tipo de archivos y contraseña propia; sin contraseña propia usa la general.</p>
    ${chanRows || '<p class="muted">Sin canales todavía.</p>'}
    <div class="btnrow"><button class="btn primary" id="addChan">＋ Añadir canal</button>
      <button class="btn" id="saveChans">Guardar canales</button></div>
    <h2>Cifrado y subida</h2>
    <label>Contraseña de cifrado general</label><input id="genPass" type="password" value="${esc(S.generalPassword)}">
    <label><input type="checkbox" id="encrypt" ${S.encrypt ? 'checked' : ''} style="width:auto"> Cifrar al subir</label>
    <label>Tamaño de troceo (MB)</label><input id="chunkMb" type="number" min="1" max="1900" value="${S.chunkMb || 1}">
    <label>Segundo de captura de preview</label><input id="captureSec" type="number" min="0" max="3600" value="${S.captureSec ?? 30}">
    <h2>Copia wdcat en WebDAV</h2>
    <label>URL de la carpeta WebDAV</label><input id="davUrl" value="${esc(S.webdavUrl)}">
    <label>Usuario</label><input id="davUser" value="${esc(S.webdavUser)}">
    <label>Contraseña</label><input id="davPass" type="password" value="${esc(S.webdavPassword)}">
    <div class="btnrow"><button class="btn primary" id="saveAll">Guardar ajustes</button>
      <button class="btn" id="davRestore">Restaurar wdcat desde WebDAV</button></div>
  </div>`;
  addEyes($('main'));
  const collect = () => ({
    apiId: $('apiId').value.trim(), apiHash: $('apiHash').value.trim(), phone: $('phone').value.trim(),
    botToken: $('botToken').value.trim(), deviceType: S.deviceType || 'movil', generalPassword: $('genPass').value,
    encrypt: $('encrypt').checked, chunkMb: Math.min(1900, Math.max(1, parseInt($('chunkMb').value) || 1)),
    captureSec: Math.min(3600, Math.max(0, parseInt($('captureSec').value) || 0)),
    webdavUrl: $('davUrl').value.trim(), webdavUser: $('davUser').value.trim(), webdavPassword: $('davPass').value,
  });
  const collectChannels = () => [...document.querySelectorAll('.chanrow')].map(row => {
    const c = S.channels[+row.dataset.i];
    return { ...c, customName: row.querySelector('.cname').value.trim(),
      typeFilter: row.querySelector('.ctype').value, maxSync: Math.min(100000, Math.max(10, parseInt(row.querySelector('.cmaxsync').value) || 1000)), password: row.querySelector('.cpass').value,
      accessEnabled: row.querySelector('.caccessOn').checked,
      accessPassword: row.querySelector('.caccessPass').value };
  });
  document.querySelectorAll('#deviceTypeRow [data-device]').forEach(btn => {
    btn.onclick = async () => {
      S = await call('saveSettings', { ...collect(), deviceType: btn.dataset.device, channels: collectChannels() });
      document.body.dataset.device = S.deviceType;
      status('Tipo de dispositivo: ' + btn.textContent + ' (guardado y aplicado)');
      renderSettings();
    };
  });
  $('saveAll').onclick = async () => { S = await call('saveSettings', { ...collect(), channels: collectChannels() }); status('Ajustes guardados'); };
  $('saveChans').onclick = async () => { S = await call('saveSettings', { channels: collectChannels() }); status('Canales guardados'); renderSettings(); };
  $('loginBtn').onclick = async () => {
    S = await call('saveSettings', collect());
    status('Iniciando sesión… te llegará un código a Telegram');
    await call('tgLogin');
  };
  $('connectBtn').onclick = async () => {
    S = await call('saveSettings', collect());
    try { const r = await call('tgConnect'); status(r.ok ? 'Telegram conectado' : 'Sin sesión: pulsa Iniciar sesión'); }
    catch (e) { status(e.message); }
  };
  $('logoutBtn').onclick = async () => { await call('tgLogout'); status('Sesión cerrada'); renderSettings(); };
  $('importBtn').onclick = async () => {
    const file = await call('pickBackup');
    if (!file) return;
    const password = await promptModal('Importar copia', 'Contraseña de la copia', true);
    if (password === null) return;
    try {
      const r = await call('importBackup', file, password);
      S = await call('settings');
      status(`Copia importada: ${r.channels} canales, ${r.entries} fichas. Inicia sesión una vez con el código.`);
      renderSettings();
    } catch (e) { status(e.message); }
  };
  $('exportBtn').onclick = async () => {
    // Guardar antes lo editado en Ajustes: la copia debe llevar
    // la configuración y los canales tal como se ven ahora.
    S = await call('saveSettings', { ...collect(), channels: collectChannels() });
    const sel = await exportModal();
    if (!sel) return;
    try {
      const r = await call('exportBackup', sel.password, sel.ids);
      if (r) status(`Copia .mediatel exportada y verificada en ${r.path} ` +
        `(${r.channels} canal(es), ${r.entries} ficha(s), ${Math.round(r.bytes / 1024)} KB)`);
      else status('Exportación cancelada: no se ha escrito ningún archivo');
    } catch (e) { status('No se pudo exportar: ' + e.message); }
  };
  $('plainBackupBtn').onclick = async () => {
    if (!await confirmModal('⚠️ Backup en claro con secretos',
      'Se generará un archivo Markdown en texto plano con tus canales, credenciales de Telegram ' +
      '(api_id, api_hash, teléfono, token), la sesión y las contraseñas tal como están guardadas ' +
      'en este dispositivo. Cualquiera que lo lea podrá usarlas. Se guardará solo donde tú elijas ' +
      'y no se subirá a Telegram ni a ningún servidor. ¿Seguro que quieres generarlo?')) return;
    try {
      S = await call('saveSettings', { ...collect(), channels: collectChannels() });
      const p = await call('exportPlainBackup');
      if (p) status('Backup Markdown en claro guardado en ' + p + '. Contiene secretos: guárdalo en un sitio seguro.');
    } catch (e) { status(e.message); }
  };
  $('addChan').onclick = async () => {
    try {
      status('Buscando tus canales…');
      const chats = await call('listChats', 200);
      const i = await chooseModal('Añadir canal', chats.map(c => c.title));
      if (i === null) return;
      const c = chats[i];
      if (S.channels.some(x => String(x.chatId) === String(c.chatId))) { status('Ese canal ya está guardado'); return; }
      S = await call('saveSettings', { channels: [...collectChannels(),
        { chatId: String(c.chatId), title: c.title, customName: '', typeFilter: 'video', password: '' }] });
      try {
        const r = await call('loadChannel', String(c.chatId), true);
        status(r.created ? 'Canal añadido: era nuevo y se ha creado su wdcat.bin vacío'
          : r.error || 'Canal añadido');
      } catch (e) { status('Canal añadido (wdcat se creará al entrar, sincronizar o subir)'); }
      renderSettings();
    } catch (e) { status(e.message); }
  };
  document.querySelectorAll('.chanrow').forEach(row => {
    const i = +row.dataset.i;
    row.querySelector('.ccreate').onclick = async () => {
      const c = S.channels[i];
      if (!await confirmModal('Crear wdcat vacío',
        `Se creará un wdcat.bin vacío en «${c.customName || c.title}» solo si aún no tiene uno. Si ya existe, no se pisará.`)) return;
      try { S = await call('saveSettings', { channels: collectChannels() });
        const r = await call('createWdcat', c.chatId); status(r.message); }
      catch (e) { status(e.message); }
    };
    row.querySelector('.cfirst').onclick = async () => {
      const list = collectChannels(); const [c] = list.splice(i, 1); list.unshift(c);
      S = await call('saveSettings', { channels: list }); renderSettings(); };
    row.querySelector('.cuse').onclick = async () => {
      S = await call('saveSettings', { channels: collectChannels() }); openChannel(S.channels[i]); };
    row.querySelector('.cdel').onclick = async () => {
      const list = collectChannels(); list.splice(i, 1);
      S = await call('saveSettings', { channels: list }); status('Canal quitado de guardados (no se borra nada en Telegram)'); renderSettings(); };
  });
  $('davRestore').onclick = async () => {
    if (!S.channels.length) { status('Añade primero un canal'); return; }
    try {
      const cat = await call('webdavRestore', S.channels[0].chatId);
      status(cat ? `wdcat restaurado: ${(cat.entries || []).length} fichas` : 'No hay copia wdcat en WebDAV o falta la URL');
    } catch (e) { status(e.message); }
  };
}
(async () => {
  S = await call('settings');
  document.body.dataset.device = S.deviceType || 'movil';
  await renderHome();
  refreshAuth();
})();
