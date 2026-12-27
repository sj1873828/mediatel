// Formatos compartidos con ytdltel/wdFotos/mediatel Android y con
// la versión Electron (desktop/src/crypto.js): WDF1, WDF2 por
// bloques de 1 MiB y wdcat.bin. PBKDF2-HMAC-SHA256 120000,
// AES-256-GCM. Autor: Ángel
use crate::util::{rand_bytes, Res};
use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use hmac::Hmac;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::sync::Mutex;

pub const ITER: u32 = 120_000;
pub const BLOCK: usize = 1_048_576;
const AAD1: &[u8] = b"wdFotos-telegram-v1";
const AAD2: &[u8] = b"wdFotos-telegram-v2";

static KEY_CACHE: Mutex<Option<HashMap<String, [u8; 32]>>> = Mutex::new(None);

pub fn derive_key(password: &str, salt: &[u8]) -> [u8; 32] {
    let id = format!(
        "{}:{:x}",
        crate::util::hexe(salt),
        Sha256::digest(password.as_bytes())
    );
    let mut guard = KEY_CACHE.lock().unwrap();
    let cache = guard.get_or_insert_with(HashMap::new);
    if let Some(k) = cache.get(&id) {
        return *k;
    }
    if cache.len() > 64 {
        cache.clear();
    }
    let mut k = [0u8; 32];
    pbkdf2::pbkdf2::<Hmac<Sha256>>(password.as_bytes(), salt, ITER, &mut k)
        .expect("pbkdf2 con salida de 32 bytes");
    cache.insert(id, k);
    k
}

pub fn is_wdf1(b: &[u8]) -> bool {
    b.len() >= 4 && &b[0..4] == b"WDF1"
}
pub fn is_wdf2(b: &[u8]) -> bool {
    b.len() >= 4 && &b[0..4] == b"WDF2"
}

fn cipher(key: &[u8; 32]) -> Aes256Gcm {
    Aes256Gcm::new_from_slice(key).expect("clave de 32 bytes")
}

pub fn encrypt1(plain: &[u8], password: &str) -> Vec<u8> {
    let salt = rand_bytes(16);
    let nonce = rand_bytes(12);
    let ct = cipher(&derive_key(password, &salt))
        .encrypt(
            Nonce::from_slice(&nonce),
            Payload { msg: plain, aad: AAD1 },
        )
        .expect("cifrado WDF1");
    let mut out = Vec::with_capacity(32 + ct.len());
    out.extend_from_slice(b"WDF1");
    out.extend_from_slice(&salt);
    out.extend_from_slice(&nonce);
    out.extend_from_slice(&ct);
    out
}

pub fn decrypt1(data: &[u8], password: &str) -> Res<Vec<u8>> {
    if !is_wdf1(data) || data.len() < 32 + 16 {
        return Err("No es un archivo cifrado WDF1".into());
    }
    cipher(&derive_key(password, &data[4..20]))
        .decrypt(
            Nonce::from_slice(&data[20..32]),
            Payload { msg: &data[32..], aad: AAD1 },
        )
        .map_err(|_| "No se pudo descifrar (contraseña incorrecta o archivo dañado)".to_string())
}

// Cabecera WDF2 de 44 bytes: "WDF2" + sal(16) + prefijo nonce(8)
// + tamaño de bloque u32BE + tamaño en claro u64BE. Hay archivos
// antiguos con el tamaño desplazado 4 bytes; si el tamaño cifrado
// conocido no cuadra, se prueba la lectura alternativa, igual que
// en Electron.
#[derive(Clone)]
pub struct Head2 {
    pub raw: [u8; 44],
    pub salt: [u8; 16],
    pub prefix: [u8; 8],
    pub chunk: usize,
    pub plain_size: u64,
}
impl Head2 {
    pub fn chunks(&self) -> u64 {
        if self.plain_size == 0 {
            0
        } else {
            self.plain_size.div_ceil(self.chunk as u64)
        }
    }
    pub fn cipher_size(&self) -> u64 {
        44 + self.plain_size + self.chunks() * 16
    }
    pub fn plain_len(&self, i: u64) -> usize {
        let rest = self.plain_size - i * self.chunk as u64;
        rest.min(self.chunk as u64) as usize
    }
    pub fn cipher_off(&self, i: u64) -> u64 {
        44 + i * (self.chunk as u64 + 16)
    }
}

pub fn parse2(head: &[u8], cipher_size: i64) -> Res<Head2> {
    if head.len() < 44 || !is_wdf2(head) {
        return Err("No es WDF2".into());
    }
    let mut raw = [0u8; 44];
    raw.copy_from_slice(&head[0..44]);
    let chunk = u32::from_be_bytes(raw[28..32].try_into().unwrap()) as usize;
    if chunk == 0 {
        return Err("WDF2 con bloque de tamaño cero".into());
    }
    let make = |plain_size: u64| Head2 {
        raw,
        salt: raw[4..20].try_into().unwrap(),
        prefix: raw[20..28].try_into().unwrap(),
        chunk,
        plain_size,
    };
    let mut h = make(u64::from_be_bytes(raw[32..40].try_into().unwrap()));
    if cipher_size > 0 && h.cipher_size() != cipher_size as u64 {
        let alt = make(u64::from_be_bytes(raw[36..44].try_into().unwrap()));
        if alt.cipher_size() == cipher_size as u64 {
            h = alt;
        }
    }
    Ok(h)
}

fn aad2(h: &Head2, i: u64, len: usize) -> Vec<u8> {
    let mut aad = Vec::with_capacity(AAD2.len() + 44 + 12);
    aad.extend_from_slice(AAD2);
    aad.extend_from_slice(&h.raw);
    aad.extend_from_slice(&i.to_be_bytes());
    aad.extend_from_slice(&(len as u32).to_be_bytes());
    aad
}
fn nonce2(h: &Head2, i: u64) -> [u8; 12] {
    let mut n = [0u8; 12];
    n[0..8].copy_from_slice(&h.prefix);
    n[8..12].copy_from_slice(&(i as u32).to_be_bytes());
    n
}

pub fn encrypt2(plain: &[u8], password: &str) -> Vec<u8> {
    let salt = rand_bytes(16);
    let prefix = rand_bytes(8);
    let mut raw = [0u8; 44];
    raw[0..4].copy_from_slice(b"WDF2");
    raw[4..20].copy_from_slice(&salt);
    raw[20..28].copy_from_slice(&prefix);
    raw[28..32].copy_from_slice(&(BLOCK as u32).to_be_bytes());
    raw[32..40].copy_from_slice(&(plain.len() as u64).to_be_bytes());
    let h = parse2(&raw, -1).expect("cabecera recién creada");
    let c = cipher(&derive_key(password, &salt));
    let mut out = Vec::with_capacity(h.cipher_size() as usize);
    out.extend_from_slice(&raw);
    for i in 0..h.chunks() {
        let start = (i as usize) * BLOCK;
        let part = &plain[start..start + h.plain_len(i)];
        let ct = c
            .encrypt(
                Nonce::from_slice(&nonce2(&h, i)),
                Payload { msg: part, aad: &aad2(&h, i, part.len()) },
            )
            .expect("cifrado WDF2");
        out.extend_from_slice(&ct);
    }
    out
}

pub struct Dec2 {
    pub h: Head2,
    key: [u8; 32],
}
impl Dec2 {
    pub fn new(h: Head2, password: &str) -> Self {
        let key = derive_key(password, &h.salt);
        Self { h, key }
    }
    pub fn chunk(&self, i: u64, cipher_bytes: &[u8]) -> Res<Vec<u8>> {
        let len = self.h.plain_len(i);
        if cipher_bytes.len() < len + 16 {
            return Err("Trozo WDF2 truncado".into());
        }
        cipher(&self.key)
            .decrypt(
                Nonce::from_slice(&nonce2(&self.h, i)),
                Payload {
                    msg: &cipher_bytes[..len + 16],
                    aad: &aad2(&self.h, i, len),
                },
            )
            .map_err(|_| {
                "No se pudo descifrar un bloque (contraseña incorrecta o archivo dañado)"
                    .to_string()
            })
    }
}

pub fn decrypt2(data: &[u8], password: &str) -> Res<Vec<u8>> {
    let h = parse2(data, data.len() as i64)?;
    let d = Dec2::new(h.clone(), password);
    let mut out = Vec::with_capacity(h.plain_size as usize);
    for i in 0..h.chunks() {
        let off = h.cipher_off(i) as usize;
        out.extend_from_slice(&d.chunk(i, &data[off..off + h.plain_len(i) + 16])?);
    }
    Ok(out)
}

pub fn wdcat_encode(json: &str, password: &str) -> Vec<u8> {
    let mut out = Vec::new();
    out.extend_from_slice(b"WDCAT");
    out.extend_from_slice(&[1, 0, 0]);
    out.extend_from_slice(&encrypt1(json.as_bytes(), password));
    out
}
pub fn wdcat_decode(data: &[u8], password: &str) -> Res<String> {
    if data.len() <= 8 || &data[0..5] != b"WDCAT" {
        return Err("No es wdcat.bin".into());
    }
    let plain = decrypt1(&data[8..], password)?;
    String::from_utf8(plain).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::util::hexd;
    // Vectores generados con desktop/src/crypto.js (Electron).
    #[test]
    fn compat_electron() {
        let plain = hexd("686f6c6120776463617420c3a1c3a920313233");
        let wdf1 = hexd("5744463121304e697f85ce3d8d91f0ca83757c48f43e845fb1d95ec3a83b58ed596a4dea16e0153f8fd98da6fd6acfccaade8d11999cb618cc0e0d9ba3ad00a4ec30f4");
        assert_eq!(decrypt1(&wdf1, "clave-prueba").unwrap(), plain);
        assert!(decrypt1(&wdf1, "otra").is_err());
        let wdcat = hexd("5744434154010000574446317c8e5e30ba2dcbe307909d74957303bb73f1eeecb5a72f5840a92d6152ce2ad8acfde03e1fa78069134721e53ea828992853d91bff0f93883d8fd83590b64f07648a5d99f15f18b2d932c4");
        assert_eq!(
            wdcat_decode(&wdcat, "clave-prueba").unwrap(),
            "{\"format\":\"wdcat\",\"revision\":3}"
        );
    }
    #[test]
    fn ida_y_vuelta() {
        let big = vec![7u8; BLOCK + 100];
        let enc = encrypt2(&big, "clave-prueba");
        assert_eq!(enc.len(), 44 + big.len() + 32);
        assert_eq!(decrypt2(&enc, "clave-prueba").unwrap(), big);
        assert_eq!(
            decrypt1(&encrypt1(b"hola", "x"), "x").unwrap(),
            b"hola".to_vec()
        );
        assert_eq!(encrypt2(&[], "x").len(), 44);
        assert_eq!(decrypt2(&encrypt2(&[], "x"), "x").unwrap().len(), 0);
    }
}
