// Autor: Ángel
// Copia mediatel (.mediatel/.wdfotos): zip cifrado WDF1 con
// meta.json, wdfotos_telegram.json y tdlib/**, idéntica a
// Electron/Android. Y backup Markdown en claro (solo tras aviso).
use crate::crypto::{decrypt1, encrypt1, is_wdf1};
use crate::msgid::normalize_entry;
use crate::service::type_of;
use crate::store::{chat_id_str, get_i64, get_str};
use crate::util::{local_parts, Res};
use crate::App;
use serde_json::{json, Map, Value};
use std::io::{Cursor, Read, Write};

fn history_entries(app: &App) -> Vec<Value> {
    let s = app.settings_snapshot();
    let mut out = Vec::new();
    for ch in app.channels() {
        let chat_id = chat_id_str(ch.get("chatId"));
        let cat = app.load_catalog(&chat_id);
        for e in cat.get("entries").and_then(Value::as_array).cloned().unwrap_or_default() {
            out.push(json!({
                "key": e["id"], "localId": e["id"], "name": e["title"],
                "date": e["uploadedAt"], "uploadedAt": e["uploadedAt"],
                "deviceId": s["deviceId"], "deviceName": "mediatel",
                "encrypted": e.get("encrypted").cloned().unwrap_or(json!(false)),
                "topicId": null, "size": e["size"],
                "mimeType": e.get("mimeType").cloned().unwrap_or(Value::Null),
                "originalMessageId": e.get("originalMessageId").cloned().unwrap_or(Value::Null),
                "originalFileId": null, "originalFileUniqueId": null,
                "previewMessageId": e.get("previewMessageId").cloned().unwrap_or(Value::Null),
                "previewFileId": null,
                "remoteName": e.get("parts").and_then(Value::as_array)
                    .and_then(|p| p.first()).map(|p| p["remoteName"].clone())
                    .unwrap_or(Value::Null),
                "chatId": chat_id.parse::<i64>().map(Value::from)
                    .unwrap_or_else(|_| Value::String(chat_id.clone())),
                "chatTitle": ch["title"], "thumbFile": null,
                "viaClient": e.get("viaClient") != Some(&Value::Bool(false)),
                "tags": e.get("tags").and_then(Value::as_array)
                    .map(|t| t.iter().filter_map(Value::as_str)
                        .collect::<Vec<_>>().join(",")).unwrap_or_default(),
                "userText": e.get("userText").cloned().unwrap_or(json!("")),
                "format": e.get("format").cloned().unwrap_or(Value::Null),
                "streaming": e.get("streaming").cloned().unwrap_or(json!(false)),
                "parts": e.get("parts").cloned().unwrap_or(json!([])),
                "partSizeMb": e.get("chunkMb").cloned().unwrap_or(json!(1)),
                "artist": e.get("artist").cloned().unwrap_or(Value::Null),
                "durationSec": e.get("durationSec").cloned().unwrap_or(json!(0)),
                "favorite": e.get("favorite").cloned().unwrap_or(json!(false)),
                "positionSec": e.get("positionSec").cloned().unwrap_or(json!(0)),
                "playlists": e.get("playlists").cloned().unwrap_or(json!([])),
                "groupId": e.get("groupId").cloned().unwrap_or(Value::Null),
                "groupTitle": e.get("groupTitle").cloned().unwrap_or(Value::Null),
                "coverSmall": e.get("coverSmall").cloned().unwrap_or(Value::Null),
                "coverNormal": e.get("coverNormal").cloned().unwrap_or(Value::Null),
            }));
        }
    }
    out
}

pub fn collect_meta(app: &App) -> Value {
    let s = app.settings_snapshot();
    let channels = app.channels();
    let mut prefs = s.get("rawPrefs").and_then(Value::as_object).cloned().unwrap_or_default();
    let mut put = |prefs: &mut Map<String, Value>, k: &str, t: &str, v: Value| {
        prefs.insert(k.into(), json!({"t": t, "v": v}));
    };
    let first = channels.first().cloned().unwrap_or(Value::Null);
    put(&mut prefs, "wd_telegram_target_chat_id", "s",
        json!(chat_id_str(first.get("chatId"))));
    put(&mut prefs, "wd_telegram_target_chat_title", "s",
        json!(get_str(&first, "title")));
    put(&mut prefs, "wd_telegram_encrypt", "b",
        json!(s.get("encrypt").and_then(Value::as_bool).unwrap_or(true)));
    put(&mut prefs, "wd_device_id", "s", s["deviceId"].clone());
    let chans: Vec<Value> = channels.iter().map(|c| json!({
        "chatId": chat_id_str(c.get("chatId")).parse::<i64>().map(Value::from)
            .unwrap_or_else(|_| c["chatId"].clone()),
        "title": c["title"],
        "customName": c.get("customName").cloned().unwrap_or(json!("")),
        "typeFilter": c.get("typeFilter").cloned().unwrap_or(json!("video")),
        "maxSync": c.get("maxSync").cloned().unwrap_or(json!(1000)),
    })).collect();
    put(&mut prefs, "mediatel_channels", "s",
        json!(serde_json::to_string(&chans).unwrap_or_default()));
    put(&mut prefs, "mediatel_chunk_mb", "i",
        s.get("chunkMb").cloned().unwrap_or(json!(1)));
    put(&mut prefs, "mediatel_capture_sec", "i",
        s.get("captureSec").cloned().unwrap_or(json!(30)));
    put(&mut prefs, "mediatel_webdav_url", "s", json!(get_str(&s, "webdavUrl")));
    put(&mut prefs, "mediatel_webdav_user", "s", json!(get_str(&s, "webdavUser")));
    let mut secure = Map::new();
    if let Some(rs) = s.get("rawSecure").and_then(Value::as_object) {
        for (k, v) in rs {
            if !v.as_str().unwrap_or("").is_empty()
                && !k.starts_with("mediatel_channel_password_")
                && !k.starts_with("mediatel_channel_access_") {
                secure.insert(k.clone(), v.clone());
            }
        }
    }
    for c in &channels {
        let id = chat_id_str(c.get("chatId"));
        if !get_str(c, "password").is_empty() {
            secure.insert(format!("mediatel_channel_password_{id}"),
                json!(get_str(c, "password")));
        }
        if !get_str(c, "accessHash").is_empty() {
            secure.insert(format!("mediatel_channel_access_{id}"),
                json!(get_str(c, "accessHash")));
        }
    }
    let mut put_secure = |k: &str, v: &str| {
        if !v.is_empty() { secure.insert(k.into(), json!(v)); }
    };
    put_secure("telegram_bot_token", get_str(&s, "botToken"));
    let api_id = match s.get("apiId") {
        Some(Value::Number(n)) => n.to_string(),
        _ => get_str(&s, "apiId").to_string(),
    };
    put_secure("telegram_api_id", &api_id);
    put_secure("telegram_api_hash", get_str(&s, "apiHash"));
    put_secure("telegram_phone", get_str(&s, "phone"));
    put_secure("encryption_password_secure", get_str(&s, "generalPassword"));
    put_secure("mediatel_webdav_password", get_str(&s, "webdavPassword"));
    put_secure("telegram_chat_id", get_str(&s, "botChatId"));
    json!({"app": "wdFotos", "kind": "full-backup", "version": 1,
        "appVersion": format!("mediatel-tauri-{}", crate::VERSION),
        "prefs": prefs, "secure": secure})
}

pub fn export_bytes(app: &App, password: &str) -> Res<Vec<u8>> {
    let mut zip = zip::ZipWriter::new(Cursor::new(Vec::new()));
    let opts = zip::write::SimpleFileOptions::default();
    let mut add = |zip: &mut zip::ZipWriter<Cursor<Vec<u8>>>, name: &str, data: &[u8]|
        -> Res<()> {
        zip.start_file(name, opts).map_err(|e| e.to_string())?;
        zip.write_all(data).map_err(|e| e.to_string())
    };
    add(&mut zip, "meta.json",
        serde_json::to_string(&collect_meta(app)).unwrap().as_bytes())?;
    add(&mut zip, "wdfotos_telegram.json", serde_json::to_string(&json!({
        "app": "wdFotos", "kind": "telegram-history", "version": 1,
        "entries": history_entries(app),
    })).unwrap().as_bytes())?;
    let td = app.with_store(|s| s.tdlib_preserved_dir());
    fn walk(dir: &std::path::Path, rel: &str, out: &mut Vec<(String, Vec<u8>)>) {
        if let Ok(rd) = std::fs::read_dir(dir) {
            for e in rd.flatten() {
                let name = e.file_name().to_string_lossy().to_string();
                let r = if rel.is_empty() { name } else { format!("{rel}/{name}") };
                if e.path().is_dir() {
                    walk(&e.path(), &r, out);
                } else if let Ok(bytes) = std::fs::read(e.path()) {
                    out.push((r, bytes));
                }
            }
        }
    }
    let mut tdlib = Vec::new();
    walk(&td, "", &mut tdlib);
    for (rel, bytes) in tdlib {
        add(&mut zip, &format!("tdlib/{rel}"), &bytes)?;
    }
    let buf = zip.finish().map_err(|e| e.to_string())?.into_inner();
    Ok(encrypt1(&buf, password))
}

pub fn import_bytes(app: &App, data: &[u8], password: &str) -> Res<Value> {
    if !is_wdf1(data) {
        return Err("El archivo no es una copia cifrada mediatel/.wdfotos (falta la cabecera WDF1)".into());
    }
    let zip_buf = decrypt1(data, password)
        .map_err(|_| "Contraseña de la copia incorrecta: no se ha importado nada".to_string())?;
    let mut archive = zip::ZipArchive::new(Cursor::new(zip_buf))
        .map_err(|e| format!("Copia dañada o no reconocida: {e}"))?;
    let (mut meta, mut history) = (None::<Value>, None::<Value>);
    let mut tdlib_files: Vec<(String, Vec<u8>)> = Vec::new();
    for i in 0..archive.len() {
        let mut entry = archive.by_index(i)
            .map_err(|e| format!("Copia dañada o no reconocida: {e}"))?;
        if entry.is_dir() { continue; }
        let name = entry.name().to_string();
        let mut bytes = Vec::new();
        entry.read_to_end(&mut bytes)
            .map_err(|e| format!("Copia dañada o no reconocida: {e}"))?;
        match name.as_str() {
            "meta.json" => meta = serde_json::from_slice(&bytes).ok(),
            "wdfotos_telegram.json" | "mediatel_telegram.json" => {
                history = serde_json::from_slice(&bytes).ok()
            }
            _ if name.starts_with("tdlib/") => {
                tdlib_files.push((name[6..].to_string(), bytes))
            }
            _ => {}
        }
    }
    let meta = meta.ok_or("Copia no reconocida: falta meta.json")?;
    let app_name = get_str(&meta, "app");
    if app_name != "wdFotos" && app_name != "mediatel" {
        return Err("Copia no reconocida: no es de wdFotos/ytdltel/mediatel".into());
    }
    if !tdlib_files.is_empty() {
        let base = app.with_store(|s| s.tdlib_preserved_dir());
        let _ = std::fs::remove_dir_all(&base);
        for (rel, bytes) in &tdlib_files {
            if rel.contains("..") { continue; }
            let target = base.join(rel);
            if let Some(parent) = target.parent() {
                let _ = std::fs::create_dir_all(parent);
            }
            let _ = std::fs::write(&target, bytes);
        }
    }
    let has_tdlib = !tdlib_files.is_empty();
    let channels_len = apply_meta(app, &meta)?;
    let mut entries = 0usize;
    if let Some(list) = history.as_ref()
        .and_then(|h| h.get("entries")).and_then(Value::as_array) {
        entries = apply_history(app, list);
    }
    Ok(json!({"channels": channels_len, "entries": entries,
        "hasTdlibSession": has_tdlib}))
}

fn apply_meta(app: &App, meta: &Value) -> Res<usize> {
    app.with_store(|store| {
        let s = &mut store.settings;
        let prefs = meta.get("prefs").cloned().unwrap_or(json!({}));
        let val = |k: &str| prefs.get(k).and_then(|p| p.get("v")).cloned();
        if let Some(obj) = s.as_object_mut() {
            obj.insert("rawPrefs".into(), prefs.clone());
            if let Some(v) = val("wd_telegram_encrypt") {
                obj.insert("encrypt".into(), json!(v != Value::Bool(false)));
            }
            if let Some(v) = val("wd_device_id") {
                if !v.as_str().unwrap_or("").is_empty() {
                    obj.insert("deviceId".into(), json!(v.as_str().unwrap()));
                }
            }
            if let Some(v) = val("mediatel_chunk_mb") {
                let n = v.as_i64().unwrap_or(1).clamp(1, 1900);
                obj.insert("chunkMb".into(), json!(n));
            }
            if let Some(v) = val("mediatel_capture_sec") {
                let n = v.as_i64().unwrap_or(0).clamp(0, 3600);
                obj.insert("captureSec".into(), json!(n));
            }
            for (pref, key) in [("mediatel_webdav_url", "webdavUrl"),
                                ("mediatel_webdav_user", "webdavUser")] {
                if let Some(v) = val(pref) {
                    obj.insert(key.into(), json!(v.as_str().unwrap_or("")));
                }
            }
        }
        let old_channels = store.channels();
        let mut saved: Option<Vec<Value>> = None;
        if let Some(text) = val("mediatel_channels")
            .and_then(|v| v.as_str().map(String::from)) {
            if let Ok(list) = serde_json::from_str::<Vec<Value>>(&text) {
                let list: Vec<Value> = list.iter().map(|o| json!({
                    "chatId": chat_id_str(o.get("chatId")),
                    "title": o.get("title").cloned().unwrap_or(json!("")),
                    "customName": o.get("customName").cloned().unwrap_or(json!("")),
                    "typeFilter": o.get("typeFilter").cloned().unwrap_or(json!("video")),
                    "maxSync": o.get("maxSync").and_then(Value::as_i64)
                        .unwrap_or(1000).clamp(10, 100_000),
                    "password": "", "accessHash": "",
                })).collect();
                if !list.is_empty() { saved = Some(list); }
            }
        }
        if let Some(mut list) = saved {
            for c in list.iter_mut() {
                let id = chat_id_str(c.get("chatId"));
                if let Some(old) = old_channels.iter()
                    .find(|x| chat_id_str(x.get("chatId")) == id) {
                    c["password"] = json!(get_str(old, "password"));
                    c["accessHash"] = json!(get_str(old, "accessHash"));
                }
            }
            store.settings["channels"] = Value::Array(list);
        } else if let Some(target) = val("wd_telegram_target_chat_id")
            .and_then(|v| v.as_str().map(String::from)).filter(|t| !t.is_empty()) {
            let head = json!({"chatId": target,
                "title": val("wd_telegram_target_chat_title")
                    .and_then(|v| v.as_str().map(String::from))
                    .unwrap_or_else(|| "Canal".into()),
                "customName": "", "typeFilter": "video",
                "password": "", "accessHash": ""});
            let mut list = vec![head];
            list.extend(old_channels.iter()
                .filter(|c| chat_id_str(c.get("chatId")) != target).cloned());
            store.settings["channels"] = Value::Array(list);
        }
        let secure = meta.get("secure").cloned().unwrap_or(json!({}));
        store.settings["rawSecure"] = secure.clone();
        let sec = |k: &str| secure.get(k).and_then(Value::as_str).unwrap_or("");
        for (k, key) in [("telegram_bot_token", "botToken"),
                         ("telegram_api_id", "apiId"),
                         ("telegram_api_hash", "apiHash"),
                         ("telegram_phone", "phone"),
                         ("mediatel_webdav_password", "webdavPassword"),
                         ("telegram_chat_id", "botChatId")] {
            if !sec(k).is_empty() {
                store.settings[key] = json!(sec(k));
            }
        }
        if !sec("encryption_password_secure").is_empty() {
            store.settings["generalPassword"] = json!(sec("encryption_password_secure"));
        } else if !sec("encryption_password").is_empty() {
            store.settings["generalPassword"] = json!(sec("encryption_password"));
        }
        if let Some(channels) = store.settings.get_mut("channels")
            .and_then(Value::as_array_mut) {
            for c in channels.iter_mut() {
                let id = chat_id_str(c.get("chatId"));
                let pw = sec(&format!("mediatel_channel_password_{id}"));
                if !pw.is_empty() { c["password"] = json!(pw); }
                let ah = sec(&format!("mediatel_channel_access_{id}"));
                if !ah.is_empty() { c["accessHash"] = json!(ah); }
            }
        }
        store.save()?;
        Ok(store.channels().len())
    })
}

fn apply_history(app: &App, list: &[Value]) -> usize {
    let mut by_chat: std::collections::HashMap<String, Value> = Default::default();
    let mut entries = 0usize;
    for o in list {
        let chat_id = chat_id_str(o.get("chatId"));
        if chat_id.is_empty() { continue; }
        let tags: Vec<Value> = get_str(o, "tags").split(',')
            .map(|t| t.trim()).filter(|t| !t.is_empty())
            .map(|t| json!(t)).collect();
        let mut entry = json!({
            "id": o.get("key").filter(|v| !v.is_null()).cloned()
                .or_else(|| o.get("localId").cloned())
                .unwrap_or_else(|| json!(format!("hist-{}", get_i64(o, "originalMessageId")))),
            "title": o.get("name").filter(|v| !v.is_null()).cloned()
                .or_else(|| o.get("title").cloned()).unwrap_or(json!("")),
            "artist": o.get("artist").cloned().unwrap_or(Value::Null),
            "type": type_of(get_str(o, "name"),
                o.get("mimeType").and_then(Value::as_str)),
            "durationSec": o.get("durationSec").cloned().unwrap_or(json!(0)),
            "size": o.get("size").cloned().unwrap_or(json!(0)),
            "uploadedAt": o.get("uploadedAt").filter(|v| !v.is_null()).cloned()
                .or_else(|| o.get("date").cloned()).unwrap_or(json!("")),
            "encrypted": o.get("encrypted").cloned().unwrap_or(json!(false)),
            "chunkMb": o.get("partSizeMb").cloned().unwrap_or(json!(1)),
            "mimeType": o.get("mimeType").cloned().unwrap_or(Value::Null),
            "chatId": o["chatId"],
            "viaClient": o.get("viaClient") != Some(&Value::Bool(false)),
            "format": o.get("format").cloned().unwrap_or(Value::Null),
            "streaming": o.get("streaming").cloned().unwrap_or(json!(false)),
            "originalMessageId": o.get("originalMessageId").cloned().unwrap_or(json!(0)),
            "previewMessageId": o.get("previewMessageId").cloned().unwrap_or(json!(0)),
            "tags": tags,
            "userText": o.get("userText").cloned().unwrap_or(json!("")),
            "parts": o.get("parts").cloned().unwrap_or(json!([])),
            "coverSmall": o.get("coverSmall").cloned().unwrap_or(Value::Null),
            "coverNormal": o.get("coverNormal").cloned().unwrap_or(Value::Null),
            "favorite": o.get("favorite").cloned().unwrap_or(json!(false)),
            "positionSec": o.get("positionSec").cloned().unwrap_or(json!(0)),
            "playlists": o.get("playlists").cloned().unwrap_or(json!([])),
            "groupId": o.get("groupId").cloned().unwrap_or(Value::Null),
            "groupTitle": o.get("groupTitle").cloned().unwrap_or(Value::Null),
        });
        normalize_entry(&mut entry);
        let cat = by_chat.entry(chat_id.clone())
            .or_insert_with(|| app.load_catalog(&chat_id));
        if let Some(list) = cat.get_mut("entries").and_then(Value::as_array_mut) {
            if let Some(ix) = list.iter().position(|e| e["id"] == entry["id"]) {
                if entry["coverSmall"].is_null() {
                    entry["coverSmall"] = list[ix]["coverSmall"].clone();
                }
                if entry["coverNormal"].is_null() {
                    entry["coverNormal"] = list[ix]["coverNormal"].clone();
                }
                list[ix] = entry;
            } else {
                list.push(entry);
            }
        }
        entries += 1;
    }
    for (chat_id, mut cat) in by_chat {
        let _ = app.save_catalog(&chat_id, &mut cat);
    }
    entries
}

// Backup Markdown EN CLARO con secretos: solo tras aviso y
// confirmación, donde elija el usuario, nunca se sube a ningún
// servidor. La contraseña de acceso solo existe como verificador.
pub fn plain_file_name() -> String {
    let (y, mo, d, h, mi) = local_parts();
    format!("mediatel-backup-{y:04}{mo:02}{d:02}-{h:02}{mi:02}.md")
}

fn fence(value: &str) -> String {
    let (mut longest, mut run) = (0usize, 0usize);
    for ch in value.chars() {
        if ch == '`' { run += 1; longest = longest.max(run); } else { run = 0; }
    }
    "`".repeat(3.max(longest + 1))
}

pub fn plain_markdown(app: &App) -> String {
    let s = app.settings_snapshot();
    let channels = app.channels();
    let mut out: Vec<String> = Vec::new();
    let mut line = |out: &mut Vec<String>, label: &str, value: &str| {
        out.push(format!("- {label}: {}",
            if value.is_empty() { "(sin guardar)" } else { value }));
    };
    let mut secret = |out: &mut Vec<String>, label: &str, value: &str| {
        out.push(format!("- {label}:"));
        out.push(String::new());
        if value.is_empty() {
            out.push("  (sin guardar)".into());
        } else {
            let f = fence(value);
            out.push(f.clone());
            out.push(value.to_string());
            out.push(f);
        }
        out.push(String::new());
    };
    let (y, mo, d, h, mi) = local_parts();
    out.push("# Backup de mediatel (Linux)".into());
    out.push(String::new());
    out.push("> ⚠️ **Archivo en claro con secretos.** Contiene credenciales de Telegram, la sesión y contraseñas tal como están guardadas en este dispositivo. Guárdalo en un sitio seguro, no lo compartas y no lo subas a Telegram ni a ningún servidor.".into());
    out.push(String::new());
    line(&mut out, "Generado", &format!("{y:04}-{mo:02}-{d:02} {h:02}:{mi:02}"));
    line(&mut out, "Aplicación", &format!("mediatel Tauri {}", crate::VERSION));
    line(&mut out, "Tipo de dispositivo", get_str(&s, "deviceType"));
    line(&mut out, "Id de dispositivo (deviceId)", get_str(&s, "deviceId"));
    out.push(String::new());
    out.push("## Cuenta y credenciales de Telegram".into());
    out.push(String::new());
    let api_id = match s.get("apiId") {
        Some(Value::Number(n)) => n.to_string(),
        _ => get_str(&s, "apiId").to_string(),
    };
    secret(&mut out, "api_id", &api_id);
    secret(&mut out, "api_hash", get_str(&s, "apiHash"));
    secret(&mut out, "Teléfono", get_str(&s, "phone"));
    secret(&mut out, "Token del bot de respaldo", get_str(&s, "botToken"));
    line(&mut out, "Chat del bot (botChatId)", get_str(&s, "botChatId"));
    secret(&mut out, "Sesión de Telegram (MTProto)", get_str(&s, "session"));
    out.push("## Cifrado, subida y WebDAV".into());
    out.push(String::new());
    line(&mut out, "Cifrar al subir",
        if s.get("encrypt").and_then(Value::as_bool).unwrap_or(true) { "sí" } else { "no" });
    secret(&mut out, "Contraseña de cifrado general", get_str(&s, "generalPassword"));
    line(&mut out, "Tamaño de troceo (MB)",
        &s.get("chunkMb").and_then(Value::as_i64).unwrap_or(1).to_string());
    line(&mut out, "Segundo de captura de preview",
        &s.get("captureSec").and_then(Value::as_i64).unwrap_or(30).to_string());
    line(&mut out, "Vista", get_str(&s, "view"));
    line(&mut out, "Orden", get_str(&s, "sort"));
    line(&mut out, "La primera imagen es la portada",
        if s.get("firstImageCover").and_then(Value::as_bool).unwrap_or(false) { "sí" } else { "no" });
    line(&mut out, "URL WebDAV", get_str(&s, "webdavUrl"));
    line(&mut out, "Usuario WebDAV", get_str(&s, "webdavUser"));
    secret(&mut out, "Contraseña WebDAV", get_str(&s, "webdavPassword"));
    out.push(format!("## Canales guardados ({})", channels.len()));
    out.push(String::new());
    if channels.is_empty() {
        out.push("Sin canales guardados.".into());
        out.push(String::new());
    }
    for (i, c) in channels.iter().enumerate() {
        let title = {
            let custom = get_str(c, "customName");
            if !custom.is_empty() { custom } else { get_str(c, "title") }
        };
        out.push(format!("### {}. {title}{}", i + 1,
            if i == 0 { " ★ (por defecto)" } else { "" }));
        out.push(String::new());
        line(&mut out, "Nombre original en Telegram", get_str(c, "title"));
        line(&mut out, "Nombre a mostrar", get_str(c, "customName"));
        line(&mut out, "Id del canal (chatId)", &chat_id_str(c.get("chatId")));
        line(&mut out, "Tipo de archivos",
            if get_str(c, "typeFilter").is_empty() { "video" } else { get_str(c, "typeFilter") });
        line(&mut out, "Número máximo de sincronizados",
            &c.get("maxSync").and_then(Value::as_i64).unwrap_or(1000).to_string());
        if get_str(c, "password").is_empty() {
            out.push("- Contraseña de cifrado propia: (sin guardar; usa la general)".into());
            out.push(String::new());
        } else {
            secret(&mut out, "Contraseña de cifrado propia", get_str(c, "password"));
        }
        if get_str(c, "accessHash").is_empty() {
            out.push("- Contraseña de acceso: no está protegido".into());
            out.push(String::new());
        } else {
            out.push("- Contraseña de acceso: protegido. La contraseña en claro no se guarda en el dispositivo, solo este verificador PBKDF2:".into());
            out.push(String::new());
            let f = fence(get_str(c, "accessHash"));
            out.push(f.clone());
            out.push(get_str(c, "accessHash").to_string());
            out.push(f);
            out.push(String::new());
        }
    }
    let known = ["telegram_bot_token", "telegram_api_id", "telegram_api_hash",
        "telegram_phone", "encryption_password_secure", "encryption_password",
        "mediatel_webdav_password", "telegram_chat_id"];
    let extra: Vec<(&String, &Value)> = s.get("rawSecure")
        .and_then(Value::as_object)
        .map(|rs| rs.iter().filter(|(k, v)| {
            !v.as_str().unwrap_or("").is_empty()
                && !known.contains(&k.as_str())
                && !k.starts_with("mediatel_channel_password_")
                && !k.starts_with("mediatel_channel_access_")
        }).collect())
        .unwrap_or_default();
    if !extra.is_empty() {
        out.push("## Otros secretos guardados de copias importadas".into());
        out.push(String::new());
        for (k, v) in extra {
            secret(&mut out, k, v.as_str().unwrap_or(""));
        }
    }
    if let Some(prefs) = s.get("rawPrefs").and_then(Value::as_object) {
        if !prefs.is_empty() {
            out.push("## Otros ajustes guardados de copias importadas".into());
            out.push(String::new());
            let text = serde_json::to_string_pretty(&Value::Object(prefs.clone()))
                .unwrap_or_default();
            let f = fence(&text);
            out.push(f.clone());
            out.push(text);
            out.push(f);
            out.push(String::new());
        }
    }
    out.push("---".into());
    out.push("Autor: Ángel".into());
    out.push(String::new());
    out.join("\n")
}
