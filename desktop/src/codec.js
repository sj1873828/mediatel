'use strict';
// Detección de códec por la cabecera del archivo, para avisar antes
// de darle al play: el Chromium de Electron reproduce H.264/AAC,
// VP8/VP9, AV1 y Opus/Vorbis, pero no HEVC (H.265) ni MPEG-2/4.
// Autor: Ángel
const VIDEO = [
  ['avc1', 'H.264'], ['avc3', 'H.264'], ['V_MPEG4/ISO/AVC', 'H.264'],
  ['hvc1', 'HEVC'], ['hev1', 'HEVC'], ['V_MPEGH/ISO/HEVC', 'HEVC'],
  ['av01', 'AV1'], ['V_AV1', 'AV1'],
  ['vp09', 'VP9'], ['V_VP9', 'VP9'], ['vp08', 'VP8'], ['V_VP8', 'VP8'],
  ['mp4v', 'MPEG-4'], ['V_MPEG4/ISO/SP', 'MPEG-4'], ['V_MPEG4/ISO/ASP', 'MPEG-4'],
  ['V_MPEG2', 'MPEG-2'], ['V_MS/VFW/FOURCC', 'códec de Windows'],
];
const AUDIO = [
  ['mp4a', 'AAC'], ['A_AAC', 'AAC'], ['Opus', 'Opus'], ['A_OPUS', 'Opus'],
  ['A_VORBIS', 'Vorbis'], ['ac-3', 'AC-3'], ['A_AC3', 'AC-3'],
  ['ec-3', 'E-AC-3'], ['A_EAC3', 'E-AC-3'], ['A_DTS', 'DTS'],
  ['A_FLAC', 'FLAC'], ['fLaC', 'FLAC'], ['A_MPEG/L3', 'MP3'],
];
const PLAYABLE_VIDEO = new Set(['H.264', 'VP9', 'VP8', 'AV1']);
const PLAYABLE_AUDIO = new Set(['AAC', 'Opus', 'Vorbis', 'FLAC', 'MP3']);
function find(head, table) {
  const text = head.toString('latin1');
  for (const [mark, name] of table) if (text.includes(mark)) return name;
  return null;
}
function sniff(head, entry = {}) {
  if (!head || !head.length) return { video: null, audio: null, playable: null };
  const video = find(head, VIDEO);
  const audio = find(head, AUDIO);
  let playable = null;
  if (video) playable = PLAYABLE_VIDEO.has(video) && (!audio || PLAYABLE_AUDIO.has(audio));
  else if (audio && entry.type === 'audio') playable = PLAYABLE_AUDIO.has(audio);
  return { video, audio, playable };
}
// Cabeza y cola: en muchos MP4 el moov (con el códec) va al final.
async function sniffEntry(readRange, entry = {}) {
  const size = entry.size || 0;
  const head = await readRange(0, Math.min(1024 * 1024, size || 1024 * 1024));
  let info = sniff(head, entry);
  if (info.playable === null && size > 1024 * 1024) {
    const tailLen = Math.min(2 * 1024 * 1024, size);
    const t = sniff(await readRange(size - tailLen, tailLen), entry);
    if (t.video || t.audio) info = t;
  }
  return info;
}
module.exports = { sniff, sniffEntry };
