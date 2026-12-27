// Utilidades comunes de mediatel (prueba Tauri/Rust). Autor: Ángel
use base64::{engine::general_purpose::STANDARD, Engine as _};
use std::time::{SystemTime, UNIX_EPOCH};

pub type Res<T> = Result<T, String>;
pub fn err<T>(m: impl Into<String>) -> Res<T> {
    Err(m.into())
}

pub fn b64e(data: &[u8]) -> String {
    STANDARD.encode(data)
}
pub fn b64d(s: &str) -> Res<Vec<u8>> {
    let clean: String = s.chars().filter(|c| !c.is_whitespace()).collect();
    STANDARD.decode(clean).map_err(|e| e.to_string())
}

pub fn hexe(data: &[u8]) -> String {
    data.iter().map(|b| format!("{b:02x}")).collect()
}
pub fn hexd(s: &str) -> Vec<u8> {
    (0..s.len() / 2)
        .filter_map(|i| u8::from_str_radix(&s[i * 2..i * 2 + 2], 16).ok())
        .collect()
}

pub fn rand_bytes(n: usize) -> Vec<u8> {
    use rand::RngCore;
    let mut v = vec![0u8; n];
    rand::rngs::OsRng.fill_bytes(&mut v);
    v
}

// Fecha civil desde días desde epoch (algoritmo de H. Hinnant),
// para no depender de una librería de fechas solo para esto.
fn civil(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

pub fn iso_from_unix(secs: i64) -> String {
    let (y, m, d) = civil(secs.div_euclid(86_400));
    let t = secs.rem_euclid(86_400);
    format!(
        "{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}Z",
        t / 3600,
        (t / 60) % 60,
        t % 60
    )
}
pub fn now_unix() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}
pub fn now_iso() -> String {
    iso_from_unix(now_unix())
}

// Hora local aproximada para nombres de archivo del backup en claro:
// se usa el desplazamiento de TZ si el sistema lo expone vía
// /etc/localtime no es trivial sin librería; se usa UTC y el nombre
// sigue siendo único. La fecha dentro del Markdown también va en UTC
// en esta prueba (en Electron va en hora local).
pub fn local_parts() -> (i64, u32, u32, u32, u32) {
    let secs = now_unix();
    let (y, m, d) = civil(secs.div_euclid(86_400));
    let t = secs.rem_euclid(86_400);
    (y, m, d, (t / 3600) as u32, ((t / 60) % 60) as u32)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn fechas() {
        assert_eq!(iso_from_unix(0), "1970-01-01T00:00:00Z");
        assert_eq!(iso_from_unix(1_767_225_600), "2026-01-01T00:00:00Z");
        assert_eq!(iso_from_unix(1_798_761_600), "2027-01-01T00:00:00Z");
    }
}
