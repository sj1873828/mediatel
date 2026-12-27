'use strict';
// Servidor local de rangos para reproducir en streaming. Autor: Ángel
// Chromium abre rangos abiertos (bytes=0-) y los cancela al buscar
// metadatos o saltar: cada respuesta se limita a MAX_RESPONSE y se
// aborta en cuanto el cliente cierra, para no seguir descargando de
// Telegram un archivo que ya nadie está leyendo (eso saturaba las
// descargas y el play no arrancaba).
const MAX_RESPONSE = 4 * 1024 * 1024;
const CHUNK = 1024 * 1024;

async function serveRange(req, res, total, mime, read, options = {}) {
  const maxResponse = options.maxResponse || MAX_RESPONSE;
  if (!total || total <= 0) { res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' }); return res.end('Sin tamaño en el catálogo'); }
  let start = 0, end = total - 1, status = 200;
  const range = req.headers.range;
  if (range) {
    const m = /^bytes=(\d*)-(\d*)$/.exec(range.trim());
    if (!m || (!m[1] && !m[2])) { res.writeHead(416, { 'Content-Range': `bytes */${total}` }); return res.end(); }
    if (m[1]) start = parseInt(m[1], 10);
    if (m[2]) end = Math.min(parseInt(m[2], 10), total - 1);
    if (!m[1] && m[2]) { start = Math.max(0, total - parseInt(m[2], 10)); end = total - 1; }
    status = 206;
  }
  if (start > end || start >= total) { res.writeHead(416, { 'Content-Range': `bytes */${total}` }); return res.end(); }
  // Respuesta acotada: el reproductor pide el siguiente rango solo.
  if (end - start + 1 > maxResponse) { end = start + maxResponse - 1; status = 206; }
  const headers = {
    'Content-Type': mime, 'Accept-Ranges': 'bytes',
    'Content-Length': end - start + 1, 'Cache-Control': 'no-store',
    ...(status === 206 ? { 'Content-Range': `bytes ${start}-${end}/${total}` } : {}),
  };
  if (req.method === 'HEAD') { res.writeHead(status, headers); return res.end(); }
  const ac = new AbortController();
  let closed = false;
  req.on('close', () => { closed = true; ac.abort(); });
  res.on('close', () => { closed = true; ac.abort(); });
  // Primer trozo antes de cabeceras: si Telegram o el descifrado
  // fallan, el reproductor recibe un error claro, no un 206 truncado
  // que se queda esperando para siempre.
  let first;
  try {
    first = await read(start, Math.min(CHUNK, end - start + 1), ac.signal);
  } catch (e) {
    if (closed) return;
    res.writeHead(502, { 'Content-Type': 'text/plain; charset=utf-8' });
    return res.end('No se pudo leer de Telegram: ' + (e.message || e));
  }
  if (closed) return;
  if (!first.length) { res.writeHead(502, { 'Content-Type': 'text/plain; charset=utf-8' }); return res.end('Telegram no devolvió datos'); }
  res.writeHead(status, headers);
  let pos = start;
  let buf = first;
  try {
    while (pos <= end && !closed) {
      if (!buf.length) break;
      const slice = buf.subarray(0, Math.min(buf.length, end - pos + 1));
      if (!res.write(slice)) {
        await new Promise(resolve => {
          const done = () => { res.off('drain', done); res.off('close', done); resolve(); };
          res.once('drain', done); res.once('close', done);
        });
      }
      pos += slice.length;
      if (pos > end || closed) break;
      buf = await read(pos, Math.min(CHUNK, end - pos + 1), ac.signal);
    }
  } catch (e) {
    // A mitad de respuesta ya no se puede cambiar el estado: se corta
    // la conexión para que el reproductor reintente el rango.
    if (!closed) res.destroy(e);
    return;
  }
  if (!closed) res.end();
}
module.exports = { serveRange, MAX_RESPONSE };
