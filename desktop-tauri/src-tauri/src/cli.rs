// Autor: Ángel
// CLI de mediatel Tauri: subir desde terminal sin abrir la
// interfaz, con la misma sesión, ajustes, troceo, cifrado y
// wdcat que la gráfica y que Electron.
use crate::backup;
use crate::cover::cover_and_duration;
use crate::service::{self, UploadOptions};
use crate::store::{chat_id_str, get_str};
use crate::App;
use serde_json::{json, Value};
use std::io::{BufRead, IsTerminal, Write};
use std::sync::Arc;

pub const AYUDA: &str = "mediatel — canales de Telegram con wdcat (terminal, prueba Tauri)

Uso:
  mediatel                              Abre la interfaz gráfica
  mediatel canales                      Lista canales guardados
  mediatel estado                       Sesión, carpeta de datos y canales
  mediatel iniciar-sesion               Inicia sesión en la terminal
  mediatel subir <archivo...> --canal <número|nombre|id>
                                        Sube sin abrir la ventana
  mediatel sincronizar --canal <número|nombre|id>
                                        Cataloga lo que ya hay en el canal
  mediatel actualizar --canal <número|nombre|id>
                                        Relee wdcat.bin y refresca el catálogo local
  mediatel crear-wdcat --canal <número|nombre|id>
                                        Crea wdcat.bin vacío si no existe
  mediatel exportar-backup [ruta.md]    Backup Markdown EN CLARO con canales,
                                        credenciales y contraseñas (pide
                                        confirmación; --confirmo-en-claro
                                        para scripts/cron)
  mediatel ayuda                        Esta ayuda

Si el canal es nuevo y aún no tiene wdcat.bin, no pasa nada: se
crea vacío al entrar, sincronizar o subir, y se va llenando.

Opciones de «subir»:
  --canal <número|nombre|id>  Canal destino (obligatorio si hay varios)
  --troceo-mb <N>             Troceo en MB (por defecto, el de Ajustes)
  --segundo-captura <N>       Segundo de la portada (por defecto 30)
  --sin-cifrar / --cifrar     Fuerza sin cifrar / cifrado
  --clave-acceso <clave>      Si el canal está protegido

Opciones de «iniciar-sesion» (si no están en Ajustes):
  --telefono <+34…>  --api-id <N>  --api-hash <texto>

Variables equivalentes: MEDIATEL_CANAL, MEDIATEL_TROCEO_MB,
MEDIATEL_SEGUNDO_CAPTURA, MEDIATEL_SIN_CIFRAR=1, MEDIATEL_CLAVE_ACCESO,
MEDIATEL_TELEFONO, MEDIATEL_API_ID, MEDIATEL_API_HASH.
Datos en ~/.config/mediatel, los mismos en gráfica, terminal y
en la versión Electron. Por SSH funciona igual: la terminal no
necesita pantalla (DISPLAY).

Ejemplos:
  ./mediatel-tauri-0.1.0.AppImage canales
  ./mediatel-tauri-0.1.0.AppImage estado
  ./mediatel-tauri-0.1.0.AppImage iniciar-sesion
  ./mediatel-tauri-0.1.0.AppImage subir pelicula.mp4 --canal 2
  ./mediatel-tauri-0.1.0.AppImage subir *.mp4 --canal \"Videoclips\"
  MEDIATEL_CANAL=2 ./mediatel-tauri-0.1.0.AppImage subir video.mp4
  ./mediatel-tauri-0.1.0.AppImage sincronizar --canal 1
  ./mediatel-tauri-0.1.0.AppImage actualizar --canal 1
  ./mediatel-tauri-0.1.0.AppImage exportar-backup ~/mediatel-backup.md

La subida hace lo mismo que la interfaz: preview primero, troceo,
cifrado del canal o general, portada y ficha en wdcat.bin.
Códigos de salida: 0 bien, 1 fallo, 2 uso incorrecto,
3 falta sesión/configuración/canal.
";

#[derive(Default)]
pub struct Opts {
    pub cmd: Option<String>,
    pub files: Vec<String>,
    pub canal: String,
    pub troceo_mb: String,
    pub segundo_captura: String,
    pub sin_cifrar: bool,
    pub cifrar: bool,
    pub clave_acceso: String,
    pub telefono: String,
    pub api_id: String,
    pub api_hash: String,
    pub confirmo_en_claro: bool,
    pub error: String,
}

pub fn is_cli(argv: &[String]) -> bool {
    match argv.first().map(|s| s.as_str()) {
        Some(c) => ["subir", "canales", "estado", "iniciar-sesion",
            "sincronizar", "actualizar", "crear-wdcat", "exportar-backup",
            "ayuda", "--help", "-h", "help", "version", "--version", "-v"]
            .contains(&c),
        None => false,
    }
}

pub fn parse_args(argv: &[String]) -> Opts {
    let env = |k: &str| std::env::var(k).unwrap_or_default();
    let mut o = Opts {
        canal: env("MEDIATEL_CANAL"),
        troceo_mb: env("MEDIATEL_TROCEO_MB"),
        segundo_captura: env("MEDIATEL_SEGUNDO_CAPTURA"),
        sin_cifrar: env("MEDIATEL_SIN_CIFRAR") == "1",
        clave_acceso: env("MEDIATEL_CLAVE_ACCESO"),
        telefono: env("MEDIATEL_TELEFONO"),
        api_id: env("MEDIATEL_API_ID"),
        api_hash: env("MEDIATEL_API_HASH"),
        ..Default::default()
    };
    if argv.is_empty() { return o; }
    let first = argv[0].as_str();
    match first {
        "ayuda" | "--help" | "-h" | "help" => { o.cmd = Some("ayuda".into()); return o; }
        "version" | "--version" | "-v" => { o.cmd = Some("version".into()); return o; }
        "canales" => { o.cmd = Some("canales".into()); return o; }
        "estado" => { o.cmd = Some("estado".into()); return o; }
        "subir" | "sincronizar" | "actualizar" | "crear-wdcat"
        | "iniciar-sesion" | "exportar-backup" => o.cmd = Some(first.to_string()),
        _ => {
            o.error = format!("Comando no conocido: {first}. Prueba «mediatel ayuda».");
            return o;
        }
    }
    let mut i = 1;
    while i < argv.len() {
        let a = &argv[i];
        let (flag, inline) = match a.split_once('=') {
            Some((f, v)) if f.starts_with("--") => (f.to_string(), Some(v.to_string())),
            _ => (a.clone(), None),
        };
        let mut value = |i: &mut usize| -> String {
            if let Some(v) = &inline { return v.clone(); }
            *i += 1;
            argv.get(*i).cloned().unwrap_or_default()
        };
        match flag.as_str() {
            "--canal" => o.canal = value(&mut i),
            "--troceo-mb" => o.troceo_mb = value(&mut i),
            "--segundo-captura" => o.segundo_captura = value(&mut i),
            "--clave-acceso" => o.clave_acceso = value(&mut i),
            "--telefono" => o.telefono = value(&mut i),
            "--api-id" => o.api_id = value(&mut i),
            "--api-hash" => o.api_hash = value(&mut i),
            "--confirmo-en-claro" => o.confirmo_en_claro = true,
            "--sin-cifrar" => o.sin_cifrar = true,
            "--cifrar" => o.cifrar = true,
            _ if a.starts_with("--") => {
                o.error = format!("Opción no conocida: {a}. Prueba «mediatel ayuda».");
                return o;
            }
            _ => o.files.push(a.clone()),
        }
        i += 1;
    }
    o
}

pub fn visible_name(c: &Value) -> String {
    let custom = get_str(c, "customName");
    if !custom.is_empty() { return custom.to_string(); }
    let title = get_str(c, "title");
    if !title.is_empty() { return title.to_string(); }
    chat_id_str(c.get("chatId"))
}

fn list_channels(channels: &[Value]) -> i32 {
    if channels.is_empty() {
        println!("No hay canales guardados. Abre mediatel, importa tu copia mediatel (.mediatel/.wdfotos) o añade canales en Ajustes.");
        return 3;
    }
    for (i, c) in channels.iter().enumerate() {
        let extra = if !get_str(c, "customName").is_empty()
            && get_str(c, "customName") != get_str(c, "title") {
            format!(" (original: {})", get_str(c, "title"))
        } else { String::new() };
        let tipo = match get_str(c, "typeFilter") {
            "image" => "imágenes", "audio" => "audios", "other" => "archivos",
            "multimedia" => "multimedia", "all" => "todo", _ => "vídeos",
        };
        let lock = if !get_str(c, "accessHash").is_empty() { " · 🔒 protegido" } else { "" };
        println!("{}. {}{}{} — id {} · {}{}", i + 1,
            if i == 0 { "★ " } else { "" }, visible_name(c), extra,
            chat_id_str(c.get("chatId")), tipo, lock);
    }
    println!("Sube con: mediatel subir <archivo> --canal <número|nombre|id>");
    0
}

fn resolve_channel(channels: &[Value], wanted: &str) -> Result<Value, String> {
    if channels.is_empty() {
        return Err("No hay canales guardados. Abre mediatel, importa tu copia mediatel (.mediatel/.wdfotos) o añade canales en Ajustes.".into());
    }
    if wanted.is_empty() {
        if channels.len() == 1 { return Ok(channels[0].clone()); }
        return Err("Hay varios canales guardados: indica cuál con --canal <número|nombre|id> o MEDIATEL_CANAL. Lista con «mediatel canales».".into());
    }
    if let Some(c) = channels.iter()
        .find(|c| chat_id_str(c.get("chatId")) == wanted) {
        return Ok(c.clone());
    }
    if wanted.chars().all(|c| c.is_ascii_digit()) {
        let n: usize = wanted.parse().unwrap_or(0);
        if n >= 1 && n <= channels.len() { return Ok(channels[n - 1].clone()); }
        return Err(format!("No hay canal número {n}: hay {}. Lista con «mediatel canales».",
            channels.len()));
    }
    let norm = |s: &str| s.trim().to_lowercase();
    let matches: Vec<&Value> = channels.iter()
        .filter(|c| norm(&visible_name(c)) == norm(wanted)
            || norm(get_str(c, "title")) == norm(wanted))
        .collect();
    match matches.len() {
        1 => Ok(matches[0].clone()),
        0 => Err(format!("Canal no encontrado: «{wanted}». Lista con «mediatel canales».")),
        _ => {
            let list: Vec<String> = matches.iter().map(|c| {
                let ix = channels.iter()
                    .position(|x| chat_id_str(x.get("chatId")) == chat_id_str(c.get("chatId")))
                    .unwrap_or(0);
                format!("  {}. {} — id {}", ix + 1, visible_name(c),
                    chat_id_str(c.get("chatId")))
            }).collect();
            Err(format!("«{wanted}» coincide con varios canales; elige por número o id:\n{}",
                list.join("\n")))
        }
    }
}

fn ask(question: &str) -> String {
    eprint!("{question}");
    let _ = std::io::stderr().flush();
    let mut line = String::new();
    let _ = std::io::stdin().lock().read_line(&mut line);
    line.trim().to_string()
}

async fn login_interactive(app: &Arc<App>, opts: &Opts) -> i32 {
    let mut patch = serde_json::Map::new();
    if !opts.api_id.is_empty() { patch.insert("apiId".into(), json!(opts.api_id)); }
    if !opts.api_hash.is_empty() { patch.insert("apiHash".into(), json!(opts.api_hash)); }
    if !opts.telefono.is_empty() { patch.insert("phone".into(), json!(opts.telefono)); }
    if !patch.is_empty() {
        let _ = app.update_settings(Value::Object(patch));
    }
    let s = app.settings_snapshot();
    let has_api = match s.get("apiId") {
        Some(Value::Number(n)) => n.as_i64().unwrap_or(0) != 0,
        _ => !get_str(&s, "apiId").is_empty(),
    };
    if !has_api || get_str(&s, "apiHash").is_empty() || get_str(&s, "phone").is_empty() {
        eprintln!("Faltan api_id, api_hash o teléfono. Pásalos así: mediatel iniciar-sesion --telefono +34… --api-id N --api-hash TEXTO");
        eprintln!("O impórtalos antes desde Ajustes con tu copia mediatel (.mediatel/.wdfotos).");
        return 3;
    }
    println!("Iniciando sesión: Telegram te enviará un código.");
    let app2 = app.clone();
    let on_prompt: Arc<dyn Fn(&str) + Send + Sync> = Arc::new(move |kind| {
        let v = ask(if kind == "code" {
            "Código de Telegram: "
        } else {
            "Contraseña 2FA: "
        });
        if kind == "code" {
            app2.tg.submit_code(&v);
        } else {
            app2.tg.submit_password(&v);
        }
    });
    match app.tg.login(app, on_prompt).await {
        Ok(_) => {
            println!("Sesión guardada en {}: la gráfica y la terminal la comparten.",
                app.data_dir().display());
            0
        }
        Err(e) => {
            eprintln!("No se pudo iniciar sesión: {e}");
            1
        }
    }
}

pub async fn run(app: &Arc<App>, argv: &[String]) -> i32 {
    let opts = parse_args(argv);
    if !opts.error.is_empty() {
        eprintln!("{}", opts.error);
        return 2;
    }
    let Some(cmd) = opts.cmd.clone() else { return 0 };
    match cmd.as_str() {
        "ayuda" => { println!("{AYUDA}"); return 0; }
        "version" => { println!("mediatel Tauri {}", crate::VERSION); return 0; }
        _ => {}
    }
    let s = app.settings_snapshot();
    let channels = app.channels();
    if cmd == "canales" {
        return list_channels(&channels);
    }
    if cmd == "estado" {
        println!("mediatel Tauri {}", crate::VERSION);
        println!("Carpeta de datos: {}", app.data_dir().display());
        println!("Sesión de Telegram: {}", if !get_str(&s, "session").is_empty() {
            "guardada"
        } else if app.secret_unreadable() {
            "guardada con el llavero anterior y no legible por SSH (abre la gráfica Electron 1.0.7 una vez para migrarla, o «iniciar-sesion»)"
        } else {
            "no guardada"
        });
        let has_api = match s.get("apiId") {
            Some(Value::Number(n)) => n.as_i64().unwrap_or(0) != 0,
            _ => !get_str(&s, "apiId").is_empty(),
        };
        println!("api_id/api_hash: {}",
            if has_api && !get_str(&s, "apiHash").is_empty() { "guardados" } else { "faltan" });
        println!("Canales guardados: {}", channels.len());
        if get_str(&s, "session").is_empty() {
            println!("Inicia sesión sin abrir la ventana con: mediatel iniciar-sesion");
            return 3;
        }
        return 0;
    }
    if cmd == "exportar-backup" {
        if opts.files.len() > 1 {
            eprintln!("Uso: mediatel exportar-backup [ruta.md] [--confirmo-en-claro]");
            return 2;
        }
        let target = opts.files.first().cloned()
            .unwrap_or_else(backup::plain_file_name);
        if std::path::Path::new(&target).exists() {
            eprintln!("Ya existe {target}: no lo piso. Elige otra ruta.");
            return 1;
        }
        if !opts.confirmo_en_claro {
            if !std::io::stdin().is_terminal() {
                eprintln!("⚠️ El backup va EN CLARO con credenciales y contraseñas.");
                eprintln!("Si de verdad lo quieres, repite con --confirmo-en-claro.");
                return 2;
            }
            eprintln!("⚠️ Se generará un Markdown EN CLARO con canales, credenciales de Telegram,");
            eprintln!("la sesión y las contraseñas guardadas. No se sube a ningún servidor.");
            if ask(&format!("Escribe SI para generarlo en {target}: ")) != "SI" {
                eprintln!("Cancelado: no se ha generado nada.");
                return 1;
            }
        }
        let text = backup::plain_markdown(app);
        let write = std::fs::OpenOptions::new()
            .write(true).create_new(true).open(&target)
            .and_then(|mut f| f.write_all(text.as_bytes()));
        if let Err(e) = write {
            eprintln!("No se pudo guardar el backup: {e}");
            return 1;
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(&target,
                std::fs::Permissions::from_mode(0o600));
        }
        println!("✓ Backup Markdown en claro guardado en {target} (permisos 600).");
        println!("Contiene secretos: guárdalo en un sitio seguro y no lo compartas.");
        return 0;
    }
    if cmd == "iniciar-sesion" {
        return login_interactive(app, &opts).await;
    }
    run_channel(app, &opts, &cmd).await
}

async fn run_channel(app: &Arc<App>, opts: &Opts, cmd: &str) -> i32 {
    let s = app.settings_snapshot();
    let channels = app.channels();
    if cmd == "subir" {
        if opts.files.is_empty() {
            eprintln!("Falta el archivo: mediatel subir <archivo...> --canal <número|nombre|id>");
            return 2;
        }
        for f in &opts.files {
            if !std::path::Path::new(f).is_file() {
                eprintln!("No existe el archivo: {f}\nSolución: revisa la ruta o entra en la carpeta del archivo.");
                return 2;
            }
        }
    }
    let channel = match resolve_channel(&channels, &opts.canal) {
        Ok(c) => c,
        Err(e) => { eprintln!("{e}"); return 3; }
    };
    let chat_id = chat_id_str(channel.get("chatId"));
    if !get_str(&channel, "accessHash").is_empty()
        && !app.check_access(&chat_id, &opts.clave_acceso) {
        eprintln!("El canal «{}» está protegido.\nSolución: añade --clave-acceso <clave> o MEDIATEL_CLAVE_ACCESO.",
            visible_name(&channel));
        return 3;
    }
    let has_api = match s.get("apiId") {
        Some(Value::Number(n)) => n.as_i64().unwrap_or(0) != 0,
        _ => !get_str(&s, "apiId").is_empty() || !opts.api_id.is_empty(),
    };
    let has_hash = !get_str(&s, "apiHash").is_empty() || !opts.api_hash.is_empty();
    if !has_api || !has_hash || get_str(&s, "session").is_empty() {
        let has_phone = !get_str(&s, "phone").is_empty() || !opts.telefono.is_empty();
        if std::io::stdin().is_terminal() && has_api && has_hash && has_phone {
            println!("No hay sesión guardada todavía: iniciamos sesión aquí mismo.");
            let code = login_interactive(app, opts).await;
            if code != 0 { return code; }
        } else {
            if app.secret_unreadable() {
                eprintln!("La sesión está guardada con el llavero anterior y por SSH no se puede leer. Solución: abre la gráfica de mediatel 1.0.7 una vez (migra la sesión) o ejecuta «iniciar-sesion» aquí.");
            } else {
                eprintln!("Falta la sesión de Telegram en {}.", app.data_dir().display());
            }
            eprintln!("Solución: ./mediatel-tauri-{}.AppImage iniciar-sesion", crate::VERSION);
            eprintln!("(La sesión de Linux es propia: importar la copia mediatel trae cuenta y canales, pero el código se pide una vez.)");
            return 3;
        }
    }
    let troceo: Option<i64> = if opts.troceo_mb.is_empty() { None }
        else { opts.troceo_mb.parse().ok() };
    if !opts.troceo_mb.is_empty()
        && !troceo.map(|n| (1..=1900).contains(&n)).unwrap_or(false) {
        eprintln!("--troceo-mb debe ser un número entre 1 y 1900");
        return 2;
    }
    let segundo: i64 = if opts.segundo_captura.is_empty() {
        s.get("captureSec").and_then(Value::as_i64).unwrap_or(30)
    } else {
        match opts.segundo_captura.parse::<i64>() {
            Ok(n) if (0..=3600).contains(&n) => n,
            _ => {
                eprintln!("--segundo-captura debe ser un número entre 0 y 3600");
                return 2;
            }
        }
    };
    let encrypt = if opts.cifrar { true }
        else if opts.sin_cifrar { false }
        else { s.get("encrypt").and_then(Value::as_bool).unwrap_or(true) };
    println!("Canal: {} (id {}) · {} · troceo {} MB", visible_name(&channel),
        chat_id, if encrypt { "cifrado" } else { "sin cifrar" },
        troceo.unwrap_or_else(|| s.get("chunkMb").and_then(Value::as_i64).unwrap_or(1)));
    // Progreso en terminal: texto tal cual; subida con barra.
    let tty = std::io::stdout().is_terminal();
    let last = Arc::new(std::sync::Mutex::new((std::time::Instant::now(), -1i64, -1i64)));
    app.set_progress(Arc::new(move |v| {
        if v.get("kind").and_then(Value::as_str) == Some("upload") {
            let percent = v["percent"].as_i64().unwrap_or(0);
            let part = v["part"].as_i64().unwrap_or(0);
            {
                let mut l = last.lock().unwrap();
                let now = std::time::Instant::now();
                if percent < 100 {
                    if tty && now.duration_since(l.0).as_millis() < 200 { return; }
                    if !tty && part == l.2 && percent - l.1 < 5
                        && now.duration_since(l.0).as_millis() < 5000 { return; }
                }
                *l = (now, percent, part);
            }
            let parts = v["parts"].as_i64().unwrap_or(1);
            let filled = (28 * percent / 100) as usize;
            let speed_bps = v["speedBps"].as_i64().unwrap_or(0);
            let speed = if speed_bps >= 1_048_576 {
                format!(" {:.1} MB/s", speed_bps as f64 / 1_048_576.0)
            } else if speed_bps > 0 {
                format!(" {} KB/s", (speed_bps / 1024).max(1))
            } else { String::new() };
            let eta = match v["etaSec"].as_i64() {
                Some(e) if e >= 60 => format!(" quedan ~{}m {}s", e / 60, e % 60),
                Some(e) => format!(" quedan ~{e}s"),
                None => String::new(),
            };
            let line = format!("  [{}{}] {} % trozo {}/{}{}{}",
                "█".repeat(filled), "░".repeat(28 - filled), percent,
                (part + if percent < 100 { 1 } else { 0 }).min(parts),
                parts, speed, eta);
            if tty {
                print!("\r{:<90}{}", line, if percent >= 100 { "\n" } else { "" });
                let _ = std::io::stdout().flush();
            } else {
                println!("{line}");
            }
        } else if let Some(t) = v.as_str() {
            println!("  {t}");
        }
    }));
    match app.tg.connect(app).await {
        Ok(true) => {}
        Ok(false) => {
            eprintln!("La sesión guardada no está autorizada.\nSolución: mediatel iniciar-sesion");
            return 3;
        }
        Err(e) => {
            eprintln!("No se pudo conectar con Telegram: {e}\nSolución: revisa la conexión y repite el comando.");
            return 1;
        }
    }
    if cmd == "crear-wdcat" {
        return match service::create_wdcat_if_missing(app, &chat_id).await {
            Ok(r) => { println!("{}", r["message"].as_str().unwrap_or("")); 0 }
            Err(e) => { eprintln!("Error creando wdcat: {e}"); 1 }
        };
    }
    if cmd == "actualizar" {
        return match service::refresh_channel(app, &chat_id).await {
            Ok(r) => { println!("{}", r["message"].as_str().unwrap_or("")); 0 }
            Err(e) => { eprintln!("{e}"); 1 }
        };
    }
    let loaded = service::load_channel(app, &chat_id, true).await;
    let mut catalog = loaded["catalog"].clone();
    if loaded["created"].as_bool().unwrap_or(false) {
        println!("Canal nuevo: wdcat.bin creado vacío; se irá llenando.");
    } else if let Some(info) = loaded["info"].as_str().filter(|t| !t.is_empty()) {
        println!("{info}");
    }
    if let Some(err) = loaded["error"].as_str().filter(|t| !t.is_empty()) {
        println!("Aviso: {err}");
    }
    if cmd == "sincronizar" {
        let first = s.get("firstImageCover").and_then(Value::as_bool).unwrap_or(false);
        return match service::sync_open(app, &chat_id, &mut catalog, first).await {
            Ok(r) => {
                let n = catalog["entries"].as_array().map(|a| a.len()).unwrap_or(0);
                println!("Sincronizado «{}»: {} ({n} fichas en total).",
                    visible_name(&channel), r["message"].as_str().unwrap_or(""));
                0
            }
            Err(e) => { eprintln!("Error sincronizando: {e}"); 1 }
        };
    }
    // subir
    let mut failures = 0;
    for (fi, file) in opts.files.iter().enumerate() {
        let name = std::path::Path::new(file).file_name()
            .map(|n| n.to_string_lossy().to_string()).unwrap_or_else(|| file.clone());
        let size_mb = std::fs::metadata(file).map(|m| m.len()).unwrap_or(0) as f64
            / 1_048_576.0;
        println!("[{}/{}] {name} ({size_mb:.1} MB)", fi + 1, opts.files.len());
        let exists = catalog["entries"].as_array()
            .map(|a| a.iter().any(|e| get_str(e, "title") == name)).unwrap_or(false);
        if exists {
            println!("Aviso: ya hay un archivo llamado «{name}» en este canal; se sube igualmente.");
        }
        let typ = service::type_of(&name, None);
        let cover = cover_and_duration(file, segundo, typ);
        if let Some(aviso) = cover["aviso"].as_str().filter(|t| !t.is_empty()) {
            println!("{name}: {aviso}");
        }
        let cover_b64 = cover["coverB64"].as_str().map(String::from);
        let duration = cover["durationSec"].as_i64().unwrap_or(0);
        match service::upload(app, &chat_id, &mut catalog, file,
            cover_b64.as_deref(), duration,
            UploadOptions { encrypt: Some(encrypt), chunk_mb: troceo }).await {
            Ok(entry) => {
                let n = entry["parts"].as_array().map(|a| a.len()).unwrap_or(0);
                println!("✓ Subido {name} a «{}»: {n} trozo(s), ficha en wdcat.bin.",
                    visible_name(&channel));
            }
            Err(e) => {
                failures += 1;
                eprintln!("✗ Error subiendo {name}: {e}");
            }
        }
    }
    if opts.files.len() > 1 {
        println!("Terminado: {} de {} subidos.", opts.files.len() - failures,
            opts.files.len());
    }
    if failures > 0 { 1 } else { 0 }
}
