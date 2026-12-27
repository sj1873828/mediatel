// mediatel Linux (prueba Tauri/Rust). Autor: Ángel
pub mod backup;
pub mod cli;
pub mod cover;
pub mod crypto;
pub mod msgid;
pub mod service;
pub mod store;
pub mod telegram;
pub mod util;

use serde_json::Value;
use std::collections::HashMap;
use std::sync::atomic::AtomicU16;
use std::sync::{Arc, Mutex as StdMutex};
use store::Store;
use telegram::Tg;
use util::Res;

pub const VERSION: &str = "0.1.2";

#[derive(Default)]
pub struct Diag {
    pub last_codec: Option<Value>,
    pub last_entry: Option<Value>,
    pub last_server_error: String,
    pub last_external: String,
    pub requests: Vec<String>,
}

pub struct App {
    store: StdMutex<Store>,
    pub tg: Tg,
    progress: StdMutex<Option<Arc<dyn Fn(Value) + Send + Sync>>>,
    pub streams: StdMutex<HashMap<String, (String, Value)>>,
    pub local_files: StdMutex<HashMap<String, String>>,
    pub server_port: AtomicU16,
    pub diag: StdMutex<Diag>,
    pub part_cache: StdMutex<HashMap<String, service::PartState>>,
    pub block_cache: StdMutex<HashMap<String, Vec<u8>>>,
}

impl App {
    pub fn new() -> Arc<App> {
        Arc::new(App {
            store: StdMutex::new(Store::init(store::data_dir())),
            tg: Tg::new(),
            progress: StdMutex::new(None),
            streams: StdMutex::new(HashMap::new()),
            local_files: StdMutex::new(HashMap::new()),
            server_port: AtomicU16::new(0),
            diag: StdMutex::new(Diag::default()),
            part_cache: StdMutex::new(HashMap::new()),
            block_cache: StdMutex::new(HashMap::new()),
        })
    }
    pub fn with_store<R>(&self, f: impl FnOnce(&mut Store) -> R) -> R {
        f(&mut self.store.lock().unwrap())
    }
    pub fn settings_snapshot(&self) -> Value {
        self.with_store(|s| s.settings.clone())
    }
    pub fn update_settings(&self, patch: Value) -> Res<Value> {
        self.with_store(|s| s.update(patch))
    }
    pub fn public_settings(&self) -> Value {
        self.with_store(|s| s.public_settings())
    }
    pub fn channels(&self) -> Vec<Value> {
        self.with_store(|s| s.channels())
    }
    pub fn channel(&self, chat_id: &str) -> Option<Value> {
        self.with_store(|s| s.channel(chat_id))
    }
    pub fn effective_password(&self, chat_id: &str) -> String {
        self.with_store(|s| s.effective_password(chat_id))
    }
    pub fn check_access(&self, chat_id: &str, pass: &str) -> bool {
        self.with_store(|s| s.check_access(chat_id, pass))
    }
    pub fn load_catalog(&self, chat_id: &str) -> Value {
        self.with_store(|s| s.load_catalog(chat_id))
    }
    pub fn save_catalog(&self, chat_id: &str, cat: &mut Value) -> Res<()> {
        self.with_store(|s| s.save_catalog(chat_id, cat))
    }
    pub fn data_dir(&self) -> std::path::PathBuf {
        self.with_store(|s| s.dir.clone())
    }
    pub fn secret_unreadable(&self) -> bool {
        self.with_store(|s| s.secret_unreadable)
    }
    pub fn set_progress(&self, f: Arc<dyn Fn(Value) + Send + Sync>) {
        *self.progress.lock().unwrap() = Some(f);
    }
    pub fn progress(&self, v: Value) {
        if let Some(f) = self.progress.lock().unwrap().clone() {
            f(v);
        }
    }
    pub fn progress_text(&self, t: impl Into<String>) {
        self.progress(Value::String(t.into()));
    }
    pub fn diag_log(&self, line: String) {
        let mut d = self.diag.lock().unwrap();
        d.requests.push(format!("{} {}", util::now_iso(), line));
        if d.requests.len() > 40 {
            d.requests.remove(0);
        }
    }
}

use serde_json::json;
use std::io::{BufRead, BufReader, Read, Seek, SeekFrom, Write};
use std::sync::atomic::Ordering;
use store::{chat_id_str, get_str};
use tauri::{Emitter, Manager};

fn find_players() -> Vec<&'static str> {
    let path = std::env::var("PATH").unwrap_or_default();
    let dirs: Vec<&str> = path.split(':').filter(|d| !d.is_empty()).collect();
    ["mpv", "vlc", "celluloid", "totem", "ffplay"]
        .into_iter()
        .filter(|name| {
            dirs.iter().any(|d| {
                let p = std::path::Path::new(d).join(name);
                #[cfg(unix)]
                {
                    use std::os::unix::fs::PermissionsExt;
                    std::fs::metadata(&p)
                        .map(|m| m.permissions().mode() & 0o111 != 0)
                        .unwrap_or(false)
                }
                #[cfg(not(unix))]
                { p.exists() }
            })
        })
        .collect()
}

fn mime_of(entry: &Value) -> String {
    let mime = get_str(entry, "mimeType");
    if !mime.is_empty() && mime != "application/octet-stream" {
        return mime.to_string();
    }
    let ext = get_str(entry, "title").rsplit('.').next()
        .unwrap_or("").to_lowercase();
    match ext.as_str() {
        "mp4" => "video/mp4", "webm" => "video/webm",
        "mkv" => "video/x-matroska", "mov" => "video/quicktime",
        "mp3" => "audio/mpeg", "flac" => "audio/flac",
        "ogg" => "audio/ogg", "opus" => "audio/opus",
        "m4a" => "audio/mp4", "jpg" | "jpeg" => "image/jpeg",
        "png" => "image/png", "webp" => "image/webp",
        "gif" => "image/gif", _ => "application/octet-stream",
    }.to_string()
}

// Detección de códec por cabecera (igual que codec.js): WebKitGTK
// reproduce H.264/AAC, VP8/VP9, AV1 y Opus/Vorbis, no HEVC.
fn sniff(head: &[u8], entry: &Value) -> Value {
    const VIDEO: [(&str, &str); 13] = [
        ("avc1", "H.264"), ("avc3", "H.264"), ("V_MPEG4/ISO/AVC", "H.264"),
        ("hvc1", "HEVC"), ("hev1", "HEVC"), ("V_MPEGH/ISO/HEVC", "HEVC"),
        ("av01", "AV1"), ("V_AV1", "AV1"), ("vp09", "VP9"), ("V_VP9", "VP9"),
        ("vp08", "VP8"), ("V_VP8", "VP8"), ("mp4v", "MPEG-4"),
    ];
    const AUDIO: [(&str, &str); 11] = [
        ("mp4a", "AAC"), ("A_AAC", "AAC"), ("Opus", "Opus"),
        ("A_OPUS", "Opus"), ("A_VORBIS", "Vorbis"), ("ac-3", "AC-3"),
        ("A_AC3", "AC-3"), ("ec-3", "E-AC-3"), ("A_EAC3", "E-AC-3"),
        ("A_FLAC", "FLAC"), ("fLaC", "FLAC"),
    ];
    let find = |table: &[(&'static str, &'static str)]| -> Option<&'static str> {
        table.iter()
            .find(|(mark, _)| head.windows(mark.len()).any(|w| w == mark.as_bytes()))
            .map(|(_, name)| *name)
    };
    if head.is_empty() {
        return json!({"video": null, "audio": null, "playable": null});
    }
    let video = find(&VIDEO);
    let audio = find(&AUDIO);
    let playable_video = ["H.264", "VP9", "VP8", "AV1"];
    let playable_audio = ["AAC", "Opus", "Vorbis", "FLAC", "MP3"];
    let playable: Value = if let Some(v) = video {
        json!(playable_video.contains(&v)
            && audio.map(|a| playable_audio.contains(&a)).unwrap_or(true))
    } else if let Some(a) = audio {
        if get_str(entry, "type") == "audio" {
            json!(playable_audio.contains(&a))
        } else { Value::Null }
    } else {
        Value::Null
    };
    json!({"video": video, "audio": audio, "playable": playable})
}

async fn sniff_entry(app: &App, chat_id: &str, entry: &Value) -> Value {
    let size = entry.get("size").and_then(Value::as_i64).unwrap_or(0).max(0) as u64;
    let head_len = (1024 * 1024u64).min(if size > 0 { size } else { 1024 * 1024 });
    match service::read_entry_range(app, chat_id, entry, 0, head_len).await {
        Ok(head) => {
            let info = sniff(&head, entry);
            if info["playable"].is_null() && size > 1024 * 1024 {
                let tail_len = (2 * 1024 * 1024u64).min(size);
                if let Ok(tail) = service::read_entry_range(
                    app, chat_id, entry, size - tail_len, tail_len).await {
                    let t = sniff(&tail, entry);
                    if !t["video"].is_null() || !t["audio"].is_null() {
                        return t;
                    }
                }
            }
            info
        }
        Err(e) => json!({"video": null, "audio": null, "playable": null,
            "error": e}),
    }
}

// Servidor local de rangos (127.0.0.1, puerto libre): respuesta
// acotada a 4 MiB, primer trozo antes de cabeceras, igual que
// stream-server.js de Electron.
const MAX_RESPONSE: u64 = 4 * 1024 * 1024;
const STREAM_CHUNK: u64 = 1024 * 1024;

fn start_server(app: Arc<App>) -> u16 {
    let listener = match std::net::TcpListener::bind("127.0.0.1:0") {
        Ok(l) => l,
        Err(_) => return 0,
    };
    let port = listener.local_addr().map(|a| a.port()).unwrap_or(0);
    app.server_port.store(port, Ordering::Relaxed);
    std::thread::spawn(move || {
        for stream in listener.incoming() {
            if let Ok(stream) = stream {
                let app = app.clone();
                std::thread::spawn(move || handle_http(app, stream));
            }
        }
    });
    port
}

fn http_reply(stream: &mut std::net::TcpStream, status: &str,
              headers: &[(&str, String)], body: &[u8]) {
    let mut head = format!("HTTP/1.1 {status}\r\n");
    for (k, v) in headers {
        head.push_str(&format!("{k}: {v}\r\n"));
    }
    head.push_str("Connection: close\r\n\r\n");
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(body);
    let _ = stream.flush();
}

fn parse_range(range: Option<&str>, total: u64) -> Option<(u64, u64, bool)> {
    // (start, end, parcial); None = 416
    let Some(range) = range else {
        return Some((0, total - 1, false));
    };
    let spec = range.trim().strip_prefix("bytes=")?;
    let (a, b) = spec.split_once('-')?;
    if a.is_empty() && b.is_empty() {
        return None;
    }
    let (start, mut end) = if !a.is_empty() {
        let start: u64 = a.parse().ok()?;
        let end = if b.is_empty() { total - 1 }
            else { b.parse::<u64>().ok()?.min(total - 1) };
        (start, end)
    } else {
        let n: u64 = b.parse().ok()?;
        (total.saturating_sub(n), total - 1)
    };
    if start > end || start >= total {
        return None;
    }
    let mut partial = true;
    if end - start + 1 > MAX_RESPONSE {
        end = start + MAX_RESPONSE - 1;
        partial = true;
    }
    Some((start, end, partial))
}

fn handle_http(app: Arc<App>, mut stream: std::net::TcpStream) {
    let mut reader = BufReader::new(match stream.try_clone() {
        Ok(s) => s,
        Err(_) => return,
    });
    let mut request_line = String::new();
    if reader.read_line(&mut request_line).is_err() {
        return;
    }
    let mut range: Option<String> = None;
    loop {
        let mut line = String::new();
        match reader.read_line(&mut line) {
            Ok(0) => break,
            Ok(_) => {
                let line = line.trim_end();
                if line.is_empty() { break; }
                if let Some((k, v)) = line.split_once(':') {
                    if k.eq_ignore_ascii_case("range") {
                        range = Some(v.trim().to_string());
                    }
                }
            }
            Err(_) => return,
        }
    }
    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or("GET").to_string();
    let path = parts.next().unwrap_or("/").to_string();
    let path = path.split('?').next().unwrap_or("/").to_string();
    let mut seg = path.split('/');
    let _ = seg.next();
    let kind = seg.next().unwrap_or("").to_string();
    let token = seg.next().unwrap_or("").to_string();
    if kind == "local" {
        let file = app.local_files.lock().unwrap().get(&token).cloned();
        if let Some(file) = file {
            serve_local(&mut stream, &method, range.as_deref(), &file);
            return;
        }
    }
    app.diag_log(format!("{method} {kind} rango={}",
        range.as_deref().unwrap_or("-")));
    let target = app.streams.lock().unwrap().get(&token).cloned();
    if kind != "stream" || target.is_none() {
        http_reply(&mut stream, "404 Not Found", &[], &[]);
        return;
    }
    let (chat_id, entry) = target.unwrap();
    let total = {
        let s = entry.get("size").and_then(Value::as_i64).unwrap_or(0);
        if s > 0 { s as u64 } else {
            service::entry_parts(&entry).iter()
                .map(|p| p.get("size").and_then(Value::as_i64).unwrap_or(0).max(0) as u64)
                .sum()
        }
    };
    if total == 0 {
        http_reply(&mut stream, "404 Not Found",
            &[("Content-Type", "text/plain; charset=utf-8".into())],
            "Sin tamaño en el catálogo".as_bytes());
        return;
    }
    let Some((start, end, partial)) = parse_range(range.as_deref(), total) else {
        http_reply(&mut stream, "416 Range Not Satisfiable",
            &[("Content-Range", format!("bytes */{total}"))], &[]);
        return;
    };
    let mime = mime_of(&entry);
    let headers = vec![
        ("Content-Type", mime),
        ("Accept-Ranges", "bytes".to_string()),
        ("Content-Length", (end - start + 1).to_string()),
        ("Cache-Control", "no-store".to_string()),
        ("Content-Range", format!("bytes {start}-{end}/{total}")),
    ];
    let status = if partial { "206 Partial Content" } else { "200 OK" };
    if method == "HEAD" {
        http_reply(&mut stream, status, &headers, &[]);
        return;
    }
    // Primer trozo antes de cabeceras: error claro si Telegram o
    // el descifrado fallan.
    let first_len = STREAM_CHUNK.min(end - start + 1);
    let first = tauri::async_runtime::block_on(
        service::read_entry_range(&app, &chat_id, &entry, start, first_len));
    let mut buf = match first {
        Ok(b) if !b.is_empty() => b,
        Ok(_) => {
            http_reply(&mut stream, "502 Bad Gateway",
                &[("Content-Type", "text/plain; charset=utf-8".into())],
                "Telegram no devolvió datos".as_bytes());
            return;
        }
        Err(e) => {
            app.diag.lock().unwrap().last_server_error = e.clone();
            app.diag_log(format!("ERROR servidor: {e}"));
            app.progress_text(format!("Error reproduciendo: {e}"));
            http_reply(&mut stream, "502 Bad Gateway",
                &[("Content-Type", "text/plain; charset=utf-8".into())],
                format!("No se pudo leer de Telegram: {e}").as_bytes());
            return;
        }
    };
    let mut head = format!("HTTP/1.1 {status}\r\n");
    for (k, v) in &headers {
        head.push_str(&format!("{k}: {v}\r\n"));
    }
    head.push_str("Connection: close\r\n\r\n");
    if stream.write_all(head.as_bytes()).is_err() {
        return;
    }
    let mut pos = start;
    while pos <= end {
        if buf.is_empty() { break; }
        let take = buf.len().min((end - pos + 1) as usize);
        if stream.write_all(&buf[..take]).is_err() {
            return; // el reproductor cerró: no seguir descargando
        }
        pos += take as u64;
        if pos > end { break; }
        let want = STREAM_CHUNK.min(end - pos + 1);
        match tauri::async_runtime::block_on(
            service::read_entry_range(&app, &chat_id, &entry, pos, want)) {
            Ok(b) => buf = b,
            Err(_) => return,
        }
    }
    let _ = stream.flush();
}

fn serve_local(stream: &mut std::net::TcpStream, method: &str,
               range: Option<&str>, file: &str) {
    let Ok(mut f) = std::fs::File::open(file) else {
        http_reply(stream, "404 Not Found", &[], &[]);
        return;
    };
    let total = f.metadata().map(|m| m.len()).unwrap_or(0);
    if total == 0 {
        http_reply(stream, "404 Not Found", &[], &[]);
        return;
    }
    let Some((start, end, partial)) = parse_range(range, total) else {
        http_reply(stream, "416 Range Not Satisfiable",
            &[("Content-Range", format!("bytes */{total}"))], &[]);
        return;
    };
    let headers = vec![
        ("Content-Type", "application/octet-stream".to_string()),
        ("Accept-Ranges", "bytes".to_string()),
        ("Content-Length", (end - start + 1).to_string()),
        ("Cache-Control", "no-store".to_string()),
        ("Content-Range", format!("bytes {start}-{end}/{total}")),
    ];
    let status = if partial { "206 Partial Content" } else { "200 OK" };
    if method == "HEAD" {
        http_reply(stream, status, &headers, &[]);
        return;
    }
    let mut head = format!("HTTP/1.1 {status}\r\n");
    for (k, v) in &headers {
        head.push_str(&format!("{k}: {v}\r\n"));
    }
    head.push_str("Connection: close\r\n\r\n");
    if stream.write_all(head.as_bytes()).is_err() { return; }
    if f.seek(SeekFrom::Start(start)).is_err() { return; }
    let mut left = end - start + 1;
    let mut buf = vec![0u8; 256 * 1024];
    while left > 0 {
        let want = buf.len().min(left as usize);
        match f.read(&mut buf[..want]) {
            Ok(0) => break,
            Ok(n) => {
                if stream.write_all(&buf[..n]).is_err() { return; }
                left -= n as u64;
            }
            Err(_) => return,
        }
    }
    let _ = stream.flush();
}

fn arg_str(args: &[Value], i: usize) -> String {
    match args.get(i) {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Number(n)) => n.to_string(),
        _ => String::new(),
    }
}
fn arg_chat(args: &[Value], i: usize) -> String {
    chat_id_str(args.get(i))
}

async fn dispatch(
    app: &Arc<App>, handle: &tauri::AppHandle, name: &str, args: &[Value],
) -> Res<Value> {
    use tauri_plugin_dialog::DialogExt;
    match name {
        "settings" => Ok(app.public_settings()),
        "saveSettings" => {
            let patch = args.first().cloned().unwrap_or(json!({}));
            app.update_settings(patch)
        }
        "tgState" => {
            let (auth_state, last_error) = app.tg.state().await;
            Ok(json!({"authState": auth_state, "lastError": last_error}))
        }
        "tgConnect" => {
            let ok = app.tg.connect(app).await?;
            let (auth_state, last_error) = app.tg.state().await;
            Ok(json!({"ok": ok, "authState": auth_state, "lastError": last_error}))
        }
        "tgLogin" => {
            let app2 = app.clone();
            let handle2 = handle.clone();
            let on_prompt: Arc<dyn Fn(&str) + Send + Sync> = Arc::new(move |kind| {
                let _ = handle2.emit("auth-prompt", kind.to_string());
            });
            tauri::async_runtime::spawn(async move {
                let _ = app2.tg.login(&app2, on_prompt).await;
            });
            Ok(json!({"started": true}))
        }
        "tgSubmitCode" => {
            app.tg.submit_code(&arg_str(args, 0));
            Ok(json!(true))
        }
        "tgSubmitPassword" => {
            app.tg.submit_password(&arg_str(args, 0));
            Ok(json!(true))
        }
        "tgLogout" => {
            app.tg.logout(app).await;
            Ok(json!(true))
        }
        "listChats" => {
            let limit = args.first().and_then(Value::as_u64).unwrap_or(200) as usize;
            let chats = app.tg.list_chats(app, limit).await?;
            Ok(Value::Array(chats.into_iter()
                .map(|(chat_id, title)| json!({"chatId": chat_id, "title": title}))
                .collect()))
        }
        "checkAccess" => Ok(json!(app.check_access(
            &arg_chat(args, 0), &arg_str(args, 1)))),
        "loadChannel" => {
            let create = args.get(1).and_then(Value::as_bool).unwrap_or(true);
            Ok(service::load_channel(app, &arg_chat(args, 0), create).await)
        }
        "refreshChannel" => {
            service::refresh_channel(app, &arg_chat(args, 0)).await
        }
        "pushCatalog" => {
            let mut cat = args.get(1).cloned().unwrap_or(json!({}));
            service::push_catalog(app, &arg_chat(args, 0), &mut cat).await
        }
        "createWdcat" => {
            service::create_wdcat_if_missing(app, &arg_chat(args, 0)).await
        }
        "saveCatalogLocal" => {
            let mut cat = args.get(1).cloned().unwrap_or(json!({}));
            app.save_catalog(&arg_chat(args, 0), &mut cat)?;
            Ok(json!(true))
        }
        "syncOpen" => {
            let mut cat = args.get(1).cloned().unwrap_or(json!({}));
            let first = args.get(2).and_then(Value::as_bool).unwrap_or(false);
            service::sync_open(app, &arg_chat(args, 0), &mut cat, first).await
        }
        "findDead" => {
            let cat = args.get(1).cloned().unwrap_or(json!({}));
            service::find_dead(app, &arg_chat(args, 0), &cat).await
        }
        "deleteDead" => {
            let cat = args.get(1).cloned().unwrap_or(json!({}));
            let ids: Vec<i64> = args.get(2).and_then(Value::as_array)
                .map(|a| a.iter().filter_map(Value::as_i64).collect())
                .unwrap_or_default();
            service::delete_dead(app, &arg_chat(args, 0), &cat, &ids).await
        }
        "deleteEntries" => {
            let mut cat = args.get(1).cloned().unwrap_or(json!({}));
            let ids: Vec<String> = args.get(2).and_then(Value::as_array)
                .map(|a| a.iter().filter_map(|v| v.as_str().map(String::from)).collect())
                .unwrap_or_default();
            service::delete_entries(app, &arg_chat(args, 0), &mut cat, &ids).await
        }
        "fetchPreview" => {
            let mut entry = args.get(1).cloned().unwrap_or(json!({}));
            let ok = service::fetch_preview(app, &arg_chat(args, 0), &mut entry).await;
            Ok(json!({"ok": ok, "entry": entry}))
        }
        "completeCovers" => {
            let chat_id = arg_chat(args, 0);
            let mut cat = args.get(1).cloned().unwrap_or(json!({}));
            let mut done = 0;
            let entries = cat.get("entries").and_then(Value::as_array)
                .cloned().unwrap_or_default();
            let mut new_entries = Vec::new();
            for mut e in entries {
                if e["coverSmall"].is_null() && e["coverNormal"].is_null() {
                    app.progress_text(format!(
                        "Completando portadas: {}", get_str(&e, "title")));
                    if service::fetch_preview(app, &chat_id, &mut e).await {
                        done += 1;
                    }
                }
                new_entries.push(e);
            }
            cat["entries"] = Value::Array(new_entries);
            if done > 0 {
                cat = service::push_catalog(app, &chat_id, &mut cat).await?;
            }
            Ok(json!({"done": done, "catalog": cat}))
        }
        "webdavRestore" => {
            service::webdav_restore(app, &arg_chat(args, 0)).await
        }
        "pickFiles" => {
            let files = handle.dialog().file().blocking_pick_files();
            Ok(Value::Array(files.unwrap_or_default().into_iter()
                .map(|f| json!(f.to_string())).collect()))
        }
        "localFileUrl" => {
            let token = uuid::Uuid::new_v4().to_string();
            app.local_files.lock().unwrap()
                .insert(token.clone(), arg_str(args, 0));
            Ok(json!(format!("http://127.0.0.1:{}/local/{token}",
                app.server_port.load(Ordering::Relaxed))))
        }
        "upload" => {
            let mut cat = args.get(1).cloned().unwrap_or(json!({}));
            let cover = args.get(3).and_then(Value::as_str).map(String::from);
            let duration = args.get(4).and_then(Value::as_i64).unwrap_or(0);
            service::upload(app, &arg_chat(args, 0), &mut cat, &arg_str(args, 2),
                cover.as_deref(), duration,
                service::UploadOptions { encrypt: None, chunk_mb: None }).await
        }
        _ => dispatch2(app, handle, name, args).await,
    }
}

async fn dispatch2(
    app: &Arc<App>, handle: &tauri::AppHandle, name: &str, args: &[Value],
) -> Res<Value> {
    use tauri_plugin_dialog::DialogExt;
    let downloads = std::env::var("HOME")
        .map(|h| format!("{h}/Downloads")).unwrap_or_default();
    match name {
        "streamUrl" => {
            let chat_id = arg_chat(args, 0);
            let entry = args.get(1).cloned().unwrap_or(json!({}));
            let token = uuid::Uuid::new_v4().to_string();
            app.streams.lock().unwrap()
                .insert(token.clone(), (chat_id.clone(), entry.clone()));
            let url = format!("http://127.0.0.1:{}/stream/{token}",
                app.server_port.load(Ordering::Relaxed));
            let info = sniff_entry(app, &chat_id, &entry).await;
            {
                let mut d = app.diag.lock().unwrap();
                d.last_codec = Some(info.clone());
                d.last_entry = Some(json!({
                    "title": entry["title"], "type": entry["type"],
                    "size": entry["size"],
                    "encrypted": entry.get("encrypted")
                        .and_then(Value::as_bool).unwrap_or(false),
                }));
            }
            app.diag_log(format!("streamUrl {} codec={}+{} playable={}{}",
                get_str(&entry, "title"),
                info["video"].as_str().unwrap_or("?"),
                info["audio"].as_str().unwrap_or("?"),
                info["playable"],
                info["error"].as_str()
                    .map(|e| format!(" error={e}")).unwrap_or_default()));
            let mut out = info;
            out["url"] = json!(url);
            out["players"] = json!(find_players());
            Ok(out)
        }
        "externalPlayer" => {
            let chat_id = arg_chat(args, 0);
            let entry = args.get(1).cloned().unwrap_or(json!({}));
            let token = uuid::Uuid::new_v4().to_string();
            app.streams.lock().unwrap().insert(token.clone(), (chat_id, entry));
            let url = format!("http://127.0.0.1:{}/stream/{token}",
                app.server_port.load(Ordering::Relaxed));
            for player in find_players() {
                match std::process::Command::new(player).arg(&url)
                    .stdin(std::process::Stdio::null())
                    .stdout(std::process::Stdio::null())
                    .stderr(std::process::Stdio::null())
                    .spawn() {
                    Ok(_) => {
                        app.diag.lock().unwrap().last_external = player.to_string();
                        app.diag_log(format!("externo abierto: {player}"));
                        return Ok(json!(player));
                    }
                    Err(_) => continue,
                }
            }
            app.diag.lock().unwrap().last_external = "ninguno encontrado".into();
            Err("No hay reproductor externo instalado. En Arch instala mpv con: sudo pacman -S mpv".into())
        }
        "downloadEntry" => {
            let dir = handle.dialog().file()
                .set_directory(&downloads).blocking_pick_folder();
            match dir {
                None => Ok(Value::Null),
                Some(dir) => {
                    let entry = args.get(1).cloned().unwrap_or(json!({}));
                    let dest = service::download_entry(
                        app, &arg_chat(args, 0), &entry, &dir.to_string()).await?;
                    Ok(json!(dest))
                }
            }
        }
        "downloadGroup" => {
            let dir = handle.dialog().file()
                .set_directory(&downloads).blocking_pick_folder();
            match dir {
                None => Ok(Value::Null),
                Some(dir) => {
                    let cat = args.get(1).cloned().unwrap_or(json!({}));
                    let dest = service::download_group(
                        app, &arg_chat(args, 0), &cat,
                        &arg_str(args, 2), &dir.to_string()).await?;
                    Ok(json!(dest))
                }
            }
        }
        "pickBackup" => {
            let file = handle.dialog().file()
                .add_filter("Copia mediatel", &["mediatel", "wdfotos"])
                .add_filter("Todos", &["*"])
                .blocking_pick_file();
            Ok(match file {
                Some(f) => json!(f.to_string()),
                None => Value::Null,
            })
        }
        "importBackup" => {
            let data = std::fs::read(arg_str(args, 0))
                .map_err(|e| e.to_string())?;
            backup::import_bytes(app, &data, &arg_str(args, 1))
        }
        "exportBackup" => {
            let file = handle.dialog().file()
                .set_directory(&downloads)
                .set_file_name("mediatel.mediatel")
                .blocking_save_file();
            match file {
                None => Ok(Value::Null),
                Some(file) => {
                    let path = file.to_string();
                    let bytes = backup::export_bytes(app, &arg_str(args, 0))?;
                    std::fs::write(&path, bytes).map_err(|e| e.to_string())?;
                    Ok(json!(path))
                }
            }
        }
        "exportPlainBackup" => {
            let file = handle.dialog().file()
                .set_directory(&downloads)
                .set_file_name(backup::plain_file_name())
                .add_filter("Markdown", &["md"])
                .blocking_save_file();
            match file {
                None => Ok(Value::Null),
                Some(file) => {
                    let path = file.to_string();
                    std::fs::write(&path, backup::plain_markdown(app))
                        .map_err(|e| e.to_string())?;
                    #[cfg(unix)]
                    {
                        use std::os::unix::fs::PermissionsExt;
                        let _ = std::fs::set_permissions(&path,
                            std::fs::Permissions::from_mode(0o600));
                    }
                    Ok(json!(path))
                }
            }
        }
        "diagnostics" => {
            let (auth_state, last_error) = app.tg.state().await;
            let d = app.diag.lock().unwrap();
            let requests: Vec<String> = d.requests.iter()
                .rev().take(25).rev().cloned().collect();
            Ok(json!({
                "version": VERSION, "platform": "linux (tauri)",
                "arch": std::env::consts::ARCH,
                "session": {"authState": auth_state, "lastError": last_error},
                "players": find_players(),
                "serverPort": app.server_port.load(Ordering::Relaxed),
                "lastEntry": d.last_entry, "lastCodec": d.last_codec,
                "lastServerError": d.last_server_error,
                "lastExternal": d.last_external,
                "requests": requests,
            }))
        }
        "openExternal" => {
            let url = arg_str(args, 0);
            std::process::Command::new("xdg-open").arg(&url)
                .stdin(std::process::Stdio::null())
                .stdout(std::process::Stdio::null())
                .stderr(std::process::Stdio::null())
                .spawn().map_err(|e| e.to_string())?;
            Ok(json!(true))
        }
        _ => Err(format!("Comando no conocido: {name}")),
    }
}

#[tauri::command]
async fn api_call(
    state: tauri::State<'_, Arc<App>>,
    handle: tauri::AppHandle,
    name: String,
    args: Vec<Value>,
) -> Result<Value, String> {
    let app = state.inner().clone();
    Ok(match dispatch(&app, &handle, &name, &args).await {
        Ok(data) => json!({"ok": true, "data": data}),
        Err(e) => json!({"ok": false, "error": e}),
    })
}

pub fn run() {
    let args: Vec<String> = std::env::args().skip(1)
        .filter(|a| a != "--no-sandbox")
        .collect();
    // Modo terminal antes de abrir ventana (sin pantalla vale).
    if cli::is_cli(&args) {
        let app = App::new();
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .enable_all().build().expect("runtime tokio");
        let code = runtime.block_on(cli::run(&app, &args));
        std::process::exit(code);
    }
    if !args.is_empty() {
        // Argumento no conocido: mismo error que la CLI.
        let app = App::new();
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .enable_all().build().expect("runtime tokio");
        let code = runtime.block_on(cli::run(&app, &args));
        std::process::exit(code);
    }
    if std::env::var("DISPLAY").map(|v| v.is_empty()).unwrap_or(true)
        && std::env::var("WAYLAND_DISPLAY").map(|v| v.is_empty()).unwrap_or(true) {
        eprintln!("mediatel: no hay pantalla gráfica (DISPLAY vacío, p. ej. por SSH).");
        eprintln!("Usa los comandos de terminal: estado, canales, subir, ayuda.");
        std::process::exit(3);
    }
    let app = App::new();
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .manage(app.clone())
        .invoke_handler(tauri::generate_handler![api_call])
        .setup(move |tauri_app| {
            let handle = tauri_app.handle().clone();
            let app2 = app.clone();
            app.set_progress(Arc::new(move |v| {
                let _ = handle.emit("progress", v);
            }));
            start_server(app.clone());
            // Conectar solo si ya hay sesión guardada; sin
            // telemetría ni comprobación de actualizaciones.
            let s = app.settings_snapshot();
            let has_api = match s.get("apiId") {
                Some(Value::Number(n)) => n.as_i64().unwrap_or(0) != 0,
                _ => !get_str(&s, "apiId").is_empty(),
            };
            if has_api && !get_str(&s, "session").is_empty() {
                tauri::async_runtime::spawn(async move {
                    let _ = app2.tg.connect(&app2).await;
                });
            }
            let _ = tauri_app.get_webview_window("main");
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("error al ejecutar mediatel Tauri");
}
