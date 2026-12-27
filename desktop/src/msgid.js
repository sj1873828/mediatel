'use strict';
// Identificadores de mensaje en wdcat: el formato común
// (ytdltel/wdFotos, viaClient) guarda el id de TDLib, que es el
// id del servidor desplazado 20 bits (serverId << 20). teleproto
// usa el id del servidor a secas. Sin convertir, un vídeo subido
// desde Linux no se encuentra en el móvil y viceversa, aunque el
// cifrado y la contraseña sean correctos (las portadas van dentro
// de wdcat, por eso se veían en ambos). Autor: Ángel
const SHIFT = 1048576; // 2^20
// ¿Parece ya un id TDLib? Múltiplo de 2^20 y al menos 2^20.
const isTdId = id => Number.isFinite(id) && id >= SHIFT && id % SHIFT === 0;
// A id TDLib (lo que se guarda en wdcat), aceptando ids heredados
// de servidor escritos por Linux <= 1.0.4.
const toTdId = id => { const n = Number(id) || 0; return n === 0 || isTdId(n) ? n : n * SHIFT; };
// A id del servidor (lo que entiende teleproto), aceptando el id
// TDLib guardado por Android/ytdltel y el heredado de Linux.
const toServerId = id => { const n = Number(id) || 0; return isTdId(n) ? n / SHIFT : n; };
// Normaliza una ficha/catálogo a ids TDLib en sitio.
function normalizeEntry(e) {
  if (!e) return e;
  e.originalMessageId = toTdId(e.originalMessageId);
  e.previewMessageId = toTdId(e.previewMessageId);
  for (const p of e.parts || []) p.messageId = toTdId(p.messageId);
  return e;
}
function normalizeCatalog(cat) {
  for (const e of (cat && cat.entries) || []) normalizeEntry(e);
  return cat;
}
module.exports = { SHIFT, isTdId, toTdId, toServerId, normalizeEntry, normalizeCatalog };
