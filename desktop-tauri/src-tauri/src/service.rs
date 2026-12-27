// Servicio wdcat/canales de mediatel Tauri, mismos formatos que
// Electron/ytdltel/wdFotos/Android. Autor: Ángel
use crate::crypto::{decrypt1, encrypt1, encrypt2, is_wdf1, is_wdf2, parse2, wdcat_decode,
                    wdcat_encode, Dec2, Head2};
use crate::msgid::{normalize_catalog, to_td_id};
use crate::store::{chat_id_str, get_i64, get_str};
use crate::telegram::doc_info;
use crate::util::{b64d, b64e, now_iso, Res};
use crate::App;
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::io::{Read, Seek, SeekFrom, Write};
use std::sync::Arc;

pub fn type_of(name: &str, mime: Option<&str>) -> &'static str {
    let n = name.to_lowercase();
    let ext = n.rsplit('.').next().unwrap_or("");
    let mime = mime.unwrap_or("");
    if mime.starts_with("video/")
        || ["mp4","mkv","webm","mov","avi","ts","m2ts","mts","mpg","mpeg","wmv","flv","ogv","f4v","vob","asf","rm","rmvb","divx","3g2"].contains(&ext)
    { return "video"; }
    if mime.starts_with("audio/")
        || ["mp3","flac","ogg","opus","m4a","aac","wav","oga","mka","wma","aif","aiff","amr","awb"].contains(&ext)
    { return "audio"; }
    if mime.starts_with("image/")
        || ["jpg","jpeg","png","webp","gif","bmp","heic","heif"].contains(&ext)
    { return "image"; }
    "other"
}

// Modo Multimedia (misma lógica que Electron; la UI agrupa igual).
pub fn multimedia_groups(entries: &[Value]) -> Vec<Value> {
    let mut order: Vec<String> = Vec::new();
    let mut groups: HashMap<String, Vec<Value>> = HashMap::new();
    for e in entries {
        let k = match e.get("groupId").and_then(Value::as_str) {
            Some(g) if !g.is_empty() => g.to_string(),
            _ => format!("solo-{}", get_str(e, "id")),
        };
        if !groups.contains_key(&k) { order.push(k.clone()); }
        groups.entry(k).or_default().push(e.clone());
    }
    order.into_iter().map(|k| {
        let members = groups.remove(&k).unwrap();
        let content: Vec<Value> = members.iter()
            .filter(|e| get_str(e, "type") != "image").cloned().collect();
        json!({
            "groupId": members[0].get("groupId").cloned().unwrap_or(Value::Null),
            "title": members[0].get("groupTitle").filter(|v| !v.is_null())
                .cloned().unwrap_or_else(|| members[0].get("title").cloned().unwrap_or(Value::Null)),
            "members": members, "content": content,
            "action": if content.len() > 1 { "grupo" } else { "reproducir" },
            "entry": if content.len() == 1 { content[0].clone() } else { members[0].clone() },
        })
    }).collect()
}

pub fn max_sync(app: &App, chat_id: &str) -> usize {
    let v = app.channel(chat_id)
        .and_then(|c| c.get("maxSync").and_then(Value::as_i64)).unwrap_or(1000);
    v.clamp(10, 100_000) as usize
}

pub fn is_dead_name(name: &str) -> bool {
    let n = name.to_lowercase();
    if n == "preview.bin" || n == "preview.jpg" { return true; }
    if let Some(stem) = n.strip_suffix(".bin") {
        if stem.len() == 32 && stem.chars().all(|c| c.is_ascii_hexdigit()) { return true; }
    }
    if let Some(pos) = n.rfind(".part") {
        let tail = &n[pos + 5..];
        if tail.len() == 3 && tail.chars().all(|c| c.is_ascii_digit()) { return true; }
    }
    false
}

pub struct Fetched {
    pub catalog: Option<Value>,
    pub found: usize,
    pub error: String,
}

pub async fn fetch_catalog(app: &App, chat_id: &str) -> Res<Fetched> {
    let password = app.effective_password(chat_id);
    let mut best: Option<Value> = None;
    let (mut offset, mut scanned, mut found) = (0i32, 0usize, 0usize);
    let mut error = String::new();
    let limit = max_sync(app, chat_id);
    while scanned < limit {
        let msgs = app.tg.history(app, chat_id, offset, 100).await?;
        if msgs.is_empty() { break; }
        let batch = msgs.len();
        for m in &msgs {
            scanned += 1;
            offset = m.id();
            let info = doc_info(m);
            let name = info.as_ref().and_then(|i| i.name.clone())
                .unwrap_or_default().trim().to_lowercase();
            if name == "wdcat.bin" || m.text().trim().to_lowercase() == "wdcat.bin" {
                found += 1;
                let got = async {
                    let bytes = app.tg.download_whole(app, chat_id, m.id() as i64).await?;
                    let text = wdcat_decode(&bytes, &password)?;
                    let mut cat: Value = serde_json::from_str(&text)
                        .map_err(|e| e.to_string())?;
                    normalize_catalog(&mut cat);
                    Ok::<Value, String>(cat)
                }.await;
                match got {
                    Ok(cat) => {
                        let better = match &best {
                            None => true,
                            Some(b) => {
                                let (r, br) = (get_i64(&cat, "revision"), get_i64(b, "revision"));
                                r > br || (r == br && get_str(&cat, "updatedAt") > get_str(b, "updatedAt"))
                            }
                        };
                        if better { best = Some(cat); }
                    }
                    Err(e) => {
                        error = if password.is_empty() {
                            "Hay wdcat.bin en el canal pero falta la contraseña de cifrado (la propia del canal o la general) en Ajustes".into()
                        } else {
                            format!("No se pudo descifrar wdcat.bin: revisa la contraseña de este canal en Ajustes ({e})")
                        };
                    }
                }
            }
        }
        if batch < 100 { break; }
    }
    Ok(Fetched { catalog: best, found, error })
}

pub fn merge_catalogs(local: &Value, remote: &Value) -> Value {
    let mut order: Vec<String> = Vec::new();
    let mut by_id: HashMap<String, Value> = HashMap::new();
    for e in local.get("entries").and_then(Value::as_array).cloned().unwrap_or_default() {
        let id = get_str(&e, "id").to_string();
        if !by_id.contains_key(&id) { order.push(id.clone()); }
        by_id.insert(id, e);
    }
    for mut e in remote.get("entries").and_then(Value::as_array).cloned().unwrap_or_default() {
        let id = get_str(&e, "id").to_string();
        if let Some(old) = by_id.get(&id) {
            let cur_pos = get_i64(&e, "positionSec");
            if let Some(obj) = e.as_object_mut() {
                for k in ["coverSmall", "coverNormal"] {
                    if obj.get(k).map(|v| v.is_null()).unwrap_or(true) {
                        if let Some(v) = old.get(k) { obj.insert(k.into(), v.clone()); }
                    }
                }
                if get_i64(old, "positionSec") > cur_pos {
                    obj.insert("positionSec".into(), old["positionSec"].clone());
                }
                if old.get("favorite") == Some(&Value::Bool(true)) {
                    obj.insert("favorite".into(), Value::Bool(true));
                }
            }
        }
        if !by_id.contains_key(&id) { order.push(id.clone()); }
        by_id.insert(id, e);
    }
    let src = if get_i64(remote, "revision") >= get_i64(local, "revision") { remote } else { local };
    let playlists = match remote.get("playlists").and_then(Value::as_array) {
        Some(p) if !p.is_empty() => Value::Array(p.clone()),
        _ => local.get("playlists").cloned().unwrap_or(json!([])),
    };
    json!({
        "format": "wdcat", "version": 1,
        "syncCursor": src.get("syncCursor").cloned().unwrap_or(json!(0)),
        "syncScanned": src.get("syncScanned").cloned().unwrap_or(json!(0)),
        "syncComplete": src.get("syncComplete").cloned().unwrap_or(json!(false)),
        "syncGroupId": src.get("syncGroupId").cloned().unwrap_or(Value::Null),
        "syncGroupTitle": src.get("syncGroupTitle").cloned().unwrap_or(Value::Null),
        "syncGroupSmall": src.get("syncGroupSmall").cloned().unwrap_or(Value::Null),
        "syncGroupNormal": src.get("syncGroupNormal").cloned().unwrap_or(Value::Null),
        "revision": get_i64(remote, "revision").max(get_i64(local, "revision")),
        "updatedAt": ([get_str(remote, "updatedAt"), get_str(local, "updatedAt")].into_iter().max().unwrap_or("")),
        "entries": order.into_iter().filter_map(|id| by_id.remove(&id)).collect::<Vec<_>>(),
        "playlists": playlists,
    })
}

pub async fn load_channel(app: &App, chat_id: &str, create: bool) -> Value {
    let local = app.load_catalog(chat_id);
    let fetched = match fetch_catalog(app, chat_id).await {
        Ok(f) => f,
        Err(e) => Fetched { catalog: None, found: 0,
            error: format!("Error buscando wdcat.bin: {e}") },
    };
    let Some(remote) = fetched.catalog else {
        if create && fetched.found == 0 && fetched.error.is_empty() {
            let mut cat = local.clone();
            return match push_catalog(app, chat_id, &mut cat).await {
                Ok(cat) => json!({"catalog": cat, "error": "", "created": true,
                    "info": "Canal nuevo: wdcat.bin creado. Sincroniza o sube archivos y se irá llenando."}),
                Err(e) => json!({"catalog": local, "created": false,
                    "error": format!("Canal nuevo sin wdcat.bin todavía (no se pudo crear: {e}). Puedes sincronizar o subir archivos igualmente.")}),
            };
        }
        return json!({"catalog": local, "error": fetched.error, "created": false});
    };
    let mut merged = merge_catalogs(&local, &remote);
    let _ = app.save_catalog(chat_id, &mut merged);
    json!({"catalog": merged, "error": ""})
}

pub async fn refresh_channel(app: &App, chat_id: &str) -> Res<Value> {
    let local = app.load_catalog(chat_id);
    let before: HashSet<String> = local.get("entries").and_then(Value::as_array)
        .map(|a| a.iter().map(|e| get_str(e, "id").to_string()).collect())
        .unwrap_or_default();
    let fetched = fetch_catalog(app, chat_id).await
        .map_err(|e| format!("No se pudo leer wdcat.bin del canal: {e}. Se mantiene la galería local."))?;
    let Some(remote) = fetched.catalog else {
        let msg = if fetched.found == 0 {
            "Este canal aún no tiene wdcat.bin: sube un archivo o sincroniza para crearlo.".to_string()
        } else if !fetched.error.is_empty() { fetched.error.clone() }
        else { "No se pudo descifrar wdcat.bin: revisa la contraseña de este canal en Ajustes".into() };
        return Err(format!("{msg} Se mantiene la galería local."));
    };
    let nuevas = remote.get("entries").and_then(Value::as_array)
        .map(|a| a.iter().filter(|e| !before.contains(get_str(e, "id"))).count())
        .unwrap_or(0);
    let mut merged = merge_catalogs(&local, &remote);
    app.save_catalog(chat_id, &mut merged)?;
    let total = merged.get("entries").and_then(Value::as_array).map(|a| a.len()).unwrap_or(0);
    Ok(json!({"catalog": merged, "total": total, "nuevas": nuevas,
        "message": format!("Actualizado desde wdcat.bin: {total} fichas en total, {nuevas} nueva(s).")}))
}

fn webdav_name(app: &App, chat_id: &str) -> String {
    let channels = app.channels();
    match channels.first() {
        Some(first) if chat_id_str(first.get("chatId")) == chat_id => "wdcat.bin".into(),
        _ => format!("wdcat-{chat_id}.bin"),
    }
}

fn webdav(app: &App, chat_id: &str, method: &str, body: Option<Vec<u8>>) -> Option<Vec<u8>> {
    let s = app.settings_snapshot();
    let url = get_str(&s, "webdavUrl");
    if url.is_empty() { return None; }
    let full = format!("{}/{}", url.trim_end_matches('/'), webdav_name(app, chat_id));
    let mut req = match method {
        "PUT" => ureq::put(&full),
        _ => ureq::get(&full),
    };
    let user = get_str(&s, "webdavUser");
    if !user.is_empty() {
        let auth = b64e(format!("{user}:{}", get_str(&s, "webdavPassword")).as_bytes());
        req = req.set("Authorization", &format!("Basic {auth}"));
    }
    let resp = match body {
        Some(b) => req.send_bytes(&b),
        None => req.call(),
    };
    match resp {
        Ok(r) => {
            let mut out = Vec::new();
            let _ = r.into_reader().read_to_end(&mut out);
            Some(out)
        }
        Err(_) => None,
    }
}

pub async fn push_catalog(app: &App, chat_id: &str, cat: &mut Value) -> Res<Value> {
    normalize_catalog(cat);
    if let Some(obj) = cat.as_object_mut() {
        let rev = obj.get("revision").and_then(Value::as_i64).unwrap_or(0);
        obj.insert("revision".into(), json!(rev + 1));
        obj.insert("updatedAt".into(), json!(now_iso()));
    }
    let text = serde_json::to_string(cat).map_err(|e| e.to_string())?;
    let bytes = wdcat_encode(&text, &app.effective_password(chat_id));
    let mut old_ids: Vec<i64> = Vec::new();
    let (mut offset, mut scanned) = (0i32, 0usize);
    let limit = max_sync(app, chat_id);
    while scanned < limit {
        let Ok(msgs) = app.tg.history(app, chat_id, offset, 100).await else { break };
        if msgs.is_empty() { break; }
        let batch = msgs.len();
        for m in &msgs {
            scanned += 1;
            offset = m.id();
            if let Some(info) = doc_info(m) {
                if info.name.as_deref() == Some("wdcat.bin") {
                    old_ids.push(m.id() as i64);
                }
            }
        }
        if batch < 100 { break; }
    }
    app.tg.send_document(app, chat_id, bytes.clone(), "wdcat.bin", None).await?;
    let _ = app.tg.delete_messages(app, chat_id, &old_ids).await;
    app.save_catalog(chat_id, cat)?;
    let _ = webdav(app, chat_id, "PUT", Some(bytes));
    Ok(cat.clone())
}

pub async fn create_wdcat_if_missing(app: &App, chat_id: &str) -> Res<Value> {
    let fetched = fetch_catalog(app, chat_id).await?;
    if fetched.catalog.is_some() || fetched.found > 0 {
        let n = fetched.catalog.as_ref()
            .and_then(|c| c.get("entries")).and_then(Value::as_array)
            .map(|a| a.len()).unwrap_or(0);
        return Ok(json!({"created": false, "entries": n,
            "message": format!("Este canal ya tiene wdcat.bin ({n} fichas): no se ha tocado.")}));
    }
    let mut cat = app.load_catalog(chat_id);
    let cat = push_catalog(app, chat_id, &mut cat).await?;
    let n = cat.get("entries").and_then(Value::as_array).map(|a| a.len()).unwrap_or(0);
    Ok(json!({"created": true, "entries": n,
        "message": "wdcat.bin vacío creado en el canal. Ya puedes subir archivos o sincronizar."}))
}

pub async fn webdav_restore(app: &App, chat_id: &str) -> Res<Value> {
    let Some(bytes) = webdav(app, chat_id, "GET", None) else {
        return Ok(Value::Null);
    };
    let text = wdcat_decode(&bytes, &app.effective_password(chat_id))?;
    let mut cat: Value = serde_json::from_str(&text).map_err(|e| e.to_string())?;
    app.save_catalog(chat_id, &mut cat)?;
    Ok(cat)
}

#[derive(Clone)]
pub struct PartState {
    pub format: Option<&'static str>, // WDF2 | WDF1 | None (claro)
    pub head2: Option<Head2>,
    pub whole: Option<Vec<u8>>,
}

async fn part_state(app: &App, chat_id: &str, part: &Value) -> Res<PartState> {
    let msg_id = get_i64(part, "messageId");
    let key = format!("{chat_id}:{msg_id}");
    if let Some(st) = app.part_cache.lock().unwrap().get(&key) {
        return Ok(st.clone());
    }
    let head = app.tg.download_range(app, chat_id, msg_id, 0, 44).await?;
    let (format, head2) = if is_wdf2(&head) {
        let remote = part.get("remoteSize").and_then(Value::as_i64).unwrap_or(-1);
        (Some("WDF2"), Some(parse2(&head, remote)?))
    } else if is_wdf1(&head) {
        (Some("WDF1"), None)
    } else {
        (None, None)
    };
    let st = PartState { format, head2, whole: None };
    let mut cache = app.part_cache.lock().unwrap();
    if cache.len() > 32 { cache.clear(); }
    cache.insert(key, st.clone());
    Ok(st)
}

async fn read_part_range(
    app: &App, chat_id: &str, part: &Value, password: &str,
    offset: u64, length: u64,
) -> Res<Vec<u8>> {
    let msg_id = get_i64(part, "messageId");
    let st = part_state(app, chat_id, part).await?;
    match st.format {
        Some("WDF2") => {
            let h = st.head2.clone().unwrap();
            let dec = Dec2::new(h.clone(), password);
            let mut out = Vec::with_capacity(length as usize);
            let (mut pos, mut left) = (offset, length);
            while left > 0 {
                let i = pos / h.chunk as u64;
                let within = (pos - i * h.chunk as u64) as usize;
                let bk = format!("{chat_id}:{msg_id}:{i}");
                let cached = app.block_cache.lock().unwrap().get(&bk).cloned();
                let plain = match cached {
                    Some(p) => p,
                    None => {
                        let cipher = app.tg.download_range(
                            app, chat_id, msg_id,
                            h.cipher_off(i), (h.plain_len(i) + 16) as u64).await?;
                        let plain = dec.chunk(i, &cipher)?;
                        let mut cache = app.block_cache.lock().unwrap();
                        if cache.len() > 24 { cache.clear(); }
                        cache.insert(bk, plain.clone());
                        plain
                    }
                };
                if within >= plain.len() { break; }
                let take = (left as usize).min(plain.len() - within);
                out.extend_from_slice(&plain[within..within + take]);
                pos += take as u64;
                left -= take as u64;
            }
            Ok(out)
        }
        Some("WDF1") => {
            let key = format!("{chat_id}:{msg_id}");
            let cached = app.part_cache.lock().unwrap()
                .get(&key).and_then(|s| s.whole.clone());
            let whole = match cached {
                Some(w) => w,
                None => {
                    let raw = app.tg.download_whole(app, chat_id, msg_id).await?;
                    let whole = decrypt1(&raw, password)?;
                    if let Some(s) = app.part_cache.lock().unwrap().get_mut(&key) {
                        s.whole = Some(whole.clone());
                    }
                    whole
                }
            };
            let start = (offset as usize).min(whole.len());
            let end = (start + length as usize).min(whole.len());
            Ok(whole[start..end].to_vec())
        }
        _ => app.tg.download_range(app, chat_id, msg_id, offset, length).await,
    }
}

pub fn entry_parts(entry: &Value) -> Vec<Value> {
    match entry.get("parts").and_then(Value::as_array) {
        Some(p) if !p.is_empty() => p.clone(),
        _ => vec![json!({
            "messageId": get_i64(entry, "originalMessageId"),
            "size": get_i64(entry, "size"),
            "remoteSize": get_i64(entry, "size"),
            "format": entry.get("format").cloned().unwrap_or(Value::Null),
        })],
    }
}

pub async fn read_entry_range(
    app: &App, chat_id: &str, entry: &Value, offset: u64, length: u64,
) -> Res<Vec<u8>> {
    let password = app.effective_password(chat_id);
    let mut out = Vec::with_capacity(length as usize);
    let (mut pos, mut left, mut base) = (offset, length, 0u64);
    for part in entry_parts(entry) {
        let part_len = get_i64(&part, "size").max(0) as u64;
        if left == 0 { break; }
        if pos < base + part_len {
            let within = pos - base;
            let take = left.min(part_len - within);
            out.extend(read_part_range(app, chat_id, &part, &password, within, take).await?);
            pos += take;
            left -= take;
        }
        base += part_len;
    }
    Ok(out)
}

pub async fn download_entry(
    app: &App, chat_id: &str, entry: &Value, dest_dir: &str,
) -> Res<String> {
    std::fs::create_dir_all(dest_dir).map_err(|e| e.to_string())?;
    let title = get_str(entry, "title").replace(['/', '\\'], "_");
    let dest = std::path::Path::new(dest_dir).join(&title);
    let total = {
        let s = get_i64(entry, "size");
        if s > 0 { s as u64 } else {
            entry_parts(entry).iter().map(|p| get_i64(p, "size").max(0) as u64).sum()
        }
    };
    let mut file = std::fs::File::create(&dest).map_err(|e| e.to_string())?;
    let mut pos = 0u64;
    while pos < total {
        let n = (4 * 1024 * 1024u64).min(total - pos);
        let buf = read_entry_range(app, chat_id, entry, pos, n).await?;
        if buf.is_empty() { break; }
        file.write_all(&buf).map_err(|e| e.to_string())?;
        pos += buf.len() as u64;
        app.progress_text(format!(
            "Descargando {}: {} %", get_str(entry, "title"),
            if total > 0 { pos * 100 / total } else { 100 }));
    }
    Ok(dest.to_string_lossy().to_string())
}

pub async fn download_group(
    app: &App, chat_id: &str, cat: &Value, group_id: &str, dest_base: &str,
) -> Res<String> {
    let members: Vec<Value> = cat.get("entries").and_then(Value::as_array)
        .map(|a| a.iter().filter(|e| get_str(e, "groupId") == group_id).cloned().collect())
        .unwrap_or_default();
    if members.is_empty() { return Err("Grupo vacío".into()); }
    let raw = get_str(&members[0], "groupTitle");
    let name: String = raw.chars()
        .map(|c| if c.is_ascii_alphanumeric() || "._ -".contains(c) { c } else { '_' })
        .collect();
    let name = if name.trim().is_empty() { "grupo".to_string() } else { name.trim().to_string() };
    let dir = std::path::Path::new(dest_base).join(&name);
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    if let Some(cover) = members[0].get("coverNormal").and_then(Value::as_str) {
        if let Ok(bytes) = b64d(cover) {
            let _ = std::fs::write(dir.join("portada.webp"), bytes);
        }
    }
    for e in &members {
        download_entry(app, chat_id, e, &dir.to_string_lossy()).await?;
    }
    Ok(dir.to_string_lossy().to_string())
}

pub struct UploadOptions {
    pub encrypt: Option<bool>,
    pub chunk_mb: Option<i64>,
}

pub async fn upload(
    app: &Arc<App>, chat_id: &str, cat: &mut Value, file_path: &str,
    cover_b64: Option<&str>, duration_sec: i64, options: UploadOptions,
) -> Res<Value> {
    let s = app.settings_snapshot();
    let name = std::path::Path::new(file_path)
        .file_name().map(|n| n.to_string_lossy().to_string())
        .unwrap_or_else(|| file_path.to_string());
    let total_size = std::fs::metadata(file_path)
        .map_err(|e| format!("No se puede leer {file_path}: {e}"))?.len();
    let typ = type_of(&name, None);
    let encrypt = options.encrypt
        .unwrap_or_else(|| s.get("encrypt").and_then(Value::as_bool).unwrap_or(true));
    let password = app.effective_password(chat_id);
    if encrypt && password.is_empty() {
        return Err("Falta la contraseña de cifrado de este canal (propia o general) en Ajustes".into());
    }
    let chunk_mb = options.chunk_mb
        .unwrap_or_else(|| s.get("chunkMb").and_then(Value::as_i64).unwrap_or(1))
        .clamp(1, 1900);
    let chunk_bytes = chunk_mb as u64 * 1024 * 1024;
    let parts_count = if total_size <= chunk_bytes { 1 }
        else { total_size.div_ceil(chunk_bytes) };
    let streaming = typ == "video" || typ == "audio";
    let mut entry = json!({
        "id": uuid::Uuid::new_v4().to_string(), "title": name, "artist": null,
        "type": typ, "durationSec": duration_sec, "size": total_size,
        "uploadedAt": now_iso(), "encrypted": encrypt, "chunkMb": chunk_mb,
        "mimeType": null,
        "chatId": chat_id.parse::<i64>().map(Value::from)
            .unwrap_or_else(|_| Value::String(chat_id.to_string())),
        "viaClient": true,
        "format": if parts_count > 1 { json!("PARTS") }
            else if encrypt && streaming { json!("WDF2") }
            else if encrypt { json!("WDF1") } else { Value::Null },
        "streaming": streaming, "originalMessageId": 0, "previewMessageId": 0,
        "tags": [], "userText": "", "parts": [],
        "coverSmall": cover_b64, "coverNormal": cover_b64,
        "favorite": false, "positionSec": 0, "playlists": [],
        "groupId": null, "groupTitle": null,
    });
    if let Some(cover) = cover_b64.filter(|c| !c.is_empty()) {
        if let Ok(jpeg) = b64d(cover) {
            let (bytes, remote) = if encrypt {
                (encrypt1(&jpeg, &password), "preview.bin")
            } else { (jpeg, "preview.jpg") };
            if let Ok((id, _)) = app.tg.send_document(app, chat_id, bytes, remote, None).await {
                entry["previewMessageId"] = json!(id);
            }
        }
    }
    let started = std::time::Instant::now();
    let emit_name = name.clone();
    let emit: Arc<dyn Fn(&App, u64, f64) + Send + Sync> = Arc::new(move |app: &App, done_parts: u64, fraction: f64| {
        let bytes_done = (done_parts * chunk_bytes
            + (fraction * chunk_bytes as f64) as u64).min(total_size);
        let elapsed = started.elapsed().as_secs_f64();
        let speed = if elapsed > 0.5 && bytes_done > 0 {
            bytes_done as f64 / elapsed
        } else { 0.0 };
        app.progress(json!({
            "kind": "upload", "file": emit_name, "part": done_parts,
            "parts": parts_count,
            "percent": if total_size > 0 { bytes_done * 100 / total_size } else { 100 },
            "bytesDone": bytes_done, "bytesTotal": total_size,
            "speedBps": speed as i64,
            "etaSec": if speed > 0.0 {
                json!(((total_size - bytes_done) as f64 / speed).round() as i64)
            } else { Value::Null },
        }));
    });
    emit(app, 0, 0.0);
    let mut sent_ids: Vec<i64> = Vec::new();
    let result = upload_parts(app, chat_id, file_path, &mut entry, encrypt, streaming,
        &password, chunk_bytes, parts_count, total_size, &name, &emit, &mut sent_ids).await;
    if let Err(e) = result {
        let mut cleanup = sent_ids.clone();
        cleanup.push(get_i64(&entry, "previewMessageId"));
        let _ = app.tg.delete_messages(app, chat_id, &cleanup).await;
        return Err(e);
    }
    emit(app, parts_count, 0.0);
    // Canal Multimedia: imagen abre grupo; el resto entra en él.
    let channel_type = app.channel(chat_id)
        .map(|c| get_str(&c, "typeFilter").to_string()).unwrap_or_default();
    if channel_type == "multimedia" {
        let stem = name.rsplit_once('.').map(|(a, _)| a.to_string()).unwrap_or(name.clone());
        if typ == "image" {
            entry["groupId"] = json!(uuid::Uuid::new_v4().to_string());
            entry["groupTitle"] = json!(stem);
        } else {
            let last = cat.get("entries").and_then(Value::as_array)
                .and_then(|a| a.iter().rev()
                    .find(|e| e.get("groupId").map(|v| !v.is_null()).unwrap_or(false)))
                .cloned();
            match last {
                Some(last) => {
                    entry["groupId"] = last["groupId"].clone();
                    entry["groupTitle"] = last["groupTitle"].clone();
                    if !last["coverSmall"].is_null() {
                        entry["coverSmall"] = last["coverSmall"].clone();
                    }
                    if !last["coverNormal"].is_null() {
                        entry["coverNormal"] = last["coverNormal"].clone();
                    }
                }
                None => {
                    entry["groupId"] = json!(uuid::Uuid::new_v4().to_string());
                    entry["groupTitle"] = json!(stem);
                }
            }
        }
    }
    if let Some(entries) = cat.get_mut("entries").and_then(Value::as_array_mut) {
        entries.push(entry.clone());
    }
    push_catalog(app, chat_id, cat).await?;
    Ok(entry)
}

#[allow(clippy::too_many_arguments)]
async fn upload_parts(
    app: &Arc<App>, chat_id: &str, file_path: &str, entry: &mut Value,
    encrypt: bool, streaming: bool, password: &str, chunk_bytes: u64,
    parts_count: u64, total_size: u64, name: &str,
    emit: &Arc<dyn Fn(&App, u64, f64) + Send + Sync>, sent_ids: &mut Vec<i64>,
) -> Res<()> {
    let mut file = std::fs::File::open(file_path).map_err(|e| e.to_string())?;
    for idx in 0..parts_count {
        emit(app, idx, 0.0);
        let plain_len = chunk_bytes.min(total_size - idx * chunk_bytes) as usize;
        let mut plain = vec![0u8; plain_len];
        file.seek(SeekFrom::Start(idx * chunk_bytes)).map_err(|e| e.to_string())?;
        file.read_exact(&mut plain)
            .map_err(|_| format!("No se pudo leer el trozo {} de {name}", idx + 1))?;
        let (to_send, remote_name, fmt): (Vec<u8>, String, Value) = if encrypt {
            let remote = format!("{}.bin", uuid::Uuid::new_v4().simple());
            if streaming {
                (encrypt2(&plain, password), remote, json!("WDF2"))
            } else {
                (encrypt1(&plain, password), remote, json!("WDF1"))
            }
        } else {
            let remote = if parts_count > 1 {
                format!("{name}.part{:03}", idx + 1)
            } else { name.to_string() };
            (plain.clone(), remote, Value::Null)
        };
        let remote_size = to_send.len() as i64;
        // Progreso dentro del trozo: el lector de grammers cuenta.
        let (app2, emit2) = (app.clone(), emit.clone());
        let cb: Arc<dyn Fn(f64) + Send + Sync> = Arc::new(move |f| {
            emit2(&app2, idx, f);
        });
        let (msg_id, file_id) = app.tg.send_document(
            app, chat_id, to_send, &remote_name, Some(cb)).await?;
        sent_ids.push(msg_id);
        if let Some(parts) = entry.get_mut("parts").and_then(Value::as_array_mut) {
            parts.push(json!({
                "messageId": msg_id, "fileId": file_id, "fileUniqueId": null,
                "remoteName": remote_name, "size": plain_len,
                "remoteSize": remote_size, "format": fmt,
            }));
        }
        if idx == 0 {
            entry["originalMessageId"] = json!(msg_id);
        }
        emit(app, idx + 1, 0.0);
    }
    Ok(())
}

pub async fn delete_entries(
    app: &App, chat_id: &str, cat: &mut Value, ids: &[String],
) -> Res<Value> {
    let (mut ok, mut fail) = (0, 0);
    let targets: Vec<Value> = cat.get("entries").and_then(Value::as_array)
        .map(|a| a.iter()
            .filter(|e| ids.iter().any(|id| id == get_str(e, "id")))
            .cloned().collect())
        .unwrap_or_default();
    for e in targets {
        let mut msg_ids: Vec<i64> = entry_parts(&e).iter()
            .map(|p| get_i64(p, "messageId")).collect();
        msg_ids.push(get_i64(&e, "previewMessageId"));
        msg_ids.push(get_i64(&e, "originalMessageId"));
        match app.tg.delete_messages(app, chat_id, &msg_ids).await {
            Ok(()) => {
                if let Some(entries) = cat.get_mut("entries").and_then(Value::as_array_mut) {
                    entries.retain(|x| get_str(x, "id") != get_str(&e, "id"));
                }
                if let Some(playlists) = cat.get_mut("playlists").and_then(Value::as_array_mut) {
                    for p in playlists {
                        if let Some(list) = p.get_mut("entryIds").and_then(Value::as_array_mut) {
                            list.retain(|id| id.as_str() != Some(get_str(&e, "id")));
                        }
                    }
                }
                ok += 1;
            }
            Err(_) => fail += 1,
        }
    }
    if ok > 0 {
        push_catalog(app, chat_id, cat).await?;
    }
    Ok(json!({"ok": ok, "fail": fail}))
}

pub async fn sync_open(
    app: &App, chat_id: &str, cat: &mut Value, first_image_cover_in: bool,
) -> Res<Value> {
    let channel_type = app.channel(chat_id)
        .map(|c| get_str(&c, "typeFilter").to_string()).unwrap_or_default();
    let first_image_cover = first_image_cover_in || channel_type == "multimedia";
    let limit = max_sync(app, chat_id);
    let mut known: HashSet<i64> = HashSet::new();
    let mut known_by_msg: HashMap<i64, Value> = HashMap::new();
    for e in cat.get("entries").and_then(Value::as_array).cloned().unwrap_or_default() {
        for p in entry_parts(&e) {
            known.insert(get_i64(&p, "messageId"));
            known_by_msg.insert(get_i64(&p, "messageId"), e.clone());
        }
        known.insert(get_i64(&e, "originalMessageId"));
        known.insert(get_i64(&e, "previewMessageId"));
        known_by_msg.insert(get_i64(&e, "originalMessageId"), e);
    }
    let mut msgs = Vec::new();
    let mut offset = (get_i64(cat, "syncCursor") / 1_048_576) as i32;
    while msgs.len() < limit {
        let want = 100.min(limit - msgs.len());
        let batch = app.tg.history(app, chat_id, offset, want).await?;
        if batch.is_empty() { break; }
        let n = batch.len();
        offset = batch.last().unwrap().id();
        msgs.extend(batch);
        if n < 100 { break; }
    }
    let reached_end = msgs.len() < limit;
    msgs.reverse();
    let mut added = 0usize;
    let mut group_id = cat.get("syncGroupId").cloned().unwrap_or(Value::Null);
    let mut group_title = cat.get("syncGroupTitle").cloned().unwrap_or(Value::Null);
    let mut group_cover = cat.get("syncGroupNormal").cloned()
        .filter(|v| !v.is_null())
        .or_else(|| cat.get("syncGroupSmall").cloned())
        .unwrap_or(Value::Null);
    let total_msgs = msgs.len();
    for m in &msgs {
        let td = to_td_id(m.id() as i64);
        if known.contains(&td) {
            if first_image_cover {
                if let Some(ke) = known_by_msg.get(&td) {
                    if ke.get("groupId").map(|v| !v.is_null()).unwrap_or(false) {
                        group_id = ke["groupId"].clone();
                        group_title = ke["groupTitle"].clone();
                        group_cover = if !ke["coverNormal"].is_null() {
                            ke["coverNormal"].clone()
                        } else { ke["coverSmall"].clone() };
                    }
                }
            }
            continue;
        }
        let Some(info) = doc_info(m) else { continue };
        if info.name.as_deref() == Some("wdcat.bin") { continue; }
        let is_image = info.kind == "photo"
            || type_of(info.name.as_deref().unwrap_or(""), info.mime.as_deref()) == "image";
        if first_image_cover && is_image {
            group_id = json!(uuid::Uuid::new_v4().to_string());
            let caption = info.caption.trim().to_string();
            group_title = json!(if !caption.is_empty() { caption } else {
                let n = info.name.clone().unwrap_or_else(|| "Grupo".into());
                n.rsplit_once('.').map(|(a, _)| a.to_string()).unwrap_or(n)
            });
            group_cover = match app.tg.download_whole(app, chat_id, m.id() as i64).await {
                Ok(b) if b.len() < 3_000_000 => json!(b64e(&b)),
                _ => Value::Null,
            };
            continue;
        }
        if is_dead_name(info.name.as_deref().unwrap_or("")) { continue; }
        let caption = info.caption.trim().to_string();
        let title = if !caption.is_empty() { caption }
            else if let Some(n) = &info.name { n.clone() }
            else { format!("Archivo {}", m.id()) };
        let typ = type_of(info.name.as_deref().unwrap_or(&title), info.mime.as_deref());
        let mut cover = match app.tg.download_thumb(app, chat_id, m.id() as i64).await {
            Ok(Some(t)) => json!(b64e(&t)),
            _ => Value::Null,
        };
        if first_image_cover && !group_id.is_null() {
            cover = group_cover.clone();
        }
        let entry = json!({
            "id": uuid::Uuid::new_v4().to_string(), "title": title,
            "artist": info.performer, "type": typ,
            "durationSec": info.duration, "size": info.size,
            "uploadedAt": now_iso(), "encrypted": false, "chunkMb": 1,
            "mimeType": info.mime,
            "chatId": chat_id.parse::<i64>().map(Value::from)
                .unwrap_or_else(|_| Value::String(chat_id.to_string())),
            "viaClient": true, "format": null,
            "streaming": typ == "video" || typ == "audio",
            "originalMessageId": td, "previewMessageId": 0,
            "tags": [], "userText": "",
            "parts": [{"messageId": td, "fileId": info.file_id,
                "fileUniqueId": null, "remoteName": info.name,
                "size": info.size, "remoteSize": info.size, "format": null}],
            "coverSmall": cover.clone(), "coverNormal": cover,
            "favorite": false, "positionSec": 0, "playlists": [],
            "groupId": if first_image_cover { group_id.clone() } else { Value::Null },
            "groupTitle": if first_image_cover { group_title.clone() } else { Value::Null },
        });
        if let Some(entries) = cat.get_mut("entries").and_then(Value::as_array_mut) {
            entries.push(entry);
        }
        added += 1;
        app.progress_text(format!(
            "Sincronizando: {added} añadidos ({total_msgs} mensajes en esta tanda)"));
    }
    let scanned_total = get_i64(cat, "syncScanned") + total_msgs as i64;
    let message;
    if let Some(obj) = cat.as_object_mut() {
        if reached_end {
            message = format!("Sincronización completa: {scanned_total} mensajes revisados en total, {added} nuevos en esta tanda.");
            obj.insert("syncCursor".into(), json!(0));
            obj.insert("syncComplete".into(), json!(true));
            obj.insert("syncScanned".into(), json!(0));
        } else {
            message = format!("Tanda de {total_msgs} mensajes ({added} nuevos; {scanned_total} revisados en total). Quedan mensajes más antiguos por sincronizar: vuelve a sincronizar para seguir desde donde quedó.");
            obj.insert("syncCursor".into(), json!(to_td_id(offset as i64)));
            obj.insert("syncComplete".into(), json!(false));
            obj.insert("syncScanned".into(), json!(scanned_total));
        }
        obj.insert("syncGroupId".into(), group_id);
        obj.insert("syncGroupTitle".into(), group_title);
        obj.insert("syncGroupSmall".into(), group_cover.clone());
        obj.insert("syncGroupNormal".into(), group_cover);
    } else {
        message = String::new();
    }
    push_catalog(app, chat_id, cat).await?;
    Ok(json!({"added": added, "message": message, "complete": reached_end}))
}

fn referenced_ids(cat: &Value) -> HashSet<i64> {
    let mut refs = HashSet::new();
    for e in cat.get("entries").and_then(Value::as_array).cloned().unwrap_or_default() {
        for p in entry_parts(&e) {
            refs.insert(get_i64(&p, "messageId"));
        }
        refs.insert(get_i64(&e, "originalMessageId"));
        refs.insert(get_i64(&e, "previewMessageId"));
    }
    refs
}

pub async fn find_dead(app: &App, chat_id: &str, cat: &Value) -> Res<Value> {
    let refs = referenced_ids(cat);
    let limit = max_sync(app, chat_id);
    let mut out: Vec<Value> = Vec::new();
    let (mut offset, mut scanned) = (0i32, 0usize);
    while scanned < limit {
        let batch = app.tg.history(app, chat_id, offset, 100).await?;
        if batch.is_empty() { break; }
        let n = batch.len();
        for m in &batch {
            scanned += 1;
            offset = m.id();
            if refs.contains(&to_td_id(m.id() as i64)) { continue; }
            let Some(info) = doc_info(m) else { continue };
            let name = info.name.clone().unwrap_or_default();
            if name == "wdcat.bin" || !is_dead_name(&name) { continue; }
            let date = crate::util::iso_from_unix(m.date().as_second());
            out.push(json!({
                "messageId": to_td_id(m.id() as i64),
                "name": if name.is_empty() { "(sin nombre)".to_string() } else { name },
                "size": info.size,
                "date": date[..16].replace('T', " "),
            }));
        }
        app.progress_text(format!(
            "Buscando archivos muertos: {scanned} mensajes revisados, {} encontrados",
            out.len()));
        if n < 100 { break; }
    }
    Ok(Value::Array(out))
}

pub async fn delete_dead(
    app: &App, chat_id: &str, cat: &Value, ids: &[i64],
) -> Res<Value> {
    let refs = referenced_ids(cat);
    let safe: Vec<i64> = ids.iter().cloned().filter(|id| !refs.contains(id)).collect();
    if !safe.is_empty() {
        app.tg.delete_messages(app, chat_id, &safe).await?;
    }
    Ok(json!(safe.len()))
}

pub async fn fetch_preview(app: &App, chat_id: &str, entry: &mut Value) -> bool {
    let password = app.effective_password(chat_id);
    let preview_id = get_i64(entry, "previewMessageId");
    if preview_id != 0 {
        if let Ok(f) = app.tg.download_whole(app, chat_id, preview_id).await {
            let bytes = if is_wdf1(&f) {
                decrypt1(&f, &password).unwrap_or_default()
            } else { f };
            if !bytes.is_empty() {
                let cover = b64e(&bytes);
                entry["coverSmall"] = json!(cover);
                entry["coverNormal"] = json!(cover);
                return true;
            }
        }
    }
    let mut ids = vec![get_i64(entry, "originalMessageId")];
    for p in entry_parts(entry) {
        ids.push(get_i64(&p, "messageId"));
    }
    ids.retain(|id| *id != 0);
    ids.sort_unstable();
    ids.dedup();
    for id in ids {
        if let Ok(Some(t)) = app.tg.download_thumb(app, chat_id, id).await {
            let cover = b64e(&t);
            entry["coverSmall"] = json!(cover);
            entry["coverNormal"] = json!(cover);
            return true;
        }
    }
    false
}
