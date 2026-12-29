use regex::Regex;
use reqwest::{Client, Proxy};
use std::path::PathBuf;
use std::sync::OnceLock;
use std::time::Duration;
use url::Url;

pub const DEFAULT_MAX_CONCURRENT: usize = 1;

pub const QUALITY_360P: &str = "360p";
pub const QUALITY_640X480: &str = "640x480";
pub const QUALITY_720P: &str = "720p";
pub const QUALITY_1080P: &str = "1080p";
pub const QUALITY_1440P: &str = "1440p";
pub const QUALITY_2160P: &str = "2160p";
pub const QUALITY_MAX: &str = "max";
pub const QUALITY_AUDIO_MP3: &str = "audio_mp3";
pub const QUALITY_AUDIO_FLAC: &str = "audio_flac";
pub const QUALITY_AUDIO_M4A: &str = "audio_m4a";
pub const QUALITY_AUDIO_OPUS: &str = "audio_opus";

pub const CODEC_MODES: &[(&str,&str,u32)] = &[
    ("h264_30", "avc", 30),
    ("h264_60", "avc", 60),
    ("vp9_30", "vp9", 30),
    ("vp9_60", "vp9", 60),
    ("av1_30", "av01", 30),
    ("av1_60", "av01", 60),
];
pub const VIDEO_QUALITIES: &[&str] = &[
    QUALITY_360P,
    QUALITY_640X480,
    QUALITY_720P,
    QUALITY_1080P,
    QUALITY_1440P,
    QUALITY_2160P,
    QUALITY_MAX,
    "h264_30",
    "h264_60",
    "vp9_30",
    "vp9_60",
    "av1_30",
    "av1_60",
];

pub const MUSIC_QUALITIES: &[&str] = &[
    QUALITY_AUDIO_MP3,
    QUALITY_AUDIO_FLAC,
    QUALITY_AUDIO_M4A,
    QUALITY_AUDIO_OPUS,
    "audio_source",
];

pub const AUDIO_ORIGINAL: &str = "original";
pub const AUDIO_RU: &str = "ru";

pub fn is_audio_quality(q: &str) -> bool {
    MUSIC_QUALITIES.contains(&q)
}

pub fn format_output_subdir(q: &str) -> Option<&'static str> {
    match q {
        QUALITY_360P => Some("360p"),
        QUALITY_640X480 => Some("640x480"),
        QUALITY_720P => Some("720p"),
        QUALITY_1080P => Some("1080p"),
        QUALITY_1440P => Some("2K (1440p)"),
        QUALITY_2160P => Some("4K (2160p)"),
        QUALITY_MAX => Some("Макс MP4"),
        _ => None,
    }
}

#[allow(dead_code)]
pub fn quality_short_label(q: &str) -> &'static str {
    match q {
        QUALITY_360P => "360p",
        QUALITY_640X480 => "640×480",
        QUALITY_720P => "720p",
        QUALITY_1080P => "1080p",
        QUALITY_1440P => "2K",
        QUALITY_2160P => "4K",
        QUALITY_MAX => "Макс MP4",
        QUALITY_AUDIO_MP3 => "MP3",
        QUALITY_AUDIO_FLAC => "FLAC",
        QUALITY_AUDIO_M4A => "M4A",
        QUALITY_AUDIO_OPUS => "OPUS",
        "h264_30" => "H.264 · ≤30 FPS",
        "h264_60" => "H.264 · 48–60 FPS",
        "vp9_30" => "VP9 · ≤30 FPS",
        "vp9_60" => "VP9 · 48–60 FPS",
        "av1_30" => "AV1 · ≤30 FPS",
        "av1_60" => "AV1 · 48–60 FPS",
        "audio_source" => "Исходный",
        _ => "Видео",
    }
}

pub fn quality_description(q: &str) -> &'static str {
    match q {
        QUALITY_360P => "360p — компактный MP4",
        QUALITY_640X480 => "640×480 — H.264 + AAC (.mp4)",
        QUALITY_720P => "720p HD — H.264 + AAC (.mp4)",
        QUALITY_1080P => "1080p FullHD — (.mp4)",
        QUALITY_1440P => "2K 1440p QHD — (.mp4)",
        QUALITY_2160P => "4K 2160p UltraHD — (.mp4)",
        QUALITY_MAX => "Максимум — лучшее качество (.mp4)",
        QUALITY_AUDIO_MP3 => "MP3 — лучший VBR (~V0) + теги",
        QUALITY_AUDIO_FLAC => "FLAC — lossless + обложка и теги",
        QUALITY_AUDIO_M4A => "M4A (AAC) — лучший поток + теги",
        QUALITY_AUDIO_OPUS => "OPUS — макс. эффективность + теги",
        "audio_source" => "Исходный кодек, когда он поддерживается",
        _ => quality_short_label(q),
    }
}

pub fn normalize_audio_mode(raw: Option<&str>) -> Option<String> {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"^[a-z]{2,3}(?:-[a-z0-9]{2,8})?$").unwrap());
    let cleaned = raw?.trim().to_ascii_lowercase();
    if cleaned == AUDIO_ORIGINAL {
        return Some(AUDIO_ORIGINAL.to_string());
    }
    if re.is_match(&cleaned) {
        return Some(cleaned);
    }
    None
}

pub fn format_audio_label(code: &str, note: &str) -> String {
    let norm = match normalize_audio_mode(Some(code)) {
        Some(n) => n,
        None => return code.to_string(),
    };
    let label = match norm.as_str() {
        AUDIO_ORIGINAL => "Оригинал (без автодубляжа)".to_string(),
        "ru" => "Русский (ru)".to_string(),
        "en" => "English (en)".to_string(),
        "uk" => "Українська (uk)".to_string(),
        "es" => "Español (es)".to_string(),
        "de" => "Deutsch (de)".to_string(),
        "fr" => "Français (fr)".to_string(),
        "ja" => "日本語 (ja)".to_string(),
        "ko" => "한국어 (ko)".to_string(),
        "zh" => "中文 (zh)".to_string(),
        "pt" => "Português (pt)".to_string(),
        "it" => "Italiano (it)".to_string(),
        "tr" => "Türkçe (tr)".to_string(),
        "pl" => "Polski (pl)".to_string(),
        other => format!("Язык ({other})"),
    };
    let note = note.trim();
    if note.is_empty() {
        label
    } else {
        format!("{label} ({note})")
    }
}

fn audio_selector_expr(audio: &str) -> String {
    let norm = normalize_audio_mode(Some(audio)).unwrap_or_else(|| AUDIO_ORIGINAL.to_string());
    if norm == AUDIO_ORIGINAL {
        "(ba[language^=und]/ba[format_note*=original]/ba[format_note*=Original]/ba[format_note!*=dub]/ba)"
            .to_string()
    } else {
        format!("(ba[language^={norm}]/ba)")
    }
}

pub fn get_ytdlp_preset_args(
    quality: &str,
    audio: &str,
    download_subtitles: bool,
    sponsorblock: bool,
) -> Result<Vec<String>, String> {
    let aud = audio_selector_expr(audio);
    let mut args = match quality {
        QUALITY_360P => vec![
            "-f".into(),
            format!("bv[height<=360][vcodec!*=av01]+{aud}/bv[height<=360]+{aud}/b[height<=360]"),
            "--merge-output-format".into(),
            "mp4".into(),
        ],
        QUALITY_640X480 => vec![
            "-f".into(),
            format!("bv[width<=640][height<=480]+{aud}/b[width<=640][height<=480]"),
            "-S".into(),
            "vcodec:h264,acodec:aac".into(),
            "--merge-output-format".into(),
            "mp4".into(),
        ],
        QUALITY_720P => vec![
            "-f".into(),
            format!("bv[height<=720]+{aud}/b[height<=720]"),
            "-S".into(),
            "vcodec:h264,acodec:aac".into(),
            "--merge-output-format".into(),
            "mp4".into(),
        ],
        QUALITY_1080P => vec![
            "-f".into(),
            format!("bv[height<=1080][vcodec!*=av01]+{aud}/bv[height<=1080]+{aud}/b[height<=1080]"),
            "--merge-output-format".into(),
            "mp4".into(),
        ],
        QUALITY_1440P => vec![
            "-f".into(),
            format!("bv[height<=1440][vcodec!*=av01]+{aud}/bv[height<=1440]+{aud}/b[height<=1440]"),
            "--merge-output-format".into(),
            "mp4".into(),
        ],
        QUALITY_2160P => vec![
            "-f".into(),
            format!("bv[height<=2160][vcodec!*=av01]+{aud}/bv[height<=2160]+{aud}/b[height<=2160]"),
            "--merge-output-format".into(),
            "mp4".into(),
        ],
        QUALITY_MAX => vec![
            "-f".into(),
            format!("bv*[vcodec!*=av01]+{aud}/bv*+{aud}/b"),
            "--merge-output-format".into(),
            "mp4".into(),
        ],
        QUALITY_AUDIO_MP3 => vec![
            "-f".into(),
            format!("{aud}/b/ba"),
            "-x".into(),
            "--audio-format".into(),
            "mp3".into(),
            "--audio-quality".into(),
            "0".into(),
            "--embed-metadata".into(),
            "--embed-thumbnail".into(),
        ],
        QUALITY_AUDIO_FLAC => vec![
            "-f".into(),
            format!("{aud}/b/ba"),
            "-x".into(),
            "--audio-format".into(),
            "flac".into(),
            "--embed-metadata".into(),
            "--embed-thumbnail".into(),
        ],
        QUALITY_AUDIO_M4A => vec![
            "-f".into(),
            format!("{aud}/b/ba"),
            "-x".into(),
            "--audio-format".into(),
            "m4a".into(),
            "--audio-quality".into(),
            "0".into(),
            "--embed-metadata".into(),
            "--embed-thumbnail".into(),
        ],
        QUALITY_AUDIO_OPUS => vec![
            "-f".into(),
            format!("{aud}/b/ba"),
            "-x".into(),
            "--audio-format".into(),
            "opus".into(),
            "--audio-quality".into(),
            "0".into(),
            "--embed-metadata".into(),
            "--embed-thumbnail".into(),
        ],
        "audio_source" => vec!["-f".into(),format!("{aud}/b"),"-x".into(),"--audio-format".into(),"best".into(),"--embed-metadata".into()],
        other => {
            let Some((_,codec,fps))=CODEC_MODES.iter().find(|(q,_,_)| *q==other) else {
                return Err(format!("Unsupported quality preset: {other}"));
            };
            let range = if *fps==30 {"[fps<=30]"} else {"[fps>=48][fps<=60]"};
            let limits=format!("[vcodec^={codec}]{range}");
            vec!["-f".into(),format!("bv{limits}+{aud}/b{limits}"),"--merge-output-format".into(),"mp4".into()]
        },
    };

    if download_subtitles && !is_audio_quality(quality) {
        args.extend([
            "--write-subs".into(),
            "--write-auto-subs".into(),
            "--sub-langs".into(),
            subtitle_langs_for_audio(audio),
            "--convert-subs".into(),
            "srt".into(),
        ]);
    }
    if sponsorblock && !is_audio_quality(quality) {
        args.extend(["--sponsorblock-remove".into(), "sponsor".into()]);
    }
    Ok(args)
}

pub fn normalize_sponsorblock_categories(raw: &str) -> String {
    let trimmed = raw.trim().to_ascii_lowercase();
    if trimmed.is_empty() {
        return "sponsor".to_string();
    }
    let (prefix, body) = if let Some(rest) = trimmed.strip_prefix("mark:") {
        ("mark:", rest)
    } else {
        ("", trimmed.as_str())
    };
    let clean: Vec<&str> = body
        .split(',')
        .map(str::trim)
        .filter(|tok| {
            !tok.is_empty()
                && tok
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'_')
        })
        .collect();
    if clean.is_empty() {
        format!("{prefix}sponsor")
    } else {
        format!("{prefix}{}", clean.join(","))
    }
}

pub fn get_ytdlp_preset_args_ext(
    quality: &str,
    audio: &str,
    download_subtitles: bool,
    sponsorblock: bool,
    sponsorblock_categories: &str,
    embed_chapters: bool,
    split_chapters: bool,
) -> Result<Vec<String>, String> {
    let mut args = get_ytdlp_preset_args(quality, audio, download_subtitles, false)?;
    let norm_sb = normalize_sponsorblock_categories(sponsorblock_categories);
    let is_audio = is_audio_quality(quality);
    if sponsorblock {
        let (mark_only, cats_raw) = if let Some(rest) = norm_sb.strip_prefix("mark:") {
            (true, rest)
        } else {
            (false, norm_sb.as_str())
        };
        let cats = if cats_raw == "all" {
            if is_audio {
                "sponsor,selfpromo,interaction,intro,outro,music_offtopic"
            } else {
                "sponsor,selfpromo,interaction,intro,outro"
            }
        } else if cats_raw == "music" {
            "music_offtopic"
        } else {
            cats_raw
        };
        if !cats.is_empty() && (!is_audio || cats.contains("music_offtopic")) {
            let flag = if mark_only {
                "--sponsorblock-mark"
            } else {
                "--sponsorblock-remove"
            };
            args.extend([flag.into(), cats.into()]);
        }
    }
    if embed_chapters {
        args.push("--embed-chapters".into());
    }
    if split_chapters {
        args.push("--split-chapters".into());
    }
    Ok(args)
}

/// Parses a Netscape cookies.txt file into a `Cookie` header string for YouTube / YT Music domains.
pub fn parse_netscape_cookies_header(cookies_file: Option<&str>) -> Option<String> {
    let cf = normalize_cookies_file(cookies_file)?;
    let content = std::fs::read_to_string(cf).ok()?;
    let now_epoch = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let mut by_name: std::collections::HashMap<String, ((u8, bool), String)> =
        std::collections::HashMap::new();
    let mut order: Vec<String> = Vec::new();
    let mut has_socs = false;
    for line in content.lines() {
        let trimmed = line.trim();
        let t = trimmed
            .strip_prefix("#HttpOnly_")
            .or_else(|| trimmed.strip_prefix("#httponly_"))
            .unwrap_or(trimmed);
        if t.is_empty() || t.starts_with('#') {
            continue;
        }
        let cols: Vec<&str> = t.split('\t').collect();
        if cols.len() < 7 {
            continue;
        }
        let domain = cols[0].trim().to_ascii_lowercase();
        let priority: u8 = match domain.as_str() {
            "music.youtube.com" | ".music.youtube.com" => 3,
            "www.youtube.com" | "youtube.com" | ".youtube.com" => 2,
            "google.com" | ".google.com" => 1,
            _ => continue,
        };
        let cookie_path = cols[2].trim();
        let is_root_path = cookie_path.is_empty() || cookie_path == "/";
        if let Ok(exp) = cols[4].trim().parse::<u64>() {
            if exp > 0 && exp < now_epoch {
                continue;
            }
        }
        let name = cols[5].trim();
        let val = cols[6].trim();
        if matches!(
            name,
            "LSID"
                | "ACCOUNT_CHOOSER"
                | "__Host-GAPS"
                | "__Host-1PLSID"
                | "__Host-3PLSID"
                | "SMSV"
                | "OSID"
                | "__Host-OSID"
                | "GAPS"
        ) {
            continue;
        }
        if name.is_empty()
            || name.bytes().any(|b| b < 0x20 || b == 0x7f || b == b';' || b == b'=')
            || val.bytes().any(|b| b < 0x20 || b == 0x7f)
        {
            continue;
        }
        if name.starts_with("__Host-") && domain != "music.youtube.com" {
            continue;
        }
        if name == "SOCS" {
            has_socs = true;
        }
        let rank = (priority, is_root_path);
        match by_name.get(name) {
            None => {
                order.push(name.to_string());
                by_name.insert(name.to_string(), (rank, format!("{name}={val}")));
            }
            Some((prev_rank, _)) if rank.0 > prev_rank.0 || (rank.0 == prev_rank.0 && (rank.1 || !prev_rank.1)) => {
                by_name.insert(name.to_string(), (rank, format!("{name}={val}")));
            }
            _ => {}
        }
    }
    if order.is_empty() {
        return None;
    }
    let mut pairs: Vec<String> = order
        .into_iter()
        .filter_map(|k| by_name.remove(&k).map(|(_, v)| v))
        .collect();
    if !has_socs {
        pairs.push("SOCS=CAI".into());
    }
    Some(pairs.join("; "))
}

/// Builds the subtitle language selector prioritizing any explicit audio language before `ru,en`.
pub fn subtitle_langs_for_audio(audio: &str) -> String {
    let norm = normalize_audio_mode(Some(audio)).unwrap_or_else(|| AUDIO_ORIGINAL.to_string());
    if norm != AUDIO_ORIGINAL && norm != AUDIO_RU && norm != "en" {
        format!("{norm},ru,en")
    } else {
        "ru,en".to_string()
    }
}

/// Builds standalone best-effort yt-dlp args for downloading subtitles without aborting video jobs on HTTP 429.
pub fn get_ytdlp_subtitle_args(audio: &str) -> Vec<String> {
    vec![
        "--skip-download".into(),
        "--ignore-errors".into(),
        "--retries".into(),
        "1".into(),
        "--extractor-retries".into(),
        "1".into(),
        "--write-subs".into(),
        "--write-auto-subs".into(),
        "--sub-langs".into(),
        subtitle_langs_for_audio(audio),
        "--convert-subs".into(),
        "srt".into(),
    ]
}

pub fn normalize_proxy_setting(raw: Option<&str>) -> String {
    let val = raw.unwrap_or("auto").trim();
    if val.is_empty() || val.eq_ignore_ascii_case("auto") {
        return "auto".to_string();
    }
    if val.eq_ignore_ascii_case("direct") || val.eq_ignore_ascii_case("none") {
        return "direct".to_string();
    }
    val.to_string()
}

pub fn normalize_cookies_browser(raw: Option<&str>) -> String {
    let val = raw.unwrap_or("none").trim().to_ascii_lowercase();
    match val.as_str() {
        "chrome" | "firefox" | "edge" | "brave" | "opera" | "vivaldi" | "chromium" => val,
        _ => "none".to_string(),
    }
}

pub fn normalize_cookies_file(raw: Option<&str>) -> Option<String> {
    let val = raw.unwrap_or("").trim().trim_matches('"').trim_matches('\'');
    if val.is_empty() {
        None
    } else {
        Some(PathBuf::from(val).to_string_lossy().to_string())
    }
}

#[cfg(target_os = "windows")]
fn detect_windows_registry_proxy() -> Option<String> {
    use winreg::enums::HKEY_CURRENT_USER;
    use winreg::RegKey;

    let hkcu = RegKey::predef(HKEY_CURRENT_USER);
    let key = hkcu
        .open_subkey("Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings")
        .ok()?;
    let enabled: u32 = key.get_value("ProxyEnable").unwrap_or(0);
    if enabled == 0 {
        return None;
    }
    let server: String = key.get_value("ProxyServer").ok()?;
    let trimmed = server.trim();
    if trimmed.is_empty() {
        return None;
    }
    let chosen = if trimmed.contains('=') {
        let mut pick = None;
        for part in trimmed.split(';') {
            let mut kv = part.splitn(2, '=');
            let k = kv.next().unwrap_or("").trim().to_ascii_lowercase();
            let v = kv.next().unwrap_or("").trim();
            if v.is_empty() {
                continue;
            }
            if k == "https" || k == "http" {
                pick = Some(v.to_string());
                if k == "https" {
                    break;
                }
            } else if k == "socks" && pick.is_none() {
                pick = Some(format!("socks5://{v}"));
            }
        }
        pick?
    } else {
        trimmed.to_string()
    };
    if chosen.contains("://") {
        Some(chosen)
    } else {
        Some(format!("http://{chosen}"))
    }
}

#[cfg(not(target_os = "windows"))]
fn detect_windows_registry_proxy() -> Option<String> {
    None
}

/// Returns:
/// - `Some("")` when explicitly disabled (`direct`),
/// - `Some(url)` when an explicit or system proxy should be used,
/// - `None` when auto mode found no system proxy.
pub fn resolve_effective_proxy(proxy_setting: &str) -> Option<String> {
    let norm = normalize_proxy_setting(Some(proxy_setting));
    if norm == "direct" {
        return Some(String::new());
    }
    if norm != "auto" {
        if norm.contains("://") {
            return Some(norm);
        }
        return Some(format!("http://{norm}"));
    }
    for key in ["HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy", "ALL_PROXY"] {
        if let Ok(val) = std::env::var(key) {
            let trimmed = val.trim();
            if !trimmed.is_empty() {
                return Some(normalize_proxy_scheme(trimmed));
            }
        }
    }
    detect_windows_registry_proxy()
}

fn normalize_proxy_scheme(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.contains("://") {
        trimmed.to_string()
    } else {
        format!("http://{trimmed}")
    }
}

fn build_client_with_timeouts(proxy_setting: &str, total_timeout_secs: Option<u64>) -> Result<Client, String> {
    let mut builder = Client::builder()
        .user_agent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
        .connect_timeout(Duration::from_secs(10));
    if let Some(secs) = total_timeout_secs {
        builder = builder.timeout(Duration::from_secs(secs));
    }
    match resolve_effective_proxy(proxy_setting) {
        Some(p) if p.is_empty() => {
            builder = builder.no_proxy();
        }
        Some(p) => {
            let px = Proxy::all(&p).map_err(|e| format!("Некорректный прокси '{p}': {e}"))?;
            builder = builder.proxy(px).http1_only();
        }
        None => {}
    }
    builder.build().map_err(|e| format!("HTTP client error: {e}"))
}

pub fn build_http_client(proxy_setting: &str, timeout_secs: u64) -> Result<Client, String> {
    build_client_with_timeouts(proxy_setting, Some(timeout_secs))
}

pub fn build_streaming_http_client(proxy_setting: &str) -> Result<Client, String> {
    build_client_with_timeouts(proxy_setting, None)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MediaUrlKind {
    YouTube,
    YouTubeMusic,
    SoundCloud,
    Spotify,
    OtherHttp,
    Invalid,
}

pub fn classify_url(raw: &str) -> MediaUrlKind {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.chars().any(char::is_whitespace) {
        return MediaUrlKind::Invalid;
    }
    let parsed = match Url::parse(trimmed) {
        Ok(u) => u,
        Err(_) => return MediaUrlKind::Invalid,
    };
    let scheme = parsed.scheme().to_ascii_lowercase();
    if scheme != "http" && scheme != "https" {
        return MediaUrlKind::Invalid;
    }
    let host = parsed.host_str().unwrap_or("").to_ascii_lowercase();
    if host.is_empty() {
        return MediaUrlKind::Invalid;
    }
    if host == "music.youtube.com" {
        MediaUrlKind::YouTubeMusic
    } else if host == "youtu.be" || host.ends_with(".youtube.com") || host == "youtube.com" {
        MediaUrlKind::YouTube
    } else if host == "soundcloud.com" || host.ends_with(".soundcloud.com") || host == "snd.sc" {
        MediaUrlKind::SoundCloud
    } else if host == "spotify.com" || host.ends_with(".spotify.com") || host == "spotify.link" {
        MediaUrlKind::Spotify
    } else {
        MediaUrlKind::OtherHttp
    }
}

pub fn parse_multiple_urls(raw: &str) -> Vec<String> {
    let mut out = Vec::new();
    for token in raw.split(|c: char| c.is_whitespace() || c == ',' || c == ';') {
        let t = token.trim();
        if !t.is_empty() && !out.iter().any(|x| x == t) {
            out.push(t.to_string());
        }
    }
    out
}

pub fn validate_media_url(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("Введите ссылку на видео, трек или плейлист.".to_string());
    }
    match classify_url(trimmed) {
        MediaUrlKind::Invalid => Err("Укажите корректную http/https-ссылку без пробелов.".to_string()),
        _ => Ok(trimmed.to_string()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn url_classification_works() {
        assert_eq!(
            classify_url("https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
            MediaUrlKind::YouTube
        );
        assert_eq!(
            classify_url("https://music.youtube.com/watch?v=dQw4w9WgXcQ"),
            MediaUrlKind::YouTubeMusic
        );
        assert_eq!(
            classify_url("https://soundcloud.com/artist/track-name"),
            MediaUrlKind::SoundCloud
        );
        assert_eq!(
            classify_url("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"),
            MediaUrlKind::Spotify
        );
        assert_eq!(classify_url("ftp://example.com/a.mp4"), MediaUrlKind::Invalid);
    }

    #[test]
    fn preset_flags_include_sponsorblock_and_subs_only_on_video() {
        let vid = get_ytdlp_preset_args(QUALITY_1080P, AUDIO_ORIGINAL, true, true).unwrap();
        assert!(vid.contains(&"--write-subs".to_string()));
        assert!(vid.contains(&"--sponsorblock-remove".to_string()));

        let aud = get_ytdlp_preset_args(QUALITY_AUDIO_MP3, AUDIO_ORIGINAL, true, true).unwrap();
        assert!(!aud.contains(&"--write-subs".to_string()));
        assert!(!aud.contains(&"--sponsorblock-remove".to_string()));
        assert!(aud.contains(&"mp3".to_string()));
    }

    #[test]
    fn all_video_presets_use_valid_ytdlp_format_negation() {
        for q in VIDEO_QUALITIES {
            for audio in [AUDIO_ORIGINAL, AUDIO_RU] {
                let args = get_ytdlp_preset_args(q, audio, false, false).unwrap();
                let fmt_idx = args.iter().position(|a| a == "-f").unwrap();
                let spec = &args[fmt_idx + 1];
                assert!(!spec.contains("[!"), "invalid negation in {q}/{audio}: {spec}");
                if audio == AUDIO_ORIGINAL {
                    assert!(spec.contains("format_note!*=dub"), "missing valid dub filter in {q}: {spec}");
                }
            }
        }
    }

    #[test]
    fn subtitle_args_are_isolated_and_ignore_errors() {
        assert_eq!(subtitle_langs_for_audio("original"), "ru,en");
        assert_eq!(subtitle_langs_for_audio("ru"), "ru,en");
        assert_eq!(subtitle_langs_for_audio("es"), "es,ru,en");
        let sub_args = get_ytdlp_subtitle_args("es");
        assert!(sub_args.contains(&"--skip-download".to_string()));
        assert!(sub_args.contains(&"--ignore-errors".to_string()));
        assert!(sub_args.contains(&"es,ru,en".to_string()));
    }

    #[test]
    fn ext_presets_support_chapters_sponsorblock_and_cookies_parse() {
        let args = get_ytdlp_preset_args_ext(
            QUALITY_AUDIO_MP3,
            AUDIO_ORIGINAL,
            false,
            true,
            "music_offtopic",
            true,
            true,
        )
        .unwrap();
        assert!(args.contains(&"--sponsorblock-remove".to_string()));
        assert!(args.contains(&"music_offtopic".to_string()));
        assert!(args.contains(&"--embed-chapters".to_string()));
        assert!(args.contains(&"--split-chapters".to_string()));

        let tmp = std::env::temp_dir().join(format!("ytdl_ck_{}.txt", uuid::Uuid::new_v4()));
        std::fs::write(
            &tmp,
            "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\tabc123\n#HttpOnly_.google.com\tTRUE\t/\tTRUE\t0\tHSID\thsid99\naccounts.google.com\tFALSE\t/\tTRUE\t0\tLEAK\tno\n.youtube.com\tTRUE\t/\tTRUE\t0\t__Host-BAD\tbadhost\n.notyoutube.com\tTRUE\t/\tFALSE\t0\tSPOOF\tbad\n.example.com\tTRUE\t/\tFALSE\t0\tFOO\tbar\n",
        )
        .unwrap();
        let hdr = parse_netscape_cookies_header(tmp.to_str()).unwrap();
        assert!(hdr.contains("SAPISID=abc123"));
        assert!(hdr.contains("HSID=hsid99"));
        assert!(hdr.contains("SOCS=CAI"));
        assert!(!hdr.contains("LEAK=no"));
        assert!(!hdr.contains("__Host-BAD=badhost"));
        assert!(!hdr.contains("FOO=bar"));
        assert!(!hdr.contains("SPOOF=bad"));
        let _ = std::fs::remove_file(&tmp);
    }

    #[test]
    fn http_client_supports_socks5_and_rejects_malformed_proxy() {
        assert!(
            build_http_client("socks5://127.0.0.1:1080", 5).is_ok(),
            "SOCKS5 proxy must be accepted by reqwest with socks feature"
        );
        assert!(
            build_http_client("http://127.0.0.1:notaport", 5).is_err(),
            "Malformed proxy URL must return error instead of falling back to direct"
        );
    }

    #[test]
    fn normalize_proxy_scheme_prepends_http_when_missing() {
        assert_eq!(normalize_proxy_scheme("127.0.0.1:7890"), "http://127.0.0.1:7890");
        assert_eq!(
            normalize_proxy_scheme("socks5://127.0.0.1:1080"),
            "socks5://127.0.0.1:1080"
        );
    }

    #[test]
    fn security_cookies_priority_sponsorblock_and_host_spoofing() {
        assert_eq!(classify_url("https://evilspotify.com/track/1"), MediaUrlKind::OtherHttp);
        assert_eq!(classify_url("https://notsoundcloud.com/a/b"), MediaUrlKind::OtherHttp);
        assert_eq!(classify_url("https://open.spotify.com/track/1"), MediaUrlKind::Spotify);
        assert_eq!(normalize_sponsorblock_categories("mark:"), "mark:sponsor");
        assert_eq!(normalize_sponsorblock_categories("sponsor, outro"), "sponsor,outro");
        let all_audio = get_ytdlp_preset_args_ext(QUALITY_AUDIO_MP3, AUDIO_ORIGINAL, false, true, "all", false, false).unwrap();
        assert!(all_audio.contains(&"music_offtopic".to_string()) || all_audio.iter().any(|a| a.contains("music_offtopic")));

        let tmp = std::env::temp_dir().join(format!("ytdl_ck_prio_{}.txt", uuid::Uuid::new_v4()));
        std::fs::write(
            &tmp,
            "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\tyt_ok\n.google.com\tTRUE\t/\tTRUE\t0\tSAPISID\tgoogle_bad\n.google.com\tTRUE\t/\tTRUE\t0\tLSID\tblocked_lsid\n.google.com\tTRUE\t/\tTRUE\t0\t__Host-GAPS\tblocked_gaps\n",
        ).unwrap();
        let hdr = parse_netscape_cookies_header(tmp.to_str()).unwrap();
        assert!(hdr.contains("SAPISID=yt_ok"));
        assert!(!hdr.contains("google_bad"));
        assert!(!hdr.contains("LSID="));
        assert!(!hdr.contains("__Host-GAPS="));
        let _ = std::fs::remove_file(&tmp);
    }
}

#[test]
fn original_and_codec_modes_have_strict_filters() {
    let source = get_ytdlp_preset_args("audio_source", "original", false, false).unwrap();
    assert!(source.windows(2).any(|p| p == ["--audio-format", "best"]));
    let args = get_ytdlp_preset_args("av1_60", "original", false, false).unwrap();
    assert!(args[1].contains("[vcodec^=av01][fps>=48][fps<=60]"));
    assert!(!args[1].ends_with("/b"));
    let m=crate::downloader::parse_metadata_json(
        r#"{"duration":100,"formats":[{"vcodec":"vp9","height":1080,"fps":59.94,"tbr":3840,"acodec":"none"},{"vcodec":"none","acodec":"opus","abr":160}]}"#,
        "https://youtu.be/01234567890"
    ).unwrap();
    assert!(m.video_format_notes["vp9_60"].contains("≈50 МБ"));
    assert!(!m.video_format_notes.contains_key("av1_60"));
    assert!(m.music_format_notes["audio_source"].contains("≈2 МБ"));
}
