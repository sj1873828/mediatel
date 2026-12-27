'use strict';
// Portada y duración para la CLI: FFmpeg si está, si no, lo que se
// pueda sin él (imagen tal cual). Autor: Ángel
const fs = require('fs');
const { execFile } = require('child_process');

function run(cmd, args) {
  return new Promise(resolve => {
    execFile(cmd, args, { maxBuffer: 32 * 1024 * 1024 }, (err, stdout) => {
      resolve(err ? null : stdout);
    });
  });
}
async function probeDuration(file) {
  const out = await run('ffprobe', ['-v', 'error', '-show_entries', 'format=duration',
    '-of', 'default=noprint_wrappers=1:nokey=1', file]);
  const d = out ? parseFloat(String(out).trim()) : NaN;
  return Number.isFinite(d) ? Math.floor(d) : 0;
}
async function ffmpegFrame(file, atSec) {
  const args = ['-v', 'error', '-ss', String(Math.max(0, atSec)), '-i', file,
    '-frames:v', '1', '-vf', "scale='min(720,iw)':-2", '-f', 'image2pipe', '-vcodec', 'mjpeg', '-'];
  const out = await new Promise(resolve => {
    execFile('ffmpeg', args, { maxBuffer: 32 * 1024 * 1024, encoding: 'buffer' },
      (err, stdout) => resolve(err || !stdout.length ? null : stdout));
  });
  return out;
}
async function ffmpegEmbedded(file) {
  const args = ['-v', 'error', '-i', file, '-map', '0:v:0', '-frames:v', '1',
    '-vf', "scale='min(720,iw)':-2", '-f', 'image2pipe', '-vcodec', 'mjpeg', '-'];
  return new Promise(resolve => {
    execFile('ffmpeg', args, { maxBuffer: 32 * 1024 * 1024, encoding: 'buffer' },
      (err, stdout) => resolve(err || !stdout.length ? null : stdout));
  });
}
// Devuelve {coverB64, durationSec, aviso} igual que captureCover de
// la interfaz: fotograma en el segundo configurado (30 por defecto),
// o a mitad si el vídeo dura menos.
async function coverAndDuration(file, captureSec, type) {
  const durationSec = (type === 'video' || type === 'audio') ? await probeDuration(file) : 0;
  if (type === 'image') {
    const img = await ffmpegFrame(file, 0);
    if (img) return { coverB64: img.toString('base64'), durationSec: 0, aviso: '' };
    try {
      const raw = fs.readFileSync(file);
      if (raw.length <= 3 * 1024 * 1024) return { coverB64: raw.toString('base64'), durationSec: 0, aviso: '' };
    } catch (e) {}
    return { coverB64: null, durationSec: 0, aviso: 'sin portada (instala ffmpeg para generarla)' };
  }
  if (type === 'video') {
    let at = captureSec ?? 30;
    if (durationSec && at >= durationSec) at = Math.floor(durationSec / 2);
    const img = await ffmpegFrame(file, at);
    if (img) return { coverB64: img.toString('base64'), durationSec, aviso: '' };
    return { coverB64: null, durationSec, aviso: 'sin portada: no se encontró ffmpeg o no pudo capturar el fotograma' };
  }
  if (type === 'audio') {
    const img = await ffmpegEmbedded(file);
    return { coverB64: img ? img.toString('base64') : null, durationSec, aviso: '' };
  }
  return { coverB64: null, durationSec: 0, aviso: '' };
}
module.exports = { coverAndDuration, probeDuration };
