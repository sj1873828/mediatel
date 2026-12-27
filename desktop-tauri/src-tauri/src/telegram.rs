// Cliente Telegram (MTProto, grammers) de mediatel Tauri.
// La sesión se comparte con la versión Electron: en settings.json
// vive la StringSession de teleproto ("1" + base64 de dc u8 +
// longitud u16BE + dirección + puerto u16BE + auth_key de 256
// bytes). Aquí se convierte a sesión grammers (dc_id + auth_key)
// y, tras iniciar sesión o conectar, se vuelve a escribir en el
// mismo formato, sin romper el archivo de Electron. Autor: Ángel
use crate::msgid::{to_server_id, to_td_id};
use crate::store::get_str;
use crate::util::{b64d, b64e, Res};
use crate::App;
use grammers_client::media::Media;
use grammers_client::message::{InputMessage, Message};
use grammers_client::{Client, SignInError};
use grammers_session::storages::MemorySession;
use grammers_session::types::{PeerId, PeerRef};
use grammers_session::{Session, SessionData};
use serde_json::json;
use std::collections::HashMap;
use std::io::Cursor;
use std::net::SocketAddrV4;
use std::pin::Pin;
use std::sync::{Arc, Mutex as StdMutex};
use std::task::{Context, Poll};
use tokio::io::{AsyncRead, ReadBuf};
use tokio::sync::{oneshot, Mutex};

pub fn parse_string_session(s: &str) -> Option<(i32, String, u16, [u8; 256])> {
    let s = s.trim();
    if !s.starts_with('1') || s.len() < 2 {
        return None;
    }
    let body = &s[1..];
    let raw = b64d(body).ok()?;
    if raw.is_empty() {
        return None;
    }
    let dc = raw[0] as i32;
    let (addr, port, key_off) = if body.len() == 352 {
        // Formato antiguo de telethon/teleproto: IPv4 en crudo.
        if raw.len() < 7 + 256 {
            return None;
        }
        (
            format!("{}.{}.{}.{}", raw[1], raw[2], raw[3], raw[4]),
            u16::from_be_bytes([raw[5], raw[6]]),
            7,
        )
    } else {
        if raw.len() < 3 {
            return None;
        }
        let addr_len = u16::from_be_bytes([raw[1], raw[2]]) as usize;
        if addr_len > 100 {
            // IPv6 en crudo (16 bytes), como en teleproto.
            if raw.len() < 1 + 16 + 2 + 256 {
                return None;
            }
            let mut octets = [0u8; 16];
            octets.copy_from_slice(&raw[1..17]);
            (
                std::net::Ipv6Addr::from(octets).to_string(),
                u16::from_be_bytes([raw[17], raw[18]]),
                19,
            )
        } else {
            if raw.len() < 3 + addr_len + 2 + 256 {
                return None;
            }
            (
                String::from_utf8_lossy(&raw[3..3 + addr_len]).to_string(),
                u16::from_be_bytes([raw[3 + addr_len], raw[4 + addr_len]]),
                5 + addr_len,
            )
        }
    };
    if raw.len() < key_off + 256 {
        return None;
    }
    let mut key = [0u8; 256];
    key.copy_from_slice(&raw[key_off..key_off + 256]);
    Some((dc, addr, port, key))
}

pub fn make_string_session(dc: i32, addr: &str, port: u16, key: &[u8; 256]) -> String {
    let mut raw = Vec::with_capacity(1 + 2 + addr.len() + 2 + 256);
    raw.push(dc as u8);
    raw.extend_from_slice(&(addr.len() as u16).to_be_bytes());
    raw.extend_from_slice(addr.as_bytes());
    raw.extend_from_slice(&port.to_be_bytes());
    raw.extend_from_slice(key);
    format!("1{}", b64e(&raw))
}

struct Inner {
    client: Option<Client>,
    session: Option<Arc<MemorySession>>,
    fingerprint: String,
    auth_state: String,
    last_error: String,
    me_id: Option<String>,
    peers: HashMap<String, PeerRef>,
    msg_cache: HashMap<String, Message>,
}

pub struct Tg {
    inner: Mutex<Inner>,
    pending_code: StdMutex<Option<oneshot::Sender<String>>>,
    pending_password: StdMutex<Option<oneshot::Sender<String>>>,
}

impl Tg {
    pub fn new() -> Tg {
        Tg {
            inner: Mutex::new(Inner {
                client: None,
                session: None,
                fingerprint: String::new(),
                auth_state: "closed".into(),
                last_error: String::new(),
                me_id: None,
                peers: HashMap::new(),
                msg_cache: HashMap::new(),
            }),
            pending_code: StdMutex::new(None),
            pending_password: StdMutex::new(None),
        }
    }
    pub async fn state(&self) -> (String, String) {
        let inner = self.inner.lock().await;
        (inner.auth_state.clone(), inner.last_error.clone())
    }
    pub async fn ready(&self) -> bool {
        self.inner.lock().await.auth_state == "ready"
    }
    pub fn submit_code(&self, code: &str) {
        if let Some(tx) = self.pending_code.lock().unwrap().take() {
            let _ = tx.send(code.trim().to_string());
        }
    }
    pub fn submit_password(&self, password: &str) {
        if let Some(tx) = self.pending_password.lock().unwrap().take() {
            let _ = tx.send(password.to_string());
        }
    }
}

fn fingerprint(app: &App) -> String {
    let s = app.settings_snapshot();
    format!(
        "{}|{}|{}",
        s.get("apiId").map(|v| v.to_string()).unwrap_or_default(),
        get_str(&s, "apiHash"),
        get_str(&s, "session")
    )
}

impl Tg {
    async fn build(&self, app: &App) -> Res<Client> {
        let s = app.settings_snapshot();
        let api_id: i32 = match s.get("apiId") {
            Some(serde_json::Value::Number(n)) => n.as_i64().unwrap_or(0) as i32,
            _ => get_str(&s, "apiId").trim().parse().unwrap_or(0),
        };
        if api_id == 0 || get_str(&s, "apiHash").is_empty() {
            return Err("Faltan api_id y api_hash en Ajustes".into());
        }
        let mut data = SessionData::default();
        if let Some((dc, addr, port, key)) = parse_string_session(get_str(&s, "session")) {
            data.home_dc = dc;
            if let Some(opt) = data.dc_options.get_mut(&dc) {
                opt.auth_key = Some(key);
                if let Ok(ip) = addr.parse::<std::net::Ipv4Addr>() {
                    opt.ipv4 = SocketAddrV4::new(ip, port);
                }
            } else {
                // DC desconocido: se crea con la dirección guardada.
                if let Ok(ip) = addr.parse::<std::net::Ipv4Addr>() {
                    let mut opt = data.dc_options.values().next().cloned().ok_or("sin DC")?;
                    opt.id = dc;
                    opt.ipv4 = SocketAddrV4::new(ip, port);
                    opt.auth_key = Some(key);
                    data.dc_options.insert(dc, opt);
                }
            }
        }
        let session = Arc::new(MemorySession::from(data));
        let params = grammers_client::sender::ConnectionParams {
            device_model: "mediatel Linux".into(),
            system_version: "Linux".into(),
            app_version: "0.1.0".into(),
            system_lang_code: "es".into(),
            lang_code: "es".into(),
            ..Default::default()
        };
        let pool =
            grammers_client::sender::SenderPool::with_configuration(session.clone(), api_id, params);
        let client = Client::new(pool.handle);
        let runner = pool.runner;
        let mut updates = pool.updates;
        tokio::spawn(async move { runner.run().await });
        // mediatel no procesa actualizaciones en vivo; se drenan
        // para que el canal no se llene.
        tokio::spawn(async move { while updates.recv().await.is_some() {} });
        let mut inner = self.inner.lock().await;
        inner.client = Some(client.clone());
        inner.session = Some(session);
        inner.fingerprint = fingerprint(app);
        inner.peers.clear();
        inner.msg_cache.clear();
        Ok(client)
    }

    async fn client(&self, app: &App) -> Res<Client> {
        {
            let inner = self.inner.lock().await;
            if let Some(c) = &inner.client {
                if inner.fingerprint == fingerprint(app) {
                    return Ok(c.clone());
                }
            }
        }
        // La sesión/ajustes cambiaron (importar copia, login en
        // terminal…): se recrea el cliente, igual que en Electron.
        self.disconnect().await;
        self.build(app).await
    }

    async fn disconnect(&self) {
        let mut inner = self.inner.lock().await;
        if let Some(c) = inner.client.take() {
            c.disconnect();
        }
        inner.session = None;
        inner.peers.clear();
        inner.msg_cache.clear();
        if inner.auth_state == "ready" {
            inner.auth_state = "closed".into();
        }
    }

    async fn save_session(&self, app: &App) {
        let session = {
            let inner = self.inner.lock().await;
            inner.session.clone()
        };
        let Some(session) = session else { return };
        let Ok(dc) = session.home_dc_id() else { return };
        let Ok(Some(opt)) = session.dc_option(dc) else {
            return;
        };
        if let Some(key) = opt.auth_key {
            let text = make_string_session(
                dc,
                &opt.ipv4.ip().to_string(),
                opt.ipv4.port(),
                &key,
            );
            let _ = app.update_settings(json!({ "session": text }));
            let mut inner = self.inner.lock().await;
            inner.fingerprint = fingerprint(app);
        }
    }

    pub async fn connect(&self, app: &App) -> Res<bool> {
        if self.ready().await {
            // Aun así, si la sesión guardada cambió fuera, recrear.
            let inner = self.inner.lock().await;
            if inner.fingerprint == fingerprint(app) {
                return Ok(true);
            }
            drop(inner);
        }
        let client = self.client(app).await?;
        match client.is_authorized().await {
            Ok(true) => {
                self.save_session(app).await;
                let me = client.get_me().await.ok();
                let mut inner = self.inner.lock().await;
                inner.auth_state = "ready".into();
                inner.last_error = String::new();
                if let Some(me) = me {
                    inner.me_id = me.id().bot_api_dialog_id().map(|id| id.to_string());
                }
                Ok(true)
            }
            Ok(false) => {
                let mut inner = self.inner.lock().await;
                inner.auth_state = "waitLogin".into();
                Ok(false)
            }
            Err(e) => {
                let mut inner = self.inner.lock().await;
                inner.last_error = e.to_string();
                Err(format!("No se pudo conectar con Telegram: {e}"))
            }
        }
    }

    pub async fn ensure(&self, app: &App) -> Res<Client> {
        if !self.ready().await && !self.connect(app).await? {
            return Err("Telegram no conectado: inicia sesión en Ajustes".into());
        }
        self.client(app).await
    }
}

impl Tg {
    pub async fn login(
        &self,
        app: &App,
        on_prompt: Arc<dyn Fn(&str) + Send + Sync>,
    ) -> Res<bool> {
        if self.connect(app).await.unwrap_or(false) {
            return Ok(true); // ya había sesión (p. ej. la de Electron)
        }
        let client = self.client(app).await?;
        let s = app.settings_snapshot();
        let phone = get_str(&s, "phone").trim().to_string();
        if phone.is_empty() {
            return Err("Falta el teléfono en Ajustes".into());
        }
        {
            let mut inner = self.inner.lock().await;
            inner.auth_state = "loggingIn".into();
            inner.last_error = String::new();
        }
        let result = self.login_inner(app, &client, &phone, &on_prompt).await;
        match &result {
            Ok(()) => {
                self.save_session(app).await;
                let me = client.get_me().await.ok();
                let mut inner = self.inner.lock().await;
                inner.auth_state = "ready".into();
                if let Some(me) = me {
                    inner.me_id = me.id().bot_api_dialog_id().map(|id| id.to_string());
                }
                Ok(true)
            }
            Err(e) => {
                let mut inner = self.inner.lock().await;
                inner.auth_state = "waitLogin".into();
                inner.last_error = e.clone();
                Err(e.clone())
            }
        }
    }

    async fn ask(
        &self,
        kind: &str,
        on_prompt: &Arc<dyn Fn(&str) + Send + Sync>,
    ) -> Res<String> {
        let (tx, rx) = oneshot::channel();
        if kind == "code" {
            *self.pending_code.lock().unwrap() = Some(tx);
        } else {
            *self.pending_password.lock().unwrap() = Some(tx);
        }
        on_prompt(kind);
        match tokio::time::timeout(std::time::Duration::from_secs(600), rx).await {
            Ok(Ok(v)) => Ok(v),
            _ => Err("Inicio de sesión cancelado o caducado: inténtalo otra vez".into()),
        }
    }

    async fn login_inner(
        &self,
        app: &App,
        client: &Client,
        phone: &str,
        on_prompt: &Arc<dyn Fn(&str) + Send + Sync>,
    ) -> Res<()> {
        let s = app.settings_snapshot();
        let token = client
            .request_login_code(phone, get_str(&s, "apiHash"))
            .await
            .map_err(|e| e.to_string())?;
        let code = self.ask("code", on_prompt).await?;
        match client.sign_in(&token, code.trim()).await {
            Ok(_) => Ok(()),
            Err(SignInError::PasswordRequired(mut pw_token)) => {
                for _ in 0..3 {
                    let password = self.ask("password", on_prompt).await?;
                    match client.check_password(pw_token, password).await {
                        Ok(_) => return Ok(()),
                        Err(SignInError::InvalidPassword(next)) => pw_token = next,
                        Err(e) => return Err(e.to_string()),
                    }
                }
                Err("Contraseña en dos pasos incorrecta".into())
            }
            Err(SignInError::InvalidCode) => {
                Err("Código incorrecto o caducado: pulsa Iniciar sesión otra vez".into())
            }
            Err(e) => Err(e.to_string()),
        }
    }

    pub async fn logout(&self, app: &App) {
        if let Ok(client) = self.client(app).await {
            let _ = client.sign_out().await;
        }
        self.disconnect().await;
        let mut inner = self.inner.lock().await;
        inner.auth_state = "closed".into();
        inner.me_id = None;
        drop(inner);
        let _ = app.update_settings(json!({ "session": "" }));
    }

    pub async fn list_chats(&self, app: &App, limit: usize) -> Res<Vec<(String, String)>> {
        let client = self.ensure(app).await?;
        let me_id = self.inner.lock().await.me_id.clone();
        let mut out = Vec::new();
        if let Some(me) = &me_id {
            out.push((me.clone(), "Mensajes guardados".to_string()));
        }
        let mut dialogs = client.iter_dialogs().limit(limit);
        let mut found = Vec::new();
        while let Some(dialog) = dialogs.next().await.map_err(|e| e.to_string())? {
            let Some(id) = dialog.peer_id().bot_api_dialog_id() else {
                continue;
            };
            let id = id.to_string();
            found.push((id.clone(), dialog.peer_ref()));
            if Some(&id) == me_id.as_ref() {
                continue;
            }
            let title = dialog.peer().name().unwrap_or("").trim().to_string();
            if !title.is_empty() {
                out.push((id, title));
            }
        }
        let mut inner = self.inner.lock().await;
        for (id, peer) in found {
            inner.peers.insert(id, peer);
        }
        Ok(out)
    }

    pub async fn peer(&self, app: &App, chat_id: &str) -> Res<PeerRef> {
        {
            let inner = self.inner.lock().await;
            if let Some(p) = inner.peers.get(chat_id) {
                return Ok(*p);
            }
            if inner.me_id.as_deref() == Some(chat_id) {
                return Ok(PeerId::self_user().to_ambient_ref());
            }
        }
        // Como en Electron: buscar la entidad entre los diálogos
        // (eso además cachea el access_hash en la sesión grammers).
        let _ = self.list_chats(app, 500).await;
        let inner = self.inner.lock().await;
        if let Some(p) = inner.peers.get(chat_id) {
            return Ok(*p);
        }
        drop(inner);
        // Último recurso: referencia sin access_hash a partir del id
        // marcado (-100… canal, -… grupo, positivo usuario).
        let marked: i64 = chat_id
            .parse()
            .map_err(|_| format!("Id de canal no válido: {chat_id}"))?;
        PeerId::from_bot_api_dialog_id(marked)
            .map(|id| id.to_ambient_ref())
            .ok_or_else(|| format!("Id de canal no válido: {chat_id}"))
    }
}

#[derive(Clone, Default)]
pub struct DocInfo {
    pub kind: String, // photo | document
    pub name: Option<String>,
    pub mime: Option<String>,
    pub size: i64,
    pub duration: i64,
    pub title: Option<String>,
    pub performer: Option<String>,
    pub caption: String,
    pub file_id: Option<String>,
    pub has_thumb: bool,
}

pub fn doc_info(msg: &Message) -> Option<DocInfo> {
    match msg.media()? {
        Media::Photo(photo) => Some(DocInfo {
            kind: "photo".into(),
            mime: Some("image/jpeg".into()),
            size: photo.size().unwrap_or(0) as i64,
            caption: msg.text().to_string(),
            has_thumb: !photo.thumbs().is_empty(),
            ..Default::default()
        }),
        Media::Document(doc) => Some(DocInfo {
            kind: "document".into(),
            name: doc.name().map(String::from),
            mime: doc.mime_type().map(String::from),
            size: doc.size().unwrap_or(0) as i64,
            duration: doc.duration().unwrap_or(0.0) as i64,
            title: doc.audio_title().map(String::from),
            performer: doc.performer().map(String::from),
            caption: msg.text().to_string(),
            file_id: Some(doc.id().to_string()),
            has_thumb: !doc.thumbs().is_empty(),
        }),
        Media::Sticker(sticker) => {
            let doc = sticker.document;
            Some(DocInfo {
                kind: "document".into(),
                name: doc.name().map(String::from),
                mime: doc.mime_type().map(String::from),
                size: doc.size().unwrap_or(0) as i64,
                caption: msg.text().to_string(),
                file_id: Some(doc.id().to_string()),
                has_thumb: !doc.thumbs().is_empty(),
                ..Default::default()
            })
        }
        _ => None,
    }
}

impl Tg {
    pub async fn history(
        &self,
        app: &App,
        chat_id: &str,
        offset_id: i32,
        limit: usize,
    ) -> Res<Vec<Message>> {
        let client = self.ensure(app).await?;
        let peer = self.peer(app, chat_id).await?;
        let mut iter = client
            .iter_messages(peer)
            .offset_id(offset_id)
            .limit(limit);
        let mut out = Vec::new();
        while let Some(msg) = iter.next().await.map_err(|e| e.to_string())? {
            if msg.id() != 0 {
                out.push(msg);
            }
        }
        Ok(out)
    }

    pub async fn message(&self, app: &App, chat_id: &str, id: i64) -> Res<Message> {
        let server_id = to_server_id(id);
        let key = format!("{chat_id}:{server_id}");
        {
            let inner = self.inner.lock().await;
            if let Some(m) = inner.msg_cache.get(&key) {
                return Ok(m.clone());
            }
        }
        let client = self.ensure(app).await?;
        let peer = self.peer(app, chat_id).await?;
        let msgs = client
            .get_messages_by_id(peer, &[server_id as i32])
            .await
            .map_err(|e| e.to_string())?;
        let msg = msgs
            .into_iter()
            .next()
            .flatten()
            .ok_or("Mensaje no encontrado en Telegram")?;
        let mut inner = self.inner.lock().await;
        if inner.msg_cache.len() > 128 {
            inner.msg_cache.clear();
        }
        inner.msg_cache.insert(key, msg.clone());
        Ok(msg)
    }

    pub async fn download_whole(&self, app: &App, chat_id: &str, id: i64) -> Res<Vec<u8>> {
        let msg = self.message(app, chat_id, id).await?;
        let media = msg
            .media()
            .ok_or("El mensaje no contiene archivo descargable")?;
        let client = self.ensure(app).await?;
        let mut iter = client.iter_download(&media);
        let mut out = Vec::new();
        while let Some(chunk) = iter.next().await.map_err(|e| e.to_string())? {
            out.extend_from_slice(&chunk);
        }
        if out.is_empty() {
            return Err("El mensaje no contiene archivo descargable".into());
        }
        Ok(out)
    }

    pub async fn download_thumb(&self, app: &App, chat_id: &str, id: i64) -> Res<Option<Vec<u8>>> {
        let msg = self.message(app, chat_id, id).await?;
        let client = self.ensure(app).await?;
        let thumbs = match msg.media() {
            Some(Media::Document(doc)) => doc.thumbs(),
            Some(Media::Photo(photo)) => photo.thumbs(),
            Some(Media::Sticker(s)) => s.document.thumbs(),
            _ => return Ok(None),
        };
        // La más pequeña, como thumb: 0 en Electron.
        let Some(thumb) = thumbs.into_iter().min_by_key(|t| t.size()) else {
            return Ok(None);
        };
        let mut iter = client.iter_download(&thumb);
        let mut out = Vec::new();
        while let Some(chunk) = iter.next().await.map_err(|e| e.to_string())? {
            out.extend_from_slice(&chunk);
        }
        Ok(if out.is_empty() { None } else { Some(out) })
    }

    // Rango exacto para streaming sin bajar el archivo entero.
    // grammers descarga en trozos alineados: se pide desde el
    // múltiplo anterior y se recorta. Así se conserva su manejo
    // de migración de DC y copia de autorización entre DCs.
    pub async fn download_range(
        &self,
        app: &App,
        chat_id: &str,
        id: i64,
        offset: u64,
        length: u64,
    ) -> Res<Vec<u8>> {
        if length == 0 {
            return Ok(Vec::new());
        }
        let msg = self.message(app, chat_id, id).await?;
        let media = msg
            .media()
            .ok_or("El mensaje no contiene archivo descargable")?;
        let client = self.ensure(app).await?;
        let chunk: i32 = if length <= 65_536 { 4_096 } else { 512 * 1024 };
        let skip = (offset / chunk as u64) as i32;
        let aligned = skip as u64 * chunk as u64;
        let want = (offset - aligned + length) as usize;
        let mut iter = client
            .iter_download(&media)
            .chunk_size(chunk)
            .skip_chunks(skip);
        let mut out = Vec::with_capacity(want);
        while out.len() < want {
            match iter.next().await.map_err(|e| e.to_string())? {
                Some(bytes) => out.extend_from_slice(&bytes),
                None => break,
            }
        }
        let start = (offset - aligned) as usize;
        if start >= out.len() {
            return Ok(Vec::new());
        }
        out.drain(..start);
        out.truncate(length as usize);
        Ok(out)
    }
}

// Lector que cuenta bytes para el progreso de subida.
struct Counting {
    inner: Cursor<Vec<u8>>,
    done: Arc<std::sync::atomic::AtomicU64>,
    total: u64,
    cb: Option<Arc<dyn Fn(f64) + Send + Sync>>,
}
impl AsyncRead for Counting {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<std::io::Result<()>> {
        let before = buf.filled().len();
        let r = Pin::new(&mut self.inner).poll_read(cx, buf);
        if let Poll::Ready(Ok(())) = &r {
            let n = (buf.filled().len() - before) as u64;
            let done = self
                .done
                .fetch_add(n, std::sync::atomic::Ordering::Relaxed)
                + n;
            if let Some(cb) = &self.cb {
                if self.total > 0 {
                    cb((done as f64 / self.total as f64).min(1.0));
                }
            }
        }
        r
    }
}

impl Tg {
    // Sube como documento forzado (igual que forceDocument en
    // Electron) y devuelve id TDLib + fileId para wdcat.
    pub async fn send_document(
        &self,
        app: &App,
        chat_id: &str,
        bytes: Vec<u8>,
        name: &str,
        on_progress: Option<Arc<dyn Fn(f64) + Send + Sync>>,
    ) -> Res<(i64, Option<String>)> {
        let client = self.ensure(app).await?;
        let peer = self.peer(app, chat_id).await?;
        let total = bytes.len() as u64;
        let mut stream = Counting {
            inner: Cursor::new(bytes),
            done: Arc::new(std::sync::atomic::AtomicU64::new(0)),
            total,
            cb: on_progress,
        };
        let uploaded = client
            .upload_stream(&mut stream, total as usize, name.to_string())
            .await
            .map_err(|e| format!("Error subiendo a Telegram: {e}"))?;
        let msg = client
            .send_message(peer, InputMessage::new().text("").document(uploaded))
            .await
            .map_err(|e| format!("Error enviando a Telegram: {e}"))?;
        let file_id = doc_info(&msg).and_then(|d| d.file_id);
        Ok((to_td_id(msg.id() as i64), file_id))
    }

    pub async fn delete_messages(&self, app: &App, chat_id: &str, ids: &[i64]) -> Res<()> {
        let mut list: Vec<i32> = Vec::new();
        for id in ids {
            let server = to_server_id(*id);
            if server != 0 && !list.contains(&(server as i32)) {
                list.push(server as i32);
            }
        }
        if list.is_empty() {
            return Ok(());
        }
        let client = self.ensure(app).await?;
        let peer = self.peer(app, chat_id).await?;
        // grammers borra en tandas; 100 por llamada como Telegram.
        for chunk in list.chunks(100) {
            client
                .delete_messages(peer, chunk)
                .await
                .map_err(|e| e.to_string())?;
        }
        let mut inner = self.inner.lock().await;
        for id in &list {
            inner.msg_cache.remove(&format!("{chat_id}:{id}"));
        }
        Ok(())
    }
}
