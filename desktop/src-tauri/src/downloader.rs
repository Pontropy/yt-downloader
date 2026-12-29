use lofty::config::WriteOptions;
use lofty::picture::{MimeType, Picture, PictureType};
use lofty::prelude::*;
use lofty::probe::Probe;
use lofty::tag::Tag;
use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::sync::Notify;

use crate::lyrics::{lrc_sidecar_path, resolve_lyrics_for_track};
use crate::presets::{
    build_http_client, format_audio_label, get_ytdlp_preset_args_ext, get_ytdlp_subtitle_args,
    is_audio_quality, normalize_audio_mode, normalize_cookies_browser, normalize_cookies_file,
    quality_description, resolve_effective_proxy, AUDIO_ORIGINAL, AUDIO_RU, MUSIC_QUALITIES,
    QUALITY_1080P, QUALITY_1440P, QUALITY_2160P, QUALITY_360P, QUALITY_640X480, QUALITY_720P,
    QUALITY_MAX, VIDEO_QUALITIES,
};
use crate::runtime_bundle::{
    configure_hidden_tokio_command, find_ffmpeg_bin, find_js_runtime, find_ytdlp_bin,
    kill_process_tree, run_command_with_timeout,
};

pub const PROGRESS_PREFIX: &str = "@@YT_DL@@|";
pub const POSTPROCESS_PREFIX: &str = "@@YT_PP@@|";
pub const FILE_PREFIX: &str = "@@YT_FILE@@|";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AudioTrackOption {
    pub code: String,
    pub label: String,
    pub is_original: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PlaylistEntry {
    pub entry_id: String,
    pub title: String,
    pub url: String,
    pub duration_str: String,
    pub channel: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VideoMetadata {
    pub url: String,
    pub title: String,
    pub channel: String,
    pub duration_str: String,
    pub has_ru_audio: bool,
    pub has_original_audio: bool,
    pub max_height: Option<u32>,
    pub is_music: bool,
    pub available_audio_tracks: Vec<AudioTrackOption>,
    pub available_video_qualities: Vec<String>,
    pub available_music_qualities: Vec<String>,
    pub video_format_notes: HashMap<String, String>,
    pub music_format_notes: HashMap<String, String>,
    #[serde(default)]
    pub source_kbps: u32,
    pub formats_probed: bool,
    pub thumbnail_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct MetadataOverrides {
    #[serde(default)]
    pub title: Option<String>,
    #[serde(default)]
    pub artist: Option<String>,
    #[serde(default)]
    pub album: Option<String>,
    #[serde(default)]
    pub cover_url: Option<String>,
    #[serde(default)]
    pub cover_local_path: Option<String>,
    #[serde(default)]
    pub genre: Option<String>,
    #[serde(default)]
    pub year: Option<u32>,
    #[serde(default)]
    pub track_number: Option<u32>,
    #[serde(default)]
    pub clear_empty_optional: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct QueueItem {
    #[serde(default)]
    pub resume_id: String,
    #[serde(default)]
    pub album_group: String,
    pub item_id: u64,
    pub url: String,
    pub section: String, // "video" | "music"
    pub source_label: String,
    pub quality: String,
    pub audio: String,
    pub output_dir: String,
    pub format_suffix: Option<String>,
    pub title: Option<String>,
    pub artist: Option<String>,
    pub thumbnail_url: Option<String>,
    pub duration_str: String,
    pub status: String, // pending | downloading | done | error | cancelled
    pub percent: Option<f32>,
    pub stage_label: String,
    pub filename: Option<String>,
    pub error: Option<String>,
    pub download_subtitles: bool,
    pub sponsorblock: bool,
    #[serde(default)]
    pub auto_fetch_lyrics: bool,
    #[serde(default)]
    pub metadata_overrides: Option<MetadataOverrides>,
    #[serde(default)]
    pub smart_folders: bool,
    #[serde(default)]
    pub sponsorblock_categories: String,
    #[serde(default)]
    pub embed_chapters: bool,
    #[serde(default)]
    pub split_chapters: bool,
    #[serde(default)]
    pub po_token: Option<String>,
}

pub fn format_duration(secs_raw: Option<f64>) -> String {
    let Some(v) = secs_raw else {
        return String::new();
    };
    let total = v.round().max(0.0) as u64;
    if total == 0 {
        return String::new();
    }
    let h = total / 3600;
    let m = (total % 3600) / 60;
    let s = total % 60;
    if h > 0 {
        format!("{h}:{m:02}:{s:02}")
    } else {
        format!("{m}:{s:02}")
    }
}

pub fn append_net_and_runtime_args(
    args: &mut Vec<String>,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
) {
    if let Some(px) = resolve_effective_proxy(proxy_setting) {
        args.push("--proxy".into());
        args.push(px);
    }
    if let Some(cf) = normalize_cookies_file(cookies_file) {
        args.push("--cookies".into());
        args.push(cf);
    } else {
        let cb = normalize_cookies_browser(Some(cookies_browser));
        if cb != "none" {
            args.push("--cookies-from-browser".into());
            args.push(cb);
        }
    }
    if let Some((kind, path)) = find_js_runtime() {
        args.push("--js-runtimes".into());
        args.push(format!("{kind}:{path}"));
    }
    if let Some(ff) = find_ffmpeg_bin() {
        if let Some(parent) = Path::new(&ff).parent() {
            args.push("--ffmpeg-location".into());
            args.push(parent.to_string_lossy().to_string());
        }
    }
}

pub fn format_probe_error_short(err_text: &str) -> String {
    let cleaned = err_text.replace('\u{fffd}', "'");
    let low = cleaned.to_ascii_lowercase();
    if low.contains("could not copy")
        || low.contains("dpapi")
        || low.contains("failed to decrypt")
        || low.contains("cookie database")
    {
        return "Браузер заблокировал cookies (DPAPI) — выберите Firefox или cookies.txt в Настройках".into();
    }
    if low.contains("not a bot") || low.contains("sign in to confirm") || low.contains("login_required") {
        return "YouTube просит подтверждение («не робот») — укажите cookies.txt / Firefox или смените VPN".into();
    }
    if low.contains("invalid_session_id")
        || low.contains("sslerror")
        || low.contains("таймаут")
        || low.contains("timed out")
    {
        return "Ошибка сети/TLS — проверьте VPN или прокси в Настройках".into();
    }
    if low.contains("429") || low.contains("too many requests") {
        if low.contains("subtitle") {
            return "YouTube ограничил скачивание субтитров (429) — попробуйте без субтитров или смените VPN".into();
        }
        return "YouTube временно ограничил запросы (HTTP 429) — подождите или смените VPN/прокси".into();
    }
    if low.contains("video unavailable") || low.contains("private video") {
        return "Видео недоступно или скрыто автором".into();
    }
    if low.contains("http error 403") || low.contains("403: forbidden") {
        return "YouTube отклонил доступ к потоку (HTTP 403) — обновите yt-dlp, укажите cookies.txt или PO-Token".into();
    }
    if low.contains("confirm your age") || low.contains("age-restricted") || low.contains("inappropriate for some users") {
        return "Видео 18+ (age-gate) — укажите cookies.txt / браузер в Настройках".into();
    }
    if low.contains("drm") {
        return "Трек защищён DRM — выберите версию с YouTube Music".into();
    }
    let no_hint = cleaned.split(" | Подсказка:").next().unwrap_or(&cleaned);
    let prefix_re = Regex::new(r"^ERROR:\s*(?:\[[^\]]+\]\s*[^:\s]+:\s*)?").unwrap();
    let stripped = prefix_re.replace(no_hint, "");
    let compact: String = stripped.split_whitespace().collect::<Vec<_>>().join(" ");
    let trimmed = compact.trim_matches(|c| c == '.' || c == ';' || c == '-' || c == ' ');
    if trimmed.chars().count() > 120 {
        let short: String = trimmed.chars().take(117).collect();
        format!("{}...", short.trim_end())
    } else if trimmed.is_empty() {
        "неизвестная ошибка".into()
    } else {
        trimmed.to_string()
    }
}

/// Returns true if a stderr line from yt-dlp / PyInstaller carries an actionable error or Python exception.
pub fn is_stderr_diagnostic_error(line: &str) -> bool {
    let trimmed = line.trim();
    if trimmed.is_empty() {
        return false;
    }
    if trimmed.starts_with("ERROR:") || trimmed.contains("ERROR") || trimmed.starts_with("Fatal ") {
        return true;
    }
    if let Some((head, _rest)) = trimmed.split_once(':') {
        let head = head.trim();
        if !head.is_empty()
            && !head.contains(char::is_whitespace)
            && (head.ends_with("Error") || head.ends_with("Exception") || head == "SystemExit")
        {
            return true;
        }
    }
    false
}

/// Formats captured stderr diagnostic lines, prioritizing specific yt-dlp/Python exceptions ahead of generic PyInstaller wrappers.
pub fn format_ytdlp_error_lines(err_lines: &[String]) -> String {
    let mut specific: Vec<&str> = Vec::new();
    let mut generic_pyi: Vec<&str> = Vec::new();
    for line in err_lines {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if trimmed.contains("Failed to execute script") && trimmed.contains("unhandled exception") {
            generic_pyi.push(trimmed);
        } else {
            specific.push(trimmed);
        }
    }
    let chosen = if !specific.is_empty() {
        specific
    } else {
        generic_pyi
    };
    friendly_error_hint(&chosen.join(" | "))
}

pub fn friendly_error_hint(err_text: &str) -> String {
    let low = err_text.to_ascii_lowercase();
    if low.contains("invalid_session_id") || low.contains("sslerror") {
        return format!("{err_text} | Подсказка: включите VPN или укажите прокси в Настройках");
    }
    if low.contains("could not copy") || low.contains("dpapi") || low.contains("failed to decrypt") {
        return format!("{err_text} | Подсказка: закройте Chrome/Edge или выберите Firefox / cookies.txt");
    }
    if low.contains("not a bot") || low.contains("sign in to confirm") || low.contains("login_required") {
        return format!("{err_text} | Подсказка: укажите файл cookies.txt / браузер или смените VPN");
    }
    if low.contains("drm") {
        return format!("{err_text} | Подсказка: этот трек защищён DRM на SoundCloud — скачайте его через YouTube Music");
    }
    if low.contains("429") || low.contains("too many requests") {
        return format!("{err_text} | Подсказка: YouTube временно ограничил запросы (HTTP 429) — смените VPN/прокси или отключите субтитры");
    }
    if low.contains("http error 403") || low.contains("403: forbidden") {
        return format!("{err_text} | Подсказка: HTTP 403 — нажмите «Обновить yt-dlp» или добавьте cookies.txt / PO-Token");
    }
    if low.contains("confirm your age") || low.contains("age-restricted") {
        return format!("{err_text} | Подсказка: ролик 18+ — авторизуйтесь через cookies.txt / браузер в Настройках");
    }
    err_text.to_string()
}

pub fn parse_metadata_json(raw_json: &str, url: &str) -> Result<VideoMetadata, String> {
    let root: serde_json::Value =
        serde_json::from_str(raw_json).map_err(|e| format!("Invalid yt-dlp JSON: {e}"))?;
    let title = root
        .get("title")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Без названия")
        .to_string();
    let channel = root
        .get("channel")
        .or_else(|| root.get("uploader"))
        .or_else(|| root.get("artist"))
        .and_then(|v| v.as_str())
        .map(str::trim)
        .unwrap_or("")
        .to_string();
    let duration_str = format_duration(root.get("duration").and_then(|v| v.as_f64()));
    let thumb = root
        .get("thumbnail")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);

    let formats = root
        .get("formats")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();

    let mut max_height: u32 = 0;
    let mut max_fps_at_max_height: u32 = 0;
    let mut has_640x480 = false;
    let mut has_audio = false;
    let mut best_by_bucket: HashMap<&'static str, (u32, u32, u32, String)> = HashMap::new();
    let mut rates = HashMap::<&str,f64>::new();
    let mut best_audio_note: String = String::new();
    let mut best_audio_abr: f64 = 0.0;
    let mut has_ru_audio = false;
    let mut has_orig_audio = false;
    let mut tracks_map: HashMap<String, String> = HashMap::new();

    for fmt in &formats {
        let Some(obj) = fmt.as_object() else { continue };
        let vcodec = obj.get("vcodec").and_then(|v| v.as_str()).unwrap_or("");
        let acodec = obj.get("acodec").and_then(|v| v.as_str()).unwrap_or("");
        let width = obj.get("width").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
        let height = obj.get("height").and_then(|v| v.as_u64()).unwrap_or(0) as u32;

        if !vcodec.is_empty() && vcodec != "none" && height > 0 {
            let fps_r = obj.get("fps").and_then(|v| v.as_f64()).unwrap_or(0.0).round().max(0.0) as u32;
            let rate = obj.get("tbr").and_then(|v|v.as_f64()).unwrap_or_default();
            let kbps=if rate > 0. && acodec=="none" {rate + 160.}else{rate};
            if (height,fps_r)>=(max_height,max_fps_at_max_height){ rates.insert(QUALITY_MAX,kbps); }
            for &(q,prefix,fps) in crate::presets::CODEC_MODES {
                let allowed=if fps==30 {(1..=30).contains(&fps_r)}else{(48..=60).contains(&fps_r)};
                if allowed && vcodec.starts_with(prefix) {
                    let entry=best_by_bucket.entry(q).or_default();
                    if (height,fps_r)>(entry.0,entry.2) {
                        *entry=(height,width,fps_r,format!("{height}p"));
                        rates.insert(q,kbps);
                    }
                }
            }
            if height > max_height {
                max_height = height;
                max_fps_at_max_height = fps_r;
            } else if height == max_height && fps_r > max_fps_at_max_height {
                max_fps_at_max_height = fps_r;
            }
            if width <= 640 && height <= 480 && height >= 240 {
                has_640x480 = true;
                let entry = best_by_bucket
                    .entry(QUALITY_640X480)
                    .or_insert((0, 0, 0, String::new()));
                if (height, width, fps_r) > (entry.0, entry.1, entry.2) {
                    rates.insert(QUALITY_640X480,kbps);
                    let note = if fps_r > 0 {
                        format!("{width}×{height} {fps_r}fps")
                    } else {
                        format!("{width}×{height}")
                    };
                    *entry = (height, width, fps_r, note);
                }
            }
            let buckets: &[(&str, u32, u32)] = &[
                (QUALITY_360P, 240, 360),
                (QUALITY_720P, 481, 720),
                (QUALITY_1080P, 721, 1080),
                (QUALITY_1440P, 1081, 1440),
                (QUALITY_2160P, 1441, 2160),
            ];
            for (q, lo, hi) in buckets {
                if height >= *lo && height <= *hi {
                    let entry = best_by_bucket.entry(*q).or_insert((0, 0, 0, String::new()));
                    if (height, fps_r, width) > (entry.0, entry.2, entry.1) {
                        rates.insert(*q,kbps);
                        let note = if fps_r > 0 {
                            format!("{height}p {fps_r}fps")
                        } else {
                            format!("{height}p")
                        };
                        *entry = (height, width, fps_r, note);
                    }
                }
            }
        }

        if !acodec.is_empty() && acodec != "none" {
            has_audio = true;
            if vcodec.is_empty() || vcodec == "none" {
                let abr = obj.get("abr").and_then(|v| v.as_f64()).unwrap_or(0.0);
                if abr >= best_audio_abr {
                    best_audio_abr = abr;
                    let codec_short = acodec.split('.').next().unwrap_or(acodec);
                    best_audio_note = if abr > 0.0 {
                        format!("{codec_short} {}k", abr.round() as u32)
                    } else {
                        codec_short.to_string()
                    };
                }
                let lang = obj.get("language").and_then(|v| v.as_str()).unwrap_or("");
                let note = obj.get("format_note").and_then(|v| v.as_str()).unwrap_or("");
                let low_note = note.to_ascii_lowercase();
                if low_note.contains("original") || lang.eq_ignore_ascii_case("und") {
                    has_orig_audio = true;
                }
                if let Some(norm) = normalize_audio_mode(Some(lang)) {
                    let norm_canonical = if norm == "ru" || norm.starts_with("ru-") {
                        AUDIO_RU.to_string()
                    } else {
                        norm
                    };
                    if norm_canonical != AUDIO_ORIGINAL {
                        if norm_canonical == AUDIO_RU {
                            has_ru_audio = true;
                        }
                        tracks_map
                            .entry(norm_canonical.clone())
                            .or_insert_with(|| format_audio_label(&norm_canonical, note));
                    }
                }
            }
        }
    }

    let mut available_video = Vec::new();
    let mut video_notes = HashMap::new();
    for q in VIDEO_QUALITIES {
        let include = match *q {
            QUALITY_640X480 => has_640x480 || best_by_bucket.contains_key(QUALITY_640X480),
            QUALITY_MAX => max_height > 0,
            _ => best_by_bucket.contains_key(q),
        };
        if include {
            available_video.push((*q).to_string());
            if let Some((_, _, _, note)) = best_by_bucket.get(q) {
                video_notes.insert((*q).to_string(), note.clone());
            } else if *q == QUALITY_MAX && max_height > 0 {
                let max_note = if max_fps_at_max_height > 0 {
                    format!("{max_height}p {max_fps_at_max_height}fps")
                } else {
                    format!("{max_height}p макс.")
                };
                video_notes.insert((*q).to_string(), max_note);
            }
        }
    }
    if available_video.is_empty() && max_height > 0 {
        available_video.push(QUALITY_MAX.into());
        video_notes.insert(QUALITY_MAX.into(), format!("{max_height}p"));
    }

    let is_music = (url.contains("music.youtube.com") || url.contains("soundcloud.com") || max_height == 0)
        && has_audio;

    let mut available_music = Vec::new();
    let mut music_notes = HashMap::new();
    if has_audio {
        for q in MUSIC_QUALITIES {
            available_music.push((*q).to_string());
            if !best_audio_note.is_empty() {
                music_notes.insert((*q).to_string(), best_audio_note.clone());
            } else {
                music_notes.insert((*q).to_string(), quality_description(q).to_string());
            }
        }
    }

    let seconds = root.get("duration").and_then(|d|d.as_f64()).unwrap_or_default();
    rates.extend([("audio_mp3",245.),("audio_flac",900.),("audio_opus",160.),("audio_m4a",192.),("audio_source",best_audio_abr)]);
    if seconds>0. {
        for (q,kbps) in rates {
            if kbps>0. {
                if let Some(note) = video_notes.get_mut(q).or_else(||music_notes.get_mut(q)){
                    note.push_str(&format!(" · ≈{:.0} МБ",(seconds*kbps/8000.).max(1.)));
                }
            }
        }
    }
    let mut tracks = vec![AudioTrackOption {
        code: AUDIO_ORIGINAL.into(),
        label: format_audio_label(AUDIO_ORIGINAL, ""),
        is_original: true,
    }];
    if let Some(ru_lbl) = tracks_map.remove(AUDIO_RU) {
        tracks.push(AudioTrackOption {
            code: AUDIO_RU.into(),
            label: ru_lbl,
            is_original: false,
        });
    }
    let mut rest: Vec<(String, String)> = tracks_map.into_iter().collect();
    rest.sort_by(|a, b| a.0.cmp(&b.0));
    for (c, l) in rest {
        tracks.push(AudioTrackOption {
            code: c,
            label: l,
            is_original: false,
        });
    }

    Ok(VideoMetadata {
        url: url.to_string(),
        title,
        channel,
        duration_str,
        has_ru_audio,
        has_original_audio: has_orig_audio || max_height > 0,
        max_height: if max_height > 0 { Some(max_height) } else { None },
        is_music,
        available_audio_tracks: tracks,
        available_video_qualities: available_video,
        available_music_qualities: available_music,
        video_format_notes: video_notes,
        music_format_notes: music_notes,
        source_kbps: best_audio_abr.round() as u32,
        formats_probed: !formats.is_empty(),
        thumbnail_url: thumb,
    })
}

pub fn format_po_token_arg(raw: &str) -> String {
    let pot = raw.trim();
    if pot.contains(':') {
        return pot.to_string();
    }
    if let Some((prefix, rest)) = pot.split_once('+') {
        if !prefix.is_empty()
            && !rest.is_empty()
            && prefix
                .bytes()
                .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'_' | b'.'))
            && (prefix.contains('.')
                || matches!(
                    prefix,
                    "web"
                        | "mweb"
                        | "tv"
                        | "android"
                        | "ios"
                        | "tv_simply"
                        | "web_embedded"
                        | "web_music"
                        | "web_safari"
                        | "web_creator"
                ))
        {
            return pot.to_string();
        }
    }
    format!("web.gvs+{pot}")
}

pub async fn fetch_metadata(
    url: &str,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
) -> Result<VideoMetadata, String> {
    fetch_metadata_with_po_token(url, proxy_setting, cookies_browser, cookies_file, None).await
}

pub async fn fetch_metadata_with_po_token(
    url: &str,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
    po_token: Option<&str>,
) -> Result<VideoMetadata, String> {
    let trimmed_url = url.trim();
    if !(trimmed_url.starts_with("http://") || trimmed_url.starts_with("https://")) {
        return Err("Некорректная ссылка.".into());
    }
    let bin = find_ytdlp_bin();
    let mut args = vec![
        "-J".to_string(),
        "--no-playlist".to_string(),
        "--no-warnings".to_string(),
        "--socket-timeout".into(), "8".into(),
    ];
    append_net_and_runtime_args(&mut args, proxy_setting, cookies_browser, cookies_file);
    if let Some(pot) = po_token.map(str::trim).filter(|s| !s.is_empty()) {
        args.extend([
            "--extractor-args".into(),
            format!("youtube:po_token={}", format_po_token_arg(pot)),
        ]);
    }
    args.push("--".to_string());
    args.push(trimmed_url.to_string());

    let mut cmd = tokio::process::Command::new(&bin);
    configure_hidden_tokio_command(&mut cmd);
    cmd.kill_on_drop(true).args(&args);
    let out = run_command_with_timeout(
        &mut cmd,
        22,
        "Таймаут проверки форматов (22 с)",
        "Не удалось запустить yt-dlp: ",
    )
    .await?;

    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        return Err(friendly_error_hint(&err));
    }
    let stdout = String::from_utf8_lossy(&out.stdout);
    parse_metadata_json(&stdout, url)
}

pub async fn fetch_playlist_entries(
    url: &str,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
) -> Result<Vec<PlaylistEntry>, String> {
    fetch_playlist_entries_with_po_token(url, proxy_setting, cookies_browser, cookies_file, None).await
}

pub async fn fetch_playlist_entries_with_po_token(
    url: &str,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
    po_token: Option<&str>,
) -> Result<Vec<PlaylistEntry>, String> {
    let trimmed_url = url.trim();
    if !(trimmed_url.starts_with("http://") || trimmed_url.starts_with("https://")) {
        return Err("Некорректная ссылка плейлиста.".into());
    }
    let bin = find_ytdlp_bin();
    let mut args = vec![
        "--flat-playlist".to_string(),
        "-J".to_string(),
        "--no-warnings".to_string(),
        "--no-check-certificates".to_string(),
    ];
    append_net_and_runtime_args(&mut args, proxy_setting, cookies_browser, cookies_file);
    if let Some(pot) = po_token.map(str::trim).filter(|s| !s.is_empty()) {
        args.extend([
            "--extractor-args".into(),
            format!("youtube:po_token={}", format_po_token_arg(pot)),
        ]);
    }
    args.push("--".to_string());
    args.push(trimmed_url.to_string());

    let mut cmd = tokio::process::Command::new(&bin);
    configure_hidden_tokio_command(&mut cmd);
    cmd.args(&args);
    let out = run_command_with_timeout(
        &mut cmd,
        25,
        "Таймаут загрузки плейлиста",
        "Ошибка запуска yt-dlp: ",
    )
    .await?;

    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        return Err(friendly_error_hint(&err));
    }
    let root: serde_json::Value =
        serde_json::from_slice(&out.stdout).map_err(|e| format!("JSON parse error: {e}"))?;
    let Some(entries) = root.get("entries").and_then(|v| v.as_array()) else {
        return Ok(Vec::new());
    };
    let mut out_vec = Vec::new();
    for (idx, item) in entries.iter().enumerate() {
        let eid = item
            .get("id")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("")
            .to_string();
        let mut entry_url = item
            .get("url")
            .or_else(|| item.get("webpage_url"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        if entry_url.is_empty() && !eid.is_empty() {
            entry_url = format!("https://www.youtube.com/watch?v={eid}");
        } else if !entry_url.starts_with("http") && !eid.is_empty() {
            entry_url = format!("https://www.youtube.com/watch?v={eid}");
        }
        if !entry_url.starts_with("http://") && !entry_url.starts_with("https://") {
            continue;
        }
        let title = item
            .get("title")
            .and_then(|v| v.as_str())
            .unwrap_or("Без названия")
            .trim()
            .to_string();
        let channel = item
            .get("channel")
            .or_else(|| item.get("uploader"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        let duration_str = format_duration(item.get("duration").and_then(|v| v.as_f64()));
        out_vec.push(PlaylistEntry {
            entry_id: if eid.is_empty() { format!("idx_{idx}") } else { eid },
            title,
            url: entry_url,
            duration_str,
            channel,
        });
    }
    Ok(out_vec)
}

#[derive(Debug, Clone)]
pub enum DownloadProgressEvent {
    Progress {
        percent: Option<f32>,
        speed: String,
        eta: String,
        stage_label: String,
    },
    Log {
        text: String,
        level: String,
    },
    Finished {
        success: bool,
        cancelled: bool,
        file_path: Option<PathBuf>,
        error_message: Option<String>,
    },
}

fn format_speed(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed == "NA" || trimmed == "None" {
        return String::new();
    }
    if let Ok(bps) = trimmed.parse::<f64>() {
        if bps >= 1_048_576.0 {
            return format!("{:.1} MB/s", bps / 1_048_576.0);
        } else if bps >= 1024.0 {
            return format!("{:.0} KB/s", bps / 1024.0);
        }
        return format!("{bps:.0} B/s");
    }
    trimmed.to_string()
}

fn format_eta(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed == "NA" || trimmed == "None" {
        return String::new();
    }
    if let Ok(sec) = trimmed.parse::<f64>() {
        return format_duration(Some(sec));
    }
    trimmed.to_string()
}

pub async fn apply_audio_tags_and_cover(
    file_path: &Path,
    overrides: &MetadataOverrides,
    proxy_setting: &str,
) -> Result<(), String> {
    let mut tagged = Probe::open(file_path)
        .map_err(|e| e.to_string())?
        .read()
        .map_err(|e| e.to_string())?;
    let tag_type = tagged.primary_tag_type();
    if tagged.primary_tag().is_none() {
        tagged.insert_tag(Tag::new(tag_type));
    }
    if let Some(tag) = tagged.primary_tag_mut() {
        if let Some(t) = overrides.title.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            tag.set_title(t.to_string());
        }
        if let Some(a) = overrides.artist.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            tag.set_artist(a.to_string());
        }
        if let Some(alb_raw) = overrides.album.as_deref().map(str::trim) {
            if !alb_raw.is_empty() {
                tag.set_album(alb_raw.to_string());
            } else if overrides.clear_empty_optional {
                tag.remove_album();
            }
        }
        if let Some(gen_raw) = overrides.genre.as_deref().map(str::trim) {
            if !gen_raw.is_empty() {
                tag.set_genre(gen_raw.to_string());
            } else if overrides.clear_empty_optional {
                tag.remove_genre();
            }
        }
        match overrides.year {
            Some(yr) if yr > 0 => tag.set_year(yr),
            _ if overrides.clear_empty_optional => tag.remove_year(),
            _ => {}
        }
        match overrides.track_number {
            Some(tn) if tn > 0 => tag.set_track(tn),
            _ if overrides.clear_empty_optional => tag.remove_track(),
            _ => {}
        }
    }

    let mut fetched_cover: Option<(MimeType, Vec<u8>)> = None;
    if let Some(local_cov) = overrides
        .cover_local_path
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        let p = Path::new(local_cov);
        if p.is_file() {
            if let Ok(bytes) = fs::read(p) {
                if !bytes.is_empty() && bytes.len() <= 8_388_608 {
                    let ext = p.extension().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase();
                    let mtype = match ext.as_str() {
                        "png" => MimeType::Png,
                        "webp" => MimeType::Unknown("image/webp".to_string()),
                        _ => MimeType::Jpeg,
                    };
                    fetched_cover = Some((mtype, bytes));
                }
            }
        }
    } else if let Some(cover_url) = overrides.cover_url.as_deref().map(str::trim).filter(|s| s.starts_with("http")) {
        if let Ok(client) = build_http_client(proxy_setting, 12) {
            if let Ok(resp) = client.get(cover_url).send().await {
                if resp.status().is_success() && resp.content_length().unwrap_or(0) <= 8_388_608 {
                    let mime = resp
                        .headers()
                        .get(reqwest::header::CONTENT_TYPE)
                        .and_then(|v| v.to_str().ok())
                        .unwrap_or("image/jpeg")
                        .to_ascii_lowercase();
                    if let Ok(bytes) = resp.bytes().await {
                        if !bytes.is_empty() && bytes.len() <= 8_388_608 {
                            let mtype = if mime.contains("png") {
                                MimeType::Png
                            } else if mime.contains("webp") {
                                MimeType::Unknown("image/webp".to_string())
                            } else {
                                MimeType::Jpeg
                            };
                            fetched_cover = Some((mtype, bytes.to_vec()));
                        }
                    }
                }
            }
        }
    }

    if let Some((mtype, bytes)) = fetched_cover {
        let pic = Picture::new_unchecked(PictureType::CoverFront, Some(mtype), None, bytes);
        if let Some(tag) = tagged.primary_tag_mut() {
            tag.remove_picture_type(PictureType::CoverFront);
            tag.push_picture(pic);
        }
    }

    tagged
        .save_to_path(file_path, WriteOptions::default())
        .map_err(|e| format!("Ошибка сохранения тегов: {e}"))?;
    Ok(())
}

fn find_unique_target(dest_dir: &Path, filename: &Path) -> PathBuf {
    let stem = filename
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("media");
    let ext = filename.extension().and_then(|s| s.to_str()).unwrap_or("");
    let candidate = if ext.is_empty() {
        dest_dir.join(stem)
    } else {
        dest_dir.join(format!("{stem}.{ext}"))
    };
    if !candidate.exists() {
        return candidate;
    }
    for idx in 1..1000 {
        let next = if ext.is_empty() {
            dest_dir.join(format!("{stem} ({idx})"))
        } else {
            dest_dir.join(format!("{stem} ({idx}).{ext}"))
        };
        if !next.exists() {
            return next;
        }
    }
    candidate
}

fn subtitle_dest_filename(src_srt_name: &str, expected_src_stem: &str, dest_stem: &str) -> String {
    if !expected_src_stem.is_empty() {
        if let Some(suffix) = src_srt_name.strip_prefix(expected_src_stem) {
            if !suffix.is_empty() {
                return format!("{dest_stem}{suffix}");
            }
        }
    }
    if let Some(stem_no_srt) = src_srt_name
        .strip_suffix(".srt")
        .or_else(|| src_srt_name.strip_suffix(".SRT"))
    {
        if let Some((_, lang)) = stem_no_srt.rsplit_once('.') {
            if !lang.is_empty()
                && lang.len() <= 16
                && lang
                    .chars()
                    .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
            {
                return format!("{dest_stem}.{lang}.srt");
            }
        }
    }
    format!("{dest_stem}.srt")
}

fn move_srt_files_from_stage(
    stage_dir: &Path,
    expected_src_stem: &str,
    target_dir: &Path,
    dest_stem: &str,
) -> Vec<String> {
    let mut moved_labels = Vec::new();
    let Ok(entries) = fs::read_dir(stage_dir) else {
        return moved_labels;
    };
    for entry in entries.filter_map(Result::ok) {
        let ep = entry.path();
        let is_srt = ep
            .extension()
            .and_then(|e| e.to_str())
            .map(|e| e.eq_ignore_ascii_case("srt"))
            .unwrap_or(false);
        if !ep.is_file() || !is_srt {
            continue;
        }
        let ep_name = ep.file_name().and_then(|s| s.to_str()).unwrap_or("");
        let out_name = subtitle_dest_filename(ep_name, expected_src_stem, dest_stem);
        let mut srt_dest = target_dir.join(&out_name);
        if srt_dest.exists() {
            let s_stem = Path::new(&out_name)
                .file_stem()
                .and_then(|s| s.to_str())
                .unwrap_or(dest_stem);
            for idx in 2..=999 {
                let alt = target_dir.join(format!("{s_stem} ({idx}).srt"));
                if !alt.exists() {
                    srt_dest = alt;
                    break;
                }
            }
        }
        let copy_fallback = || {
            let res = fs::copy(&ep, &srt_dest).map(|_| ());
            if res.is_err() {
                let _ = fs::remove_file(&srt_dest);
            }
            res
        };
        if !srt_dest.exists() && fs::rename(&ep, &srt_dest).or_else(|_| copy_fallback()).is_ok() {
            if let Some(final_name) = srt_dest.file_name().and_then(|s| s.to_str()) {
                if let Some(suffix) = final_name.strip_prefix(dest_stem) {
                    moved_labels.push(suffix.trim_start_matches('.').to_string());
                } else {
                    moved_labels.push(final_name.to_string());
                }
            }
        }
    }
    moved_labels.sort();
    moved_labels.dedup();
    moved_labels
}

#[allow(clippy::too_many_arguments)]
async fn run_subtitle_ytdlp_pass(
    url: &str,
    sub_args: &[String],
    template: &str,
    sub_stage: &Path,
    target_dir: &Path,
    expected_src_stem: &str,
    dest_stem: &str,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
    po_token: Option<&str>,
    cancel_notify: &Arc<Notify>,
    is_cancelled_flag: &Arc<std::sync::atomic::AtomicBool>,
) -> (Vec<String>, bool) {
    let mut args = vec![
        "--newline".into(),
        "--no-playlist".into(),
        "--no-check-certificates".into(),
        "-P".into(),
        sub_stage.to_string_lossy().to_string(),
        "-o".into(),
        template.to_string(),
    ];
    append_net_and_runtime_args(&mut args, proxy_setting, cookies_browser, cookies_file);
    if let Some(pot) = po_token.map(str::trim).filter(|s| !s.is_empty()) {
        args.extend([
            "--extractor-args".into(),
            format!("youtube:po_token={}", format_po_token_arg(pot)),
        ]);
    }
    args.extend(sub_args.iter().cloned());
    args.push("--".into());
    args.push(url.to_string());

    let bin = find_ytdlp_bin();
    let mut cmd = tokio::process::Command::new(&bin);
    configure_hidden_tokio_command(&mut cmd);
    cmd.args(&args)
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::piped());

    let Ok(mut child) = cmd.spawn() else {
        return (Vec::new(), false);
    };

    let stderr_handle = child.stderr.take().map(|err| {
        tokio::spawn(async move {
            let mut saw_429 = false;
            let mut reader = BufReader::new(err);
            let mut buf = Vec::new();
            while let Ok(n) = reader.read_until(b'\n', &mut buf).await {
                if n == 0 {
                    break;
                }
                let line = String::from_utf8_lossy(&buf);
                if line.contains("429") || line.to_ascii_lowercase().contains("too many requests") {
                    saw_429 = true;
                }
                buf.clear();
            }
            saw_429
        })
    });

    let wait_res = if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
        kill_process_tree(&mut child).await;
        None
    } else {
        tokio::select! {
            _ = cancel_notify.notified() => {
                kill_process_tree(&mut child).await;
                None
            }
            res = tokio::time::timeout(Duration::from_secs(75), child.wait()) => Some(res),
        }
    };

    if matches!(wait_res, Some(Err(_))) {
        kill_process_tree(&mut child).await;
    }

    let saw_429 = match stderr_handle {
        Some(h) => h.await.unwrap_or(false),
        None => false,
    };

    if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
        return (Vec::new(), saw_429);
    }

    let saved = move_srt_files_from_stage(sub_stage, expected_src_stem, target_dir, dest_stem);
    (saved, saw_429)
}

#[allow(clippy::too_many_arguments)]
async fn download_subtitles_best_effort<F>(
    url: &str,
    audio: &str,
    template: &str,
    stage_dir: &Path,
    target_dir: &Path,
    expected_src_stem: &str,
    dest_stem: &str,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
    po_token: Option<&str>,
    cancel_notify: &Arc<Notify>,
    is_cancelled_flag: &Arc<std::sync::atomic::AtomicBool>,
    emit: &mut F,
) where
    F: FnMut(DownloadProgressEvent) + Send,
{
    let sub_stage = stage_dir.join("_subs");
    if fs::create_dir_all(&sub_stage).is_err() {
        return;
    }

    let mut sub_args = get_ytdlp_subtitle_args(audio);
    let primary_langs = sub_args
        .windows(2)
        .find(|w| w[0] == "--sub-langs")
        .map(|w| w[1].clone())
        .unwrap_or_else(|| "ru,en".to_string());

    let (mut saved, mut saw_429) = run_subtitle_ytdlp_pass(
        url,
        &sub_args,
        template,
        &sub_stage,
        target_dir,
        expected_src_stem,
        dest_stem,
        proxy_setting,
        cookies_browser,
        cookies_file,
        po_token,
        cancel_notify,
        is_cancelled_flag,
    )
    .await;

    if !is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed)
        && saved.is_empty()
        && saw_429
        && primary_langs != "en,en-orig"
    {
        if let Some(pos) = sub_args.iter().position(|a| a == "--sub-langs") {
            if pos + 1 < sub_args.len() {
                sub_args[pos + 1] = "en,en-orig".to_string();
            }
        }
        let (fb_saved, fb_429) = run_subtitle_ytdlp_pass(
            url,
            &sub_args,
            template,
            &sub_stage,
            target_dir,
            expected_src_stem,
            dest_stem,
            proxy_setting,
            cookies_browser,
            cookies_file,
            po_token,
            cancel_notify,
            is_cancelled_flag,
        )
        .await;
        if !fb_saved.is_empty() {
            saved = fb_saved;
        }
        saw_429 = saw_429 || fb_429;
    }

    let _ = fs::remove_dir_all(&sub_stage);

    if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
        return;
    }

    if !saved.is_empty() && saw_429 {
        emit(DownloadProgressEvent::Log {
            text: format!(
                "Видео сохранено; скачаны доступные субтитры ({}), часть языков отклонена YouTube (HTTP 429)",
                saved.join(", ")
            ),
            level: "warn".into(),
        });
    } else if !saved.is_empty() {
        emit(DownloadProgressEvent::Log {
            text: format!("Субтитры сохранены: {}", saved.join(", ")),
            level: "info".into(),
        });
    } else if saw_429 {
        emit(DownloadProgressEvent::Log {
            text: "Видео сохранено, но YouTube отклонил субтитры (HTTP 429)".into(),
            level: "warn".into(),
        });
    } else {
        emit(DownloadProgressEvent::Log {
            text: "Видео сохранено (подходящие субтитры ru/en не найдены)".into(),
            level: "info".into(),
        });
    }
}

pub async fn run_download_task<F>(
    item: QueueItem,
    proxy_setting: String,
    cookies_browser: String,
    cookies_file: Option<String>,
    cancel_notify: Arc<Notify>,
    is_cancelled_flag: Arc<std::sync::atomic::AtomicBool>,
    exiting: Arc<std::sync::atomic::AtomicBool>,
    mut emit: F,
) where
    F: FnMut(DownloadProgressEvent) + Send,
{
    let target_dir = PathBuf::from(&item.output_dir);
    let _ = fs::create_dir_all(&target_dir);
    let stage_dir = crate::recovery::stage(&item);
    let prepare = || -> std::io::Result<()> {
        if stage_dir.is_symlink() || (stage_dir.exists() && !stage_dir.join(".queue-owned").is_file()) {
            return Err(std::io::Error::other("Некорректная папка очереди"));
        }
        fs::create_dir_all(&stage_dir)?;
        fs::write(stage_dir.join(".queue-owned"), b"v1")
    };
    if let Err(e) = prepare() {
        emit(DownloadProgressEvent::Finished {
            success: false,
            cancelled: false,
            file_path: None,
            error_message: Some(format!("Не удалось создать папку загрузки: {e}")),
        });
        return;
    }

    // Keep subtitle retrieval isolated in a non-fatal pass so YouTube HTTP 429 on subtitles never aborts video downloads.
    let preset_args = match get_ytdlp_preset_args_ext(
        &item.quality,
        &item.audio,
        false,
        item.sponsorblock,
        if item.sponsorblock_categories.trim().is_empty() {
            "sponsor"
        } else {
            &item.sponsorblock_categories
        },
        item.embed_chapters,
        item.split_chapters,
    ) {
        Ok(a) => a,
        Err(e) => {
            emit(DownloadProgressEvent::Finished {
                success: false,
                cancelled: false,
                file_path: None,
                error_message: Some(e),
            });
            return;
        }
    };

    let template = if let Some(suf) = item.format_suffix.as_deref().filter(|s| !s.is_empty()) {
        format!("%(title).170B [{suf}].%(ext)s")
    } else {
        "%(title).180B.%(ext)s".to_string()
    };

    let mut args = vec![
        "--newline".into(),
        "--no-playlist".into(),
        "--no-warnings".into(),
        "--continue".into(),
        "--retries".into(),
        "4".into(),
        "--fragment-retries".into(),
        "5".into(),
        "-P".into(),
        stage_dir.to_string_lossy().to_string(),
        "-o".into(),
        template.clone(),
        "--progress-template".into(),
        format!(
            "download:{PROGRESS_PREFIX}%(progress.downloaded_bytes|0)s|%(progress.total_bytes,progress.total_bytes_estimate|0)s|%(progress._percent_str|N/A)s|%(progress.speed|NA)s|%(progress.eta|NA)s"
        ),
        "--progress-template".into(),
        format!("postprocess:{POSTPROCESS_PREFIX}%(progress.status|started)s|%(progress.postprocessor|ffmpeg)s"),
        "--print".into(),
        format!("after_move:{FILE_PREFIX}%(filepath)s"),
    ];
    append_net_and_runtime_args(&mut args, &proxy_setting, &cookies_browser, cookies_file.as_deref());
    if let Some(pot) = item.po_token.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        let formatted_pot = format_po_token_arg(pot);
        args.extend(["--extractor-args".into(), format!("youtube:po_token={formatted_pot}")]);
    }
    let has_split_chapters = preset_args.iter().any(|a| a == "--split-chapters");
    args.extend(preset_args);
    if !crate::presets::is_audio_quality(&item.quality)
        && !args.iter().any(|a| a == "--remux-video")
    {
        args.extend(["--remux-video".into(), "mp4".into()]);
    }
    args.push("--".into());
    args.push(item.url.clone());

    let bin = find_ytdlp_bin();
    let mut cmd = tokio::process::Command::new(&bin);
    configure_hidden_tokio_command(&mut cmd);
    cmd.args(&args)
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::piped());

    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => {
            emit(DownloadProgressEvent::Finished {
                success: false,
                cancelled: false,
                file_path: None,
                error_message: Some(format!("Не удалось запустить yt-dlp: {e}")),
            });
            return;
        }
    };

    let stdout = child.stdout.take();
    let stderr = child.stderr.take();
    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<String>();

    async fn pump_lossy_lines<R: tokio::io::AsyncRead + Unpin>(
        pipe: R,
        prefix: &'static str,
        tx: tokio::sync::mpsc::UnboundedSender<String>,
    ) {
        let mut reader = BufReader::new(pipe);
        let mut buf = Vec::new();
        while let Ok(n) = reader.read_until(b'\n', &mut buf).await {
            if n == 0 {
                break;
            }
            let text = String::from_utf8_lossy(&buf)
                .trim_end_matches(&['\r', '\n'][..])
                .to_string();
            buf.clear();
            let msg = if prefix.is_empty() {
                text
            } else {
                format!("{prefix}{text}")
            };
            let _ = tx.send(msg);
        }
    }

    if let Some(out) = stdout {
        tokio::spawn(pump_lossy_lines(out, "", tx.clone()));
    }
    if let Some(err) = stderr {
        tokio::spawn(pump_lossy_lines(err, "ERR::", tx.clone()));
    }
    drop(tx);

    let mut final_stage_files: Vec<PathBuf> = Vec::new();
    let mut err_lines = Vec::new();
    let mut max_pct: f32 = 0.0;

    let pct_re = Regex::new(r"(\d+(?:\.\d+)?)%").unwrap();
    let std_re = Regex::new(r"^\[download\]\s+(\d+(?:\.\d+)?)%").unwrap();

    loop {
        if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
            kill_process_tree(&mut child).await;
            break;
        }
        tokio::select! {
            _ = cancel_notify.notified() => {
                kill_process_tree(&mut child).await;
                break;
            }
            line_opt = rx.recv() => {
                match line_opt {
                    Some(raw) => {
                        let (is_err, line) = if let Some(s) = raw.strip_prefix("ERR::") {
                            (true, s.trim().to_string())
                        } else {
                            (false, raw.trim().to_string())
                        };
                        if line.is_empty() {
                            continue;
                        }
                        if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
                            kill_process_tree(&mut child).await;
                            break;
                        }
                        if let Some(rest) = line.strip_prefix(PROGRESS_PREFIX) {
                            let parts: Vec<&str> = rest.split('|').collect();
                            if parts.len() >= 5 {
                                let dl = parts[0].trim().parse::<f64>().unwrap_or(0.0);
                                let total = parts[1].trim().parse::<f64>().unwrap_or(0.0);
                                let mut pct = if total > 0.0 {
                                    ((dl / total) * 100.0).clamp(0.0, 100.0) as f32
                                } else if let Some(m) = pct_re.captures(parts[2]) {
                                    m[1].parse::<f32>().unwrap_or(max_pct).clamp(0.0, 100.0)
                                } else {
                                    max_pct
                                };
                                if pct < max_pct && pct < 1.0 {
                                    pct = max_pct;
                                }
                                if pct > max_pct {
                                    max_pct = pct;
                                }
                                emit(DownloadProgressEvent::Progress {
                                    percent: Some(max_pct),
                                    speed: format_speed(parts[3]),
                                    eta: format_eta(parts[4]),
                                    stage_label: format!("{max_pct:.0}%"),
                                });
                            }
                            continue;
                        }
                        if let Some(rest) = line.strip_prefix(POSTPROCESS_PREFIX) {
                            let pp = rest.split('|').nth(1).unwrap_or("ffmpeg");
                            let lbl = if pp.contains("Sponsor") {
                                "Удаление рекламы (SponsorBlock)..."
                            } else {
                                "Сборка/обработка FFmpeg..."
                            };
                            emit(DownloadProgressEvent::Progress {
                                percent: Some(max_pct.max(99.0)),
                                speed: String::new(),
                                eta: String::new(),
                                stage_label: lbl.into(),
                            });
                            continue;
                        }
                        if let Some(fpath) = line.strip_prefix(FILE_PREFIX) {
                            let trimmed = fpath.trim();
                            if !trimmed.is_empty() {
                                let pb = PathBuf::from(trimmed);
                                if !final_stage_files.contains(&pb) {
                                    final_stage_files.push(pb);
                                }
                            }
                            continue;
                        }
                        if let Some(cap) = std_re.captures(&line) {
                            if let Ok(p) = cap[1].parse::<f32>() {
                                if p > max_pct {
                                    max_pct = p;
                                }
                                emit(DownloadProgressEvent::Progress {
                                    percent: Some(max_pct),
                                    speed: String::new(),
                                    eta: String::new(),
                                    stage_label: format!("{max_pct:.0}%"),
                                });
                            }
                            continue;
                        }
                        if line.starts_with("ERROR:") || (is_err && is_stderr_diagnostic_error(&line)) {
                            err_lines.push(line.clone());
                            emit(DownloadProgressEvent::Log {
                                text: line,
                                level: "error".into(),
                            });
                        }
                    }
                    None => break,
                }
            }
        }
        if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
            kill_process_tree(&mut child).await;
            break;
        }
    }

    let status = child.wait().await;
    if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
        if !exiting.load(std::sync::atomic::Ordering::SeqCst) { crate::recovery::discard(&item); }
        emit(DownloadProgressEvent::Finished {
            success: false,
            cancelled: true,
            file_path: None,
            error_message: Some("Загрузка отменена пользователем".into()),
        });
        return;
    }

    let ok = status.map(|s| s.success()).unwrap_or(false);
    if !ok {
        // Retry keeps the same private staging folder and any .part / .ytdl files.
        let msg = if err_lines.is_empty() {
            "Ошибка скачивания yt-dlp".to_string()
        } else {
            format_ytdlp_error_lines(&err_lines)
        };
        emit(DownloadProgressEvent::Finished {
            success: false,
            cancelled: false,
            file_path: None,
            error_message: Some(msg),
        });
        return;
    }

    // Move downloaded media (all chapter files when --split-chapters is active) + sidecar .srt files
    let mut moved_main: Option<PathBuf> = None;
    let is_media_ext = |p: &Path| {
        p.is_file()
            && matches!(
                p.extension().and_then(|e| e.to_str()).unwrap_or("").to_ascii_lowercase().as_str(),
                "mp4" | "mkv" | "webm" | "mp3" | "flac" | "m4a" | "opus" | "ogg" | "wav" | "aac"
            )
    };
    let mut stage_media_files: Vec<PathBuf> = fs::read_dir(&stage_dir)
        .ok()
        .into_iter()
        .flat_map(|rd| rd.filter_map(Result::ok))
        .map(|e| e.path())
        .filter(|p| is_media_ext(p))
        .collect();
    stage_media_files.sort();
    let files_to_move = pick_stage_files_to_move(
        final_stage_files,
        stage_media_files,
        has_split_chapters,
    );

    let mut subs_fetched = false;
    let mut move_error: Option<String> = None;
    let multi_chapter_split = has_split_chapters && files_to_move.len() > 1;
    for src_main in files_to_move {
        if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
            if !exiting.load(std::sync::atomic::Ordering::SeqCst) { crate::recovery::discard(&item); }
            emit(DownloadProgressEvent::Finished {
                success: false,
                cancelled: true,
                file_path: None,
                error_message: None,
            });
            return;
        }
        if src_main.is_file() {
            if is_audio_quality(&item.quality) {
                if let Some(ref overrides) = item.metadata_overrides {
                    let effective_overrides = if multi_chapter_split {
                        let mut cloned = overrides.clone();
                        cloned.title = None;
                        cloned
                    } else {
                        overrides.clone()
                    };
                    let _ = apply_audio_tags_and_cover(&src_main, &effective_overrides, &proxy_setting).await;
                }
                if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
                    if !exiting.load(std::sync::atomic::Ordering::SeqCst) { crate::recovery::discard(&item); }
                    emit(DownloadProgressEvent::Finished {
                        success: false,
                        cancelled: true,
                        file_path: None,
                        error_message: None,
                    });
                    return;
                }
                let (mut l_title, mut l_artist, mut l_album, mut l_dur) = (
                    item.title.clone().unwrap_or_default(),
                    item.metadata_overrides
                        .as_ref()
                        .and_then(|o| o.artist.clone())
                        .or_else(|| item.artist.clone())
                        .unwrap_or_default(),
                    item.metadata_overrides
                        .as_ref()
                        .and_then(|o| o.album.clone())
                        .unwrap_or_default(),
                    0u64,
                );
                if let Ok(probe) = Probe::open(&src_main) {
                    if let Ok(tagged) = probe.read() {
                        l_dur = tagged.properties().duration().as_secs();
                        if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
                            if let Some(t) = tag.title().filter(|s| !s.trim().is_empty()) {
                                l_title = t.trim().to_string();
                            }
                            if let Some(a) = tag.artist().filter(|s| !s.trim().is_empty()) {
                                l_artist = a.trim().to_string();
                            }
                            if let Some(al) = tag.album().filter(|s| !s.trim().is_empty()) {
                                l_album = al.trim().to_string();
                            }
                        }
                    }
                }
                if item.auto_fetch_lyrics
                    && !is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed)
                    && !lrc_sidecar_path(&src_main).is_file()
                    && !l_title.trim().is_empty()
                {
                    emit(DownloadProgressEvent::Progress {
                        percent: Some(99.0),
                        speed: String::new(),
                        eta: String::new(),
                        stage_label: "Текст песни (.lrc)...".into(),
                    });
                    let _ = tokio::time::timeout(
                        Duration::from_secs(6),
                        resolve_lyrics_for_track(
                            &l_title,
                            &l_artist,
                            &l_album,
                            l_dur,
                            Some(&src_main),
                            true,
                            false,
                            &proxy_setting,
                        ),
                    )
                    .await;
                }
                if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
                    if !exiting.load(std::sync::atomic::Ordering::SeqCst) { crate::recovery::discard(&item); }
                    emit(DownloadProgressEvent::Finished {
                        success: false,
                        cancelled: true,
                        file_path: None,
                        error_message: None,
                    });
                    return;
                }
                let final_dir = if item.smart_folders {
                    crate::library::smart_music_target_dir(&target_dir, &l_artist, &l_album)
                } else {
                    target_dir.clone()
                };
                match crate::library::move_track_with_lrc(&src_main, &final_dir) {
                    Ok(dest) => {
                        if moved_main.is_none() {
                            moved_main = Some(dest);
                        }
                    }
                    Err(e) => {
                        if move_error.is_none() {
                            move_error = Some(e.clone());
                        }
                        emit(DownloadProgressEvent::Log {
                            text: format!("Не удалось перенести аудио с текстом: {e}"),
                            level: "warn".into(),
                        });
                    }
                }
                continue;
            }
            if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
                if !exiting.load(std::sync::atomic::Ordering::SeqCst) { crate::recovery::discard(&item); }
                emit(DownloadProgressEvent::Finished {
                    success: false,
                    cancelled: true,
                    file_path: None,
                    error_message: None,
                });
                return;
            }
            let dest = find_unique_target(&target_dir, &src_main);
            let moved_ok = if fs::rename(&src_main, &dest).is_ok() {
                Ok(())
            } else {
                match fs::copy(&src_main, &dest) {
                    Ok(_) => Ok(()),
                    Err(e) => {
                        let _ = fs::remove_file(&dest);
                        Err(e)
                    }
                }
            };
            if let Err(e) = moved_ok {
                if move_error.is_none() {
                    move_error = Some(format!("Не удалось сохранить видео: {e}"));
                }
                continue;
            }
            if true {
                let src_stem = src_main.file_stem().and_then(|s| s.to_str()).unwrap_or("");
                if let Some(dest_stem) = dest.file_stem().and_then(|s| s.to_str()) {
                    let _ = move_srt_files_from_stage(&stage_dir, src_stem, &target_dir, dest_stem);
                    if !subs_fetched
                        && item.download_subtitles
                        && !is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed)
                    {
                        subs_fetched = true;
                        emit(DownloadProgressEvent::Progress {
                            percent: Some(99.0),
                            speed: String::new(),
                            eta: String::new(),
                            stage_label: "Субтитры (.srt)...".into(),
                        });
                        download_subtitles_best_effort(
                            &item.url,
                            &item.audio,
                            &template,
                            &stage_dir,
                            &target_dir,
                            src_stem,
                            dest_stem,
                            &proxy_setting,
                            &cookies_browser,
                            cookies_file.as_deref(),
                            item.po_token.as_deref(),
                            &cancel_notify,
                            &is_cancelled_flag,
                            &mut emit,
                        )
                        .await;
                    }
                }
                if moved_main.is_none() {
                    moved_main = Some(dest);
                }
            }
        }
    }

    if moved_main.is_some()
        || (is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed)
            && !exiting.load(std::sync::atomic::Ordering::SeqCst))
    {
        crate::recovery::discard(&item);
    }
    if is_cancelled_flag.load(std::sync::atomic::Ordering::Relaxed) {
        emit(DownloadProgressEvent::Finished {
            success: false,
            cancelled: true,
            file_path: None,
            error_message: None,
        });
    } else if let Some(path) = moved_main {
        emit(DownloadProgressEvent::Finished {
            success: true,
            cancelled: false,
            file_path: Some(path),
            error_message: None,
        });
    } else {
        emit(DownloadProgressEvent::Finished {
            success: false,
            cancelled: false,
            file_path: None,
            error_message: Some(move_error.unwrap_or_else(|| "Файл не найден после завершения обработки.".into())),
        });
    }
}

fn pick_stage_files_to_move(
    final_stage_files: Vec<PathBuf>,
    stage_media_files: Vec<PathBuf>,
    has_split_chapters: bool,
) -> Vec<PathBuf> {
    if has_split_chapters && stage_media_files.len() > 1 {
        return stage_media_files;
    }
    let mut existing: Vec<PathBuf> = Vec::new();
    for p in final_stage_files {
        if p.is_file() && !existing.contains(&p) {
            existing.push(p);
        }
    }
    if !existing.is_empty() {
        return existing;
    }
    stage_media_files
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_metadata_handles_video_and_tracks() {
        let json = r#"{
            "title": "Demo Track",
            "channel": "DemoAuthor",
            "duration": 215,
            "formats": [
                {"vcodec": "avc1", "acodec": "none", "width": 1920, "height": 1080, "fps": 60},
                {"vcodec": "none", "acodec": "mp4a.40.2", "abr": 128, "language": "ru", "format_note": "Russian"},
                {"vcodec": "none", "acodec": "opus", "abr": 160, "language": "en", "format_note": "original"}
            ]
        }"#;
        let meta = parse_metadata_json(json, "https://www.youtube.com/watch?v=123").unwrap();
        assert_eq!(meta.title, "Demo Track");
        assert_eq!(meta.duration_str, "3:35");
        assert!(meta.has_ru_audio);
        assert!(meta.has_original_audio);
        assert!(meta.available_video_qualities.contains(&"1080p".to_string()));
        assert!(meta.available_music_qualities.contains(&"audio_mp3".to_string()));
        assert_eq!(meta.video_format_notes.get("max").map(String::as_str), Some("1080p 60fps"));
    }

    #[test]
    fn parse_metadata_prefers_highest_resolution_and_fps() {
        let json = r#"{
            "title": "60fps Test",
            "formats": [
                {"vcodec": "avc1", "acodec": "none", "width": 426, "height": 240, "fps": 30},
                {"vcodec": "avc1", "acodec": "none", "width": 640, "height": 360, "fps": 60},
                {"vcodec": "vp9", "acodec": "none", "width": 1920, "height": 1080, "fps": 60},
                {"vcodec": "av01", "acodec": "none", "width": 1920, "height": 1080, "fps": 25}
            ]
        }"#;
        let meta = parse_metadata_json(json, "https://www.youtube.com/watch?v=456").unwrap();
        assert_eq!(meta.video_format_notes.get("640x480").map(String::as_str), Some("640×360 60fps"));
        assert_eq!(meta.video_format_notes.get("1080p").map(String::as_str), Some("1080p 60fps"));
        assert_eq!(meta.video_format_notes.get("max").map(String::as_str), Some("1080p 60fps"));
    }

    #[test]
    fn diagnostic_error_captures_python_exceptions_ahead_of_pyinstaller_wrapper() {
        assert!(is_stderr_diagnostic_error("SyntaxError: Invalid filter specification '!format_note*=dub'"));
        assert!(is_stderr_diagnostic_error("sqlite3.OperationalError: database is locked"));
        assert!(is_stderr_diagnostic_error("[PYI-30188:ERROR] Failed to execute script '__main__' due to unhandled exception!"));
        assert!(!is_stderr_diagnostic_error("  File \"yt_dlp\\YoutubeDL.py\", line 2259, in _build_format_filter"));
        assert!(!is_stderr_diagnostic_error("WARNING: [youtube] Retrying (1/3)..."));

        let captured = vec![
            "SyntaxError: Invalid filter specification '!format_note*=dub'".to_string(),
            "[PYI-30188:ERROR] Failed to execute script '__main__' due to unhandled exception!".to_string(),
        ];
        let summary = format_ytdlp_error_lines(&captured);
        assert!(summary.contains("SyntaxError:"));
        assert!(!summary.contains("[PYI-30188:ERROR]"));
        let hint429 = friendly_error_hint("ERROR: Unable to download video subtitles for 'ru': HTTP Error 429: Too Many Requests");
        assert!(hint429.contains("429"));
        assert_eq!(
            subtitle_dest_filename("A Video [id].ru.srt", "A Video [id]", "A Video (1)"),
            "A Video (1).ru.srt"
        );
        assert_eq!(
            subtitle_dest_filename("Different Title [xyz].en.srt", "A Video", "A Video"),
            "A Video.en.srt"
        );
    }

    #[tokio::test]
    #[ignore = "requires live internet access"]
    async fn live_subtitles_best_effort_survives_429() {
        let base = std::env::temp_dir().join(format!("yt_sub_e2e_{}", uuid::Uuid::new_v4()));
        let stage = base.join("stage");
        let target = base.join("Макс MP4");
        fs::create_dir_all(&stage).unwrap();
        fs::create_dir_all(&target).unwrap();

        let cancel_notify = Arc::new(Notify::new());
        let cancel_flag = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let mut logs = Vec::new();
        let mut emit = |ev: DownloadProgressEvent| {
            if let DownloadProgressEvent::Log { text, level } = ev {
                logs.push(format!("[{level}] {text}"));
            }
        };

        download_subtitles_best_effort(
            "https://www.youtube.com/watch?v=347W0EMSBJs",
            AUDIO_ORIGINAL,
            "%(title).180B.%(ext)s",
            &stage,
            &target,
            "A Proper F-You to Sam Altman",
            "A Proper F-You to Sam Altman",
            "auto",
            "firefox",
            None,
            None,
            &cancel_notify,
            &cancel_flag,
            &mut emit,
        )
        .await;

        println!("[LIVE SUBS] target_files={:?} logs={logs:?}", fs::read_dir(&target).unwrap().filter_map(Result::ok).map(|e| e.file_name()).collect::<Vec<_>>());
        assert!(!logs.is_empty(), "Expected subtitle log feedback");
        let has_srt = fs::read_dir(&target)
            .unwrap()
            .filter_map(Result::ok)
            .any(|e| e.path().extension().and_then(|s| s.to_str()) == Some("srt"));
        assert!(has_srt, "Expected fallback English .srt even when RU subtitle hits 429: logs={logs:?}");
        let _ = fs::remove_dir_all(&base);
    }

    #[tokio::test]
    #[ignore = "requires live internet access"]
    async fn live_max_mp4_download_smoke() {
        let base = std::env::temp_dir().join(format!("yt_dl_e2e_{}", uuid::Uuid::new_v4()));
        let out_dir = base.join("Макс MP4");
        fs::create_dir_all(&out_dir).unwrap();

        let item = QueueItem {
            resume_id: uuid::Uuid::new_v4().to_string(),
            album_group: String::new(),
            item_id: 1,
            url: "https://www.youtube.com/watch?v=jNQXAC9IVRw".to_string(),
            section: "video".to_string(),
            source_label: "YouTube".to_string(),
            quality: QUALITY_MAX.to_string(),
            audio: AUDIO_ORIGINAL.to_string(),
            output_dir: out_dir.to_string_lossy().to_string(),
            format_suffix: None,
            title: Some("Me at the zoo".to_string()),
            artist: None,
            thumbnail_url: None,
            duration_str: "0:19".to_string(),
            status: "downloading".to_string(),
            percent: Some(0.0),
            stage_label: "Загрузка".to_string(),
            filename: None,
            error: None,
            download_subtitles: false,
            sponsorblock: true,
            auto_fetch_lyrics: false,
            metadata_overrides: None,
            smart_folders: false,
            ..Default::default()
        };

        let cancel_notify = Arc::new(Notify::new());
        let cancel_flag = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let mut logs = Vec::new();
        let mut finished: Option<(bool, Option<PathBuf>, Option<String>)> = None;

        run_download_task(
            item,
            "auto".to_string(),
            "firefox".to_string(),
            None,
            cancel_notify,
            cancel_flag,
            Arc::new(std::sync::atomic::AtomicBool::new(false)),
            |ev| match ev {
                DownloadProgressEvent::Log { text, level } => {
                    logs.push(format!("[{level}] {text}"));
                }
                DownloadProgressEvent::Finished {
                    success,
                    file_path,
                    error_message,
                    ..
                } => {
                    finished = Some((success, file_path, error_message));
                }
                _ => {}
            },
        )
        .await;

        let (ok, path_opt, err_opt) = finished.expect("Finished event missing");
        assert!(ok, "Download failed: err={err_opt:?} logs={logs:?}");
        let fp = path_opt.expect("Downloaded path missing");
        assert!(fp.is_file(), "Output file does not exist: {}", fp.display());
        let size = fs::metadata(&fp).unwrap().len();
        assert!(size > 50_000, "Output file unexpectedly small: {size}");
        assert!(
            fp.to_string_lossy().contains("Макс MP4"),
            "UTF-8 Cyrillic output dir lost: {}",
            fp.display()
        );
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn pick_stage_files_falls_back_when_after_move_path_missing_on_disk() {
        let base = std::env::temp_dir().join(format!("yt_stage_pick_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&base).unwrap();
        let real_file = base.join("Me at the zoo.mp4");
        fs::write(&real_file, b"mp4bytes").unwrap();
        let ghost_mojibake = base.join("\u{FFFD}_missing.mp4");

        let single = pick_stage_files_to_move(
            vec![ghost_mojibake],
            vec![real_file.clone()],
            false,
        );
        assert_eq!(single, vec![real_file.clone()]);

        let ch1 = base.join("Video - 001 Intro.mp4");
        let ch2 = base.join("Video - 002 Part.mp4");
        fs::write(&ch1, b"1").unwrap();
        fs::write(&ch2, b"2").unwrap();
        let multi = pick_stage_files_to_move(
            vec![ch1.clone()],
            vec![ch1.clone(), ch2.clone()],
            true,
        );
        assert_eq!(multi, vec![ch1.clone(), ch2.clone()]);

        let playlist_multi = pick_stage_files_to_move(
            vec![ch1.clone(), ch2.clone(), ch1.clone()],
            vec![ch1.clone(), ch2.clone()],
            false,
        );
        assert_eq!(playlist_multi, vec![ch1, ch2]);
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn format_po_token_arg_preserves_base64_plus_and_client_prefix() {
        assert_eq!(
            format_po_token_arg("abc+def/ghi=="),
            "web.gvs+abc+def/ghi=="
        );
        assert_eq!(
            format_po_token_arg("mweb.gvs+xyz+123=="),
            "mweb.gvs+xyz+123=="
        );
        assert_eq!(
            format_po_token_arg("android:token123"),
            "android:token123"
        );
    }

    #[test]
    fn parse_metadata_includes_russian_dubbed_audio_tracks() {
        let raw = r#"{
            "id": "abc12345678",
            "title": "Multi Lang",
            "formats": [
                {"format_id": "137", "vcodec": "avc1", "acodec": "none", "height": 1080, "width": 1920, "fps": 30},
                {"format_id": "251-1", "vcodec": "none", "acodec": "opus", "abr": 128, "language": "en", "format_note": "English original (default), medium"},
                {"format_id": "251-2", "vcodec": "none", "acodec": "opus", "abr": 128, "language": "ru-RU", "format_note": "Russian (auto-dubbed), medium"}
            ]
        }"#;
        let meta = parse_metadata_json(raw, "https://youtube.com/watch?v=abc12345678").unwrap();
        assert!(meta.has_ru_audio, "Russian auto-dubbed ru-RU track must be detected");
        assert!(meta.available_audio_tracks.iter().any(|t| t.code == AUDIO_RU));
    }
}
