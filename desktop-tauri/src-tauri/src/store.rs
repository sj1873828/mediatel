// Ajustes y catálogos locales: el mismo ~/.config/mediatel que la
// versión Electron (settings.json con secretos sec_* en b64: y
// catalog-<chatId>.json), para compartir configuración, canales,
// contraseñas y sesión entre ambas. Autor: Ángel
use crate::crypto::derive_key;
use crate::msgid::normalize_catalog;
use crate::util::{b64d, b64e, rand_bytes, Res};
use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::path::PathBuf;

const SECRET_KEYS: [&str; 5] = [
    "apiHash",
    "botToken",
    "session",
    "generalPassword",
    "webdavPassword",
];

pub fn data_dir() -> PathBuf {
    if let Ok(d) = std::env::var("MEDIATEL_DATOS") {
        if !d.is_empty() {
            return PathBuf::from(d);
        }
    }
    let config = std::env::var("XDG_CONFIG_HOME")
        .ok()
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            PathBuf::from(std::env::var("HOME").unwrap_or_default()).join(".config")
        });
    config.join("mediatel")
}

fn defaults() -> Value {
    json!({
        "apiId": "", "apiHash": "", "phone": "", "botToken": "",
        "botChatId": "", "session": "", "encrypt": true, "chunkMb": 1,
        "captureSec": 30, "generalPassword": "", "channels": [],
        "webdavUrl": "", "webdavUser": "", "webdavPassword": "",
        "view": "caratula", "sort": "recent", "deviceType": "movil",
        "firstImageCover": false,
        "deviceId": uuid::Uuid::new_v4().to_string(),
        "rawPrefs": {}, "rawSecure": {}
    })
}

pub struct Store {
    pub dir: PathBuf,
    pub settings: Value,
    pub secret_unreadable: bool,
    raw_protected: HashMap<String, String>,
    raw_secure_protected: HashMap<String, String>,
    raw_channel: HashMap<String, (String, String)>, // chatId -> (sec_password, sec_access)
}

fn unprotect(v: &str, unreadable: &mut bool) -> String {
    if v.is_empty() {
        return String::new();
    }
    if let Some(rest) = v.strip_prefix("b64:") {
        return b64d(rest)
            .ok()
            .and_then(|b| String::from_utf8(b).ok())
            .unwrap_or_default();
    }
    if v.starts_with("enc:") {
        // Guardado con el llavero de Electron: aquí no se puede leer.
        // No se pisa al guardar (protect conserva el original); la
        // gráfica Electron 1.0.7+ lo migra a b64: al abrirla una vez.
        *unreadable = true;
    }
    String::new()
}
fn protect(v: &str, raw_old: &str) -> String {
    if v.is_empty() {
        if raw_old.starts_with("enc:") {
            return raw_old.to_string();
        }
        return String::new();
    }
    format!("b64:{}", b64e(v.as_bytes()))
}

impl Store {
    pub fn init(dir: PathBuf) -> Store {
        let _ = std::fs::create_dir_all(&dir);
        // Migración desde carpetas antiguas de Electron, igual que
        // allí: si aquí no hay settings.json, se trae de la primera
        // carpeta antigua que lo tenga.
        if !dir.join("settings.json").exists() {
            if let Some(parent) = dir.parent() {
                for legacy in ["Mediatel", "com.sj1873828.mediatel"] {
                    let legacy = parent.join(legacy);
                    if legacy.join("settings.json").exists() {
                        if let Ok(rd) = std::fs::read_dir(&legacy) {
                            for e in rd.flatten() {
                                let name = e.file_name().to_string_lossy().to_string();
                                if name == "settings.json"
                                    || (name.starts_with("catalog-") && name.ends_with(".json"))
                                {
                                    let _ = std::fs::copy(e.path(), dir.join(&name));
                                }
                            }
                        }
                        break;
                    }
                }
            }
        }
        let mut store = Store {
            dir,
            settings: defaults(),
            secret_unreadable: false,
            raw_protected: HashMap::new(),
            raw_secure_protected: HashMap::new(),
            raw_channel: HashMap::new(),
        };
        store.reload();
        store
    }

    pub fn reload(&mut self) {
        let f = self.dir.join("settings.json");
        let Ok(text) = std::fs::read_to_string(&f) else {
            return;
        };
        let Ok(raw) = serde_json::from_str::<Value>(&text) else {
            return;
        };
        let Some(raw_obj) = raw.as_object() else {
            return;
        };
        let mut settings = defaults();
        let obj = settings.as_object_mut().unwrap();
        for (k, v) in raw_obj {
            obj.insert(k.clone(), v.clone());
        }
        self.secret_unreadable = false;
        self.raw_protected.clear();
        for k in SECRET_KEYS {
            let raw_v = raw_obj
                .get(&format!("sec_{k}"))
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string();
            let decoded = unprotect(&raw_v, &mut self.secret_unreadable);
            self.raw_protected.insert(k.to_string(), raw_v);
            obj.insert(k.to_string(), Value::String(decoded));
            obj.remove(&format!("sec_{k}"));
        }
        // Canales: sec_password/sec_access -> password/accessHash.
        self.raw_channel.clear();
        if let Some(channels) = obj.get_mut("channels").and_then(Value::as_array_mut) {
            for c in channels.iter_mut() {
                if let Some(co) = c.as_object_mut() {
                    let chat_id = chat_id_str(co.get("chatId"));
                    let rp = co
                        .remove("sec_password")
                        .and_then(|v| v.as_str().map(String::from))
                        .unwrap_or_default();
                    let ra = co
                        .remove("sec_access")
                        .and_then(|v| v.as_str().map(String::from))
                        .unwrap_or_default();
                    let pw = unprotect(&rp, &mut self.secret_unreadable);
                    let ah = unprotect(&ra, &mut self.secret_unreadable);
                    co.insert("password".into(), Value::String(pw));
                    co.insert("accessHash".into(), Value::String(ah));
                    self.raw_channel.insert(chat_id, (rp, ra));
                }
            }
        }
        self.raw_secure_protected.clear();
        let mut secure = Map::new();
        if let Some(rs) = raw_obj.get("rawSecure").and_then(Value::as_object) {
            for (k, v) in rs {
                let raw_v = v.as_str().unwrap_or("").to_string();
                let decoded = unprotect(&raw_v, &mut self.secret_unreadable);
                self.raw_secure_protected.insert(k.clone(), raw_v);
                secure.insert(k.clone(), Value::String(decoded));
            }
        }
        obj.insert("rawSecure".into(), Value::Object(secure));
        self.settings = settings;
    }

    pub fn save(&self) -> Res<()> {
        let mut raw = self.settings.clone();
        let obj = raw.as_object_mut().ok_or("ajustes dañados")?;
        for k in SECRET_KEYS {
            let v = obj
                .remove(k)
                .and_then(|v| v.as_str().map(String::from))
                .unwrap_or_default();
            let old = self.raw_protected.get(k).map(String::as_str).unwrap_or("");
            obj.insert(format!("sec_{k}"), Value::String(protect(&v, old)));
        }
        if let Some(channels) = obj.get_mut("channels").and_then(Value::as_array_mut) {
            for c in channels.iter_mut() {
                if let Some(co) = c.as_object_mut() {
                    let chat_id = chat_id_str(co.get("chatId"));
                    let pw = co
                        .remove("password")
                        .and_then(|v| v.as_str().map(String::from))
                        .unwrap_or_default();
                    let ah = co
                        .remove("accessHash")
                        .and_then(|v| v.as_str().map(String::from))
                        .unwrap_or_default();
                    co.remove("accessPassword");
                    co.remove("accessEnabled");
                    co.remove("hasAccess");
                    let (rp, ra) = self
                        .raw_channel
                        .get(&chat_id)
                        .cloned()
                        .unwrap_or_default();
                    co.insert("sec_password".into(), Value::String(protect(&pw, &rp)));
                    co.insert("sec_access".into(), Value::String(protect(&ah, &ra)));
                }
            }
        }
        let mut secure = Map::new();
        if let Some(rs) = obj.get("rawSecure").and_then(Value::as_object).cloned() {
            for (k, v) in rs {
                let old = self
                    .raw_secure_protected
                    .get(&k)
                    .map(String::as_str)
                    .unwrap_or("");
                secure.insert(
                    k,
                    Value::String(protect(v.as_str().unwrap_or(""), old)),
                );
            }
        }
        obj.insert("rawSecure".into(), Value::Object(secure));
        let text = serde_json::to_string_pretty(&raw).map_err(|e| e.to_string())?;
        let path = self.dir.join("settings.json");
        std::fs::write(&path, text).map_err(|e| e.to_string())?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600));
        }
        Ok(())
    }
}

pub fn chat_id_str(v: Option<&Value>) -> String {
    match v {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Number(n)) => n.to_string(),
        _ => String::new(),
    }
}
pub fn get_str<'a>(obj: &'a Value, key: &str) -> &'a str {
    obj.get(key).and_then(Value::as_str).unwrap_or("")
}
pub fn get_i64(obj: &Value, key: &str) -> i64 {
    obj.get(key).and_then(Value::as_i64).unwrap_or(0)
}

impl Store {
    pub fn update(&mut self, patch: Value) -> Res<Value> {
        let Some(patch_obj) = patch.as_object() else {
            return Ok(self.public_settings());
        };
        let mut patch_obj = patch_obj.clone();
        if let Some(channels) = patch_obj.get_mut("channels").and_then(Value::as_array_mut) {
            let old_channels = self
                .settings
                .get("channels")
                .and_then(Value::as_array)
                .cloned()
                .unwrap_or_default();
            for c in channels.iter_mut() {
                if let Some(co) = c.as_object_mut() {
                    let chat_id = chat_id_str(co.get("chatId"));
                    let old = old_channels
                        .iter()
                        .find(|x| chat_id_str(x.get("chatId")) == chat_id);
                    let access_enabled = co.remove("accessEnabled");
                    let access_password = co
                        .remove("accessPassword")
                        .and_then(|v| v.as_str().map(String::from))
                        .unwrap_or_default();
                    co.remove("hasAccess");
                    let mut access_hash = co
                        .get("accessHash")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string();
                    if access_hash.is_empty() {
                        if let Some(old) = old {
                            access_hash = get_str(old, "accessHash").to_string();
                        }
                    }
                    if access_enabled == Some(Value::Bool(false)) {
                        access_hash = String::new();
                    } else if !access_password.is_empty() {
                        access_hash = hash_access(&access_password);
                    }
                    co.insert("accessHash".into(), Value::String(access_hash));
                    // Si la contraseña propia viene vacía pero había
                    // una ilegible (enc:), no pisarla.
                    let pw = co
                        .get("password")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string();
                    if pw.is_empty() {
                        if let Some((rp, _)) = self.raw_channel.get(&chat_id) {
                            if rp.starts_with("enc:") {
                                // protect() lo conservará al guardar.
                            }
                        }
                    }
                }
            }
        }
        let obj = self.settings.as_object_mut().ok_or("ajustes dañados")?;
        for (k, v) in patch_obj {
            obj.insert(k, v);
        }
        self.save()?;
        Ok(self.public_settings())
    }

    pub fn public_settings(&self) -> Value {
        let mut s = self.settings.clone();
        let has_session_pre = !get_str(&s, "session").is_empty();
        if let Some(obj) = s.as_object_mut() {
            obj.remove("rawPrefs");
            obj.remove("rawSecure");
            let has_session = has_session_pre;
            obj.insert(
                "session".into(),
                Value::String(if has_session { "guardada".into() } else { String::new() }),
            );
            if let Some(channels) = obj.get_mut("channels").and_then(Value::as_array_mut) {
                for c in channels.iter_mut() {
                    if let Some(co) = c.as_object_mut() {
                        let ah = co.remove("accessHash").unwrap_or(Value::Null);
                        let has = ah.as_str().map(|v| !v.is_empty()).unwrap_or(false);
                        co.insert("hasAccess".into(), Value::Bool(has));
                    }
                }
            }
        }
        s
    }

    pub fn channels(&self) -> Vec<Value> {
        self.settings
            .get("channels")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default()
    }
    pub fn channel(&self, chat_id: &str) -> Option<Value> {
        self.channels()
            .into_iter()
            .find(|c| chat_id_str(c.get("chatId")) == chat_id)
    }
    pub fn effective_password(&self, chat_id: &str) -> String {
        if let Some(c) = self.channel(chat_id) {
            let pw = get_str(&c, "password");
            if !pw.is_empty() {
                return pw.to_string();
            }
        }
        get_str(&self.settings, "generalPassword").to_string()
    }
    pub fn check_access(&self, chat_id: &str, pass: &str) -> bool {
        let Some(c) = self.channel(chat_id) else {
            return true;
        };
        let hash = get_str(&c, "accessHash");
        if hash.is_empty() {
            return true;
        }
        let parts: Vec<&str> = hash.split(':').collect();
        if parts.len() != 3 || parts[0] != "v1" {
            return false;
        }
        let (Ok(salt), Ok(expected)) = (b64d(parts[1]), b64d(parts[2])) else {
            return false;
        };
        let got = derive_key(pass, &salt);
        expected.len() == got.len()
            && expected
                .iter()
                .zip(got.iter())
                .fold(0u8, |acc, (a, b)| acc | (a ^ b))
                == 0
    }

    fn catalog_file(&self, chat_id: &str) -> PathBuf {
        self.dir.join(format!("catalog-{chat_id}.json"))
    }
    pub fn load_catalog(&self, chat_id: &str) -> Value {
        if let Ok(text) = std::fs::read_to_string(self.catalog_file(chat_id)) {
            if let Ok(mut cat) = serde_json::from_str::<Value>(&text) {
                normalize_catalog(&mut cat);
                return cat;
            }
        }
        json!({"format": "wdcat", "version": 1, "revision": 0,
               "updatedAt": "", "entries": [], "playlists": []})
    }
    pub fn save_catalog(&self, chat_id: &str, cat: &mut Value) -> Res<()> {
        normalize_catalog(cat);
        let text = serde_json::to_string(cat).map_err(|e| e.to_string())?;
        std::fs::write(self.catalog_file(chat_id), text).map_err(|e| e.to_string())
    }
    pub fn tdlib_preserved_dir(&self) -> PathBuf {
        self.dir.join("tdlib-preserved")
    }
}

// Contraseña de acceso al canal: solo verificador PBKDF2 con sal.
pub fn hash_access(pass: &str) -> String {
    let salt = rand_bytes(16);
    let hash = derive_key(pass, &salt);
    format!("v1:{}:{}", b64e(&salt), b64e(&hash))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn ida_y_vuelta_settings() {
        let dir = std::env::temp_dir().join(format!("mediatel-tauri-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut st = Store::init(dir.clone());
        st.update(json!({
            "apiId": "123", "apiHash": "secreto", "session": "1abc",
            "channels": [{"chatId": "-1001", "title": "Canal", "password": "pw",
                          "accessEnabled": true, "accessPassword": "entra"}]
        }))
        .unwrap();
        let raw = std::fs::read_to_string(dir.join("settings.json")).unwrap();
        assert!(!raw.contains("secreto"), "el secreto va en b64:");
        assert!(raw.contains("sec_apiHash"));
        let st2 = Store::init(dir.clone());
        assert_eq!(get_str(&st2.settings, "apiHash"), "secreto");
        assert_eq!(get_str(&st2.settings, "session"), "1abc");
        assert_eq!(st2.effective_password("-1001"), "pw");
        assert!(st2.check_access("-1001", "entra"));
        assert!(!st2.check_access("-1001", "no"));
        let public = st2.public_settings();
        assert_eq!(get_str(&public, "session"), "guardada");
        assert_eq!(public["channels"][0]["hasAccess"], json!(true));
        assert!(public["channels"][0].get("accessHash").is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
