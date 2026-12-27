// Identificadores de mensaje en wdcat: el formato común
// (ytdltel/wdFotos, viaClient) guarda el id de TDLib, que es el
// id del servidor desplazado 20 bits (serverId << 20). teleproto y
// grammers usan el id del servidor a secas. Sin convertir, un vídeo
// subido desde Linux no se encuentra en el móvil y viceversa.
// Autor: Ángel
use serde_json::Value;

pub const SHIFT: i64 = 1_048_576; // 2^20

pub fn is_td_id(id: i64) -> bool {
    id >= SHIFT && id % SHIFT == 0
}
pub fn to_td_id(id: i64) -> i64 {
    if id == 0 || is_td_id(id) {
        id
    } else {
        id * SHIFT
    }
}
pub fn to_server_id(id: i64) -> i64 {
    if is_td_id(id) {
        id / SHIFT
    } else {
        id
    }
}

fn norm_field(obj: &mut serde_json::Map<String, Value>, key: &str) {
    if let Some(v) = obj.get(key).and_then(Value::as_i64) {
        obj.insert(key.into(), Value::from(to_td_id(v)));
    }
}
pub fn normalize_entry(e: &mut Value) {
    if let Some(obj) = e.as_object_mut() {
        norm_field(obj, "originalMessageId");
        norm_field(obj, "previewMessageId");
        if let Some(parts) = obj.get_mut("parts").and_then(Value::as_array_mut) {
            for p in parts {
                if let Some(po) = p.as_object_mut() {
                    norm_field(po, "messageId");
                }
            }
        }
    }
}
pub fn normalize_catalog(cat: &mut Value) {
    if let Some(entries) = cat.get_mut("entries").and_then(Value::as_array_mut) {
        for e in entries {
            normalize_entry(e);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn ids() {
        assert_eq!(to_td_id(42), 42 * SHIFT);
        assert_eq!(to_td_id(42 * SHIFT), 42 * SHIFT);
        assert_eq!(to_server_id(42 * SHIFT), 42);
        assert_eq!(to_server_id(42), 42);
        assert_eq!(to_td_id(0), 0);
    }
}
