'use strict';
// Backup local en Markdown y texto plano, pedido expresamente
// por Ángel. Contiene secretos en claro: solo se genera tras el
// aviso y la confirmación (interfaz o terminal), se guarda
// donde elija y nunca se sube a ningún servidor. La contraseña
// de acceso a un canal no existe en claro en el dispositivo
// (solo su verificador PBKDF2), así que eso es lo que se anota.
// Autor: Ángel

function pad(n) { return String(n).padStart(2, '0'); }
function fileName(now = new Date()) {
  return `mediatel-backup-${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}` +
    `-${pad(now.getHours())}${pad(now.getMinutes())}.md`;
}
function fence(value) {
  let longest = 0, run = 0;
  for (const ch of String(value)) { if (ch === '`') { run++; longest = Math.max(longest, run); } else run = 0; }
  return '`'.repeat(Math.max(3, longest + 1));
}
function secret(out, label, value) {
  out.push(`- ${label}:`, '');
  if (!value) out.push('  (sin guardar)', '');
  else { const f = fence(value); out.push(f, String(value), f, ''); }
}
function line(out, label, value) {
  const v = value === undefined || value === null || value === '' ? '(sin guardar)' : String(value);
  out.push(`- ${label}: ${v}`);
}

function markdown(s, now = new Date(), version = '1.0.17') {
  const out = [];
  out.push('# Backup de mediatel (Linux)', '');
  out.push('> ⚠️ **Archivo en claro con secretos.** Contiene credenciales de Telegram, la sesión ' +
    'y contraseñas tal como están guardadas en este dispositivo. Guárdalo en un sitio seguro, ' +
    'no lo compartas y no lo subas a Telegram ni a ningún servidor.', '');
  line(out, 'Generado', `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())} ${pad(now.getHours())}:${pad(now.getMinutes())}`);
  line(out, 'Aplicación', `mediatel Linux ${version}`);
  line(out, 'Tipo de dispositivo', s.deviceType || 'movil');
  line(out, 'Id de dispositivo (deviceId)', s.deviceId);
  out.push('', '## Cuenta y credenciales de Telegram', '');
  secret(out, 'api_id', s.apiId);
  secret(out, 'api_hash', s.apiHash);
  secret(out, 'Teléfono', s.phone);
  secret(out, 'Token del bot de respaldo', s.botToken);
  line(out, 'Chat del bot (botChatId)', s.botChatId);
  secret(out, 'Sesión de Telegram (MTProto)', s.session);
  out.push('', '## Cifrado, subida y WebDAV', '');
  line(out, 'Cifrar al subir', s.encrypt ? 'sí' : 'no');
  secret(out, 'Contraseña de cifrado general', s.generalPassword);
  line(out, 'Tamaño de troceo (MB)', s.chunkMb || 1);
  line(out, 'Segundo de captura de preview', s.captureSec ?? 30);
  line(out, 'Vista', s.view);
  line(out, 'Orden', s.sort);
  line(out, 'La primera imagen es la portada', s.firstImageCover ? 'sí' : 'no');
  line(out, 'URL WebDAV', s.webdavUrl);
  line(out, 'Usuario WebDAV', s.webdavUser);
  secret(out, 'Contraseña WebDAV', s.webdavPassword);

  const channels = s.channels || [];
  out.push('', `## Canales guardados (${channels.length})`, '');
  if (!channels.length) out.push('Sin canales guardados.', '');
  channels.forEach((c, i) => {
    out.push(`### ${i + 1}. ${c.customName || c.title || c.chatId}${i === 0 ? ' ★ (por defecto)' : ''}`, '');
    line(out, 'Nombre original en Telegram', c.title);
    line(out, 'Nombre a mostrar', c.customName);
    line(out, 'Id del canal (chatId)', c.chatId);
    line(out, 'Tipo de archivos', c.typeFilter || 'video');
    line(out, 'Número máximo de sincronizados', c.maxSync || 1000);
    if (!c.password) out.push('- Contraseña de cifrado propia: (sin guardar; usa la general)', '');
    else secret(out, 'Contraseña de cifrado propia', c.password);
    if (!c.accessHash) out.push('- Contraseña de acceso: no está protegido', '');
    else {
      out.push('- Contraseña de acceso: protegido. La contraseña en claro no se guarda ' +
        'en el dispositivo, solo este verificador PBKDF2:', '');
      const f = fence(c.accessHash); out.push(f, String(c.accessHash), f, '');
    }
  });

  const known = new Set(['telegram_bot_token', 'telegram_api_id', 'telegram_api_hash',
    'telegram_phone', 'encryption_password_secure', 'encryption_password',
    'mediatel_webdav_password', 'telegram_chat_id']);
  const extra = Object.entries(s.rawSecure || {}).filter(([k, v]) => v && !known.has(k) &&
    !k.startsWith('mediatel_channel_password_') && !k.startsWith('mediatel_channel_access_'));
  if (extra.length) {
    out.push('', '## Otros secretos guardados de copias importadas', '');
    for (const [k, v] of extra) secret(out, k, v);
  }
  if (s.rawPrefs && Object.keys(s.rawPrefs).length) {
    out.push('', '## Otros ajustes guardados de copias importadas', '');
    const text = JSON.stringify(s.rawPrefs, null, 2);
    const f = fence(text); out.push(f, text, f, '');
  }
  out.push('---', 'Autor: Ángel', '');
  return out.join('\n');
}
module.exports = { fileName, markdown };
