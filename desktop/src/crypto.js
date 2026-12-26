'use strict';
// Formatos compartidos con ytdltel/wdFotos/mediatel Android. Autor: Ángel
const crypto = require('crypto');
const ITER = 120000;
const AAD1 = Buffer.from('wdFotos-telegram-v1');
const AAD2 = Buffer.from('wdFotos-telegram-v2');
const BLOCK = 1048576;
const keyCache = new Map();
function key(password, salt) {
  const id = salt.toString('hex') + ':' + crypto.createHash('sha256').update(password).digest('hex');
  if (!keyCache.has(id)) {
    if (keyCache.size > 64) keyCache.clear();
    keyCache.set(id, crypto.pbkdf2Sync(password, salt, ITER, 32, 'sha256'));
  }
  return keyCache.get(id);
}
const isWdf1 = b => b && b.length >= 4 && b.toString('ascii', 0, 4) === 'WDF1';
const isWdf2 = b => b && b.length >= 4 && b.toString('ascii', 0, 4) === 'WDF2';
function encrypt1(plain, password) {
  const salt = crypto.randomBytes(16), nonce = crypto.randomBytes(12);
  const c = crypto.createCipheriv('aes-256-gcm', key(password, salt), nonce);
  c.setAAD(AAD1);
  return Buffer.concat([Buffer.from('WDF1'), salt, nonce, c.update(plain), c.final(), c.getAuthTag()]);
}
function decrypt1(data, password) {
  if (!isWdf1(data)) throw new Error('No es un archivo cifrado WDF1');
  const body = data.subarray(32);
  const c = crypto.createDecipheriv('aes-256-gcm', key(password, data.subarray(4, 20)), data.subarray(20, 32));
  c.setAAD(AAD1);
  c.setAuthTag(body.subarray(body.length - 16));
  return Buffer.concat([c.update(body.subarray(0, body.length - 16)), c.final()]);
}
function parse2(head, cipherSize = -1) {
  if (!head || head.length < 44 || !isWdf2(head)) throw new Error('No es WDF2');
  const raw = Buffer.from(head.subarray(0, 44));
  const chunk = raw.readUInt32BE(28);
  const make = plainSize => ({
    raw, salt: raw.subarray(4, 20), prefix: raw.subarray(20, 28), chunk, plainSize,
    chunks: plainSize === 0 ? 0 : Math.ceil(plainSize / chunk),
    cipherSize: 44 + plainSize + (plainSize === 0 ? 0 : Math.ceil(plainSize / chunk)) * 16,
    plainLen: i => Math.min(chunk, plainSize - i * chunk),
    cipherOff: i => 44 + i * (chunk + 16),
  });
  let h = make(Number(raw.readBigUInt64BE(32)));
  if (cipherSize > 0 && h.cipherSize !== cipherSize) {
    const alt = make(Number(raw.readBigUInt64BE(36)));
    if (alt.cipherSize === cipherSize) h = alt;
  }
  return h;
}
function cipher2(decrypt, k, h, i, len) {
  const nonce = Buffer.alloc(12); h.prefix.copy(nonce); nonce.writeUInt32BE(i, 8);
  const aad = Buffer.alloc(AAD2.length + 44 + 12);
  AAD2.copy(aad); h.raw.copy(aad, AAD2.length);
  aad.writeBigUInt64BE(BigInt(i), AAD2.length + 44);
  aad.writeUInt32BE(len, AAD2.length + 52);
  const c = decrypt
    ? crypto.createDecipheriv('aes-256-gcm', k, nonce)
    : crypto.createCipheriv('aes-256-gcm', k, nonce);
  c.setAAD(aad);
  return c;
}
function encrypt2(plain, password) {
  const salt = crypto.randomBytes(16), prefix = crypto.randomBytes(8);
  const raw = Buffer.alloc(44);
  raw.write('WDF2', 0, 'ascii'); salt.copy(raw, 4); prefix.copy(raw, 20);
  raw.writeUInt32BE(BLOCK, 28); raw.writeBigUInt64BE(BigInt(plain.length), 32);
  const h = parse2(raw); const k = key(password, salt);
  const out = [raw];
  for (let i = 0; i < h.chunks; i++) {
    const part = plain.subarray(i * BLOCK, i * BLOCK + h.plainLen(i));
    const c = cipher2(false, k, h, i, part.length);
    out.push(c.update(part), c.final(), c.getAuthTag());
  }
  return Buffer.concat(out);
}
class Dec2 {
  constructor(h, password) { this.h = h; this.k = key(password, h.salt); }
  chunk(i, cipher) {
    const len = this.h.plainLen(i);
    const c = cipher2(true, this.k, this.h, i, len);
    c.setAuthTag(cipher.subarray(len, len + 16));
    return Buffer.concat([c.update(cipher.subarray(0, len)), c.final()]);
  }
}
function decrypt2(data, password) {
  const h = parse2(data, data.length); const d = new Dec2(h, password); const out = [];
  for (let i = 0; i < h.chunks; i++) out.push(d.chunk(i, data.subarray(h.cipherOff(i), h.cipherOff(i) + h.plainLen(i) + 16)));
  return Buffer.concat(out);
}
const wdcatEncode = (json, password) =>
  Buffer.concat([Buffer.from('WDCAT'), Buffer.from([1, 0, 0]), encrypt1(Buffer.from(json, 'utf8'), password)]);
function wdcatDecode(data, password) {
  if (!data || data.length <= 8 || data.toString('ascii', 0, 5) !== 'WDCAT') throw new Error('No es wdcat.bin');
  return decrypt1(data.subarray(8), password).toString('utf8');
}
module.exports = { BLOCK, isWdf1, isWdf2, encrypt1, decrypt1, encrypt2, decrypt2, parse2, Dec2, wdcatEncode, wdcatDecode };
