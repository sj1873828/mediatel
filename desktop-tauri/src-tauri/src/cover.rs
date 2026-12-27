// Autor: Ángel
// Portada y duración para la CLI: FFmpeg si está, si no, lo que se
// pueda sin él (imagen tal cual).
use crate::util::b64e;
use serde_json::{json, Value};
use std::process::Command;

fn run(cmd: &str, args: &[&str]) -> Option<Vec<u8>> {
    let out = Command::new(cmd).args(args).output().ok()?;
    if out.status.success() && !out.stdout.is_empty() {
        Some(out.stdout)
    } else {
        None
    }
}

pub fn probe_duration(file: &str) -> i64 {
    run("ffprobe", &["-v", "error", "-show_entries", "format=duration",
        "-of", "default=noprint_wrappers=1:nokey=1", file])
        .and_then(|o| String::from_utf8_lossy(&o).trim().parse::<f64>().ok())
        .map(|d| d.floor() as i64)
        .unwrap_or(0)
}

fn ffmpeg_frame(file: &str, at_sec: i64) -> Option<Vec<u8>> {
    run("ffmpeg", &["-v", "error", "-ss", &at_sec.max(0).to_string(), "-i", file,
        "-frames:v", "1", "-vf", "scale='min(720,iw)':-2",
        "-f", "image2pipe", "-vcodec", "mjpeg", "-"])
}

fn ffmpeg_embedded(file: &str) -> Option<Vec<u8>> {
    run("ffmpeg", &["-v", "error", "-i", file, "-map", "0:v:0",
        "-frames:v", "1", "-vf", "scale='min(720,iw)':-2",
        "-f", "image2pipe", "-vcodec", "mjpeg", "-"])
}

// {coverB64, durationSec, aviso}, igual que Electron.
pub fn cover_and_duration(file: &str, capture_sec: i64, typ: &str) -> Value {
    let duration = if typ == "video" || typ == "audio" {
        probe_duration(file)
    } else { 0 };
    match typ {
        "image" => {
            if let Some(img) = ffmpeg_frame(file, 0) {
                return json!({"coverB64": b64e(&img), "durationSec": 0, "aviso": ""});
            }
            if let Ok(raw) = std::fs::read(file) {
                if raw.len() <= 3 * 1024 * 1024 {
                    return json!({"coverB64": b64e(&raw), "durationSec": 0, "aviso": ""});
                }
            }
            json!({"coverB64": null, "durationSec": 0,
                "aviso": "sin portada (instala ffmpeg para generarla)"})
        }
        "video" => {
            let mut at = capture_sec;
            if duration > 0 && at >= duration { at = duration / 2; }
            match ffmpeg_frame(file, at) {
                Some(img) => json!({"coverB64": b64e(&img),
                    "durationSec": duration, "aviso": ""}),
                None => json!({"coverB64": null, "durationSec": duration,
                    "aviso": "sin portada: no se encontró ffmpeg o no pudo capturar el fotograma"}),
            }
        }
        "audio" => json!({
            "coverB64": ffmpeg_embedded(file).map(|img| b64e(&img)),
            "durationSec": duration, "aviso": ""}),
        _ => json!({"coverB64": null, "durationSec": 0, "aviso": ""}),
    }
}
