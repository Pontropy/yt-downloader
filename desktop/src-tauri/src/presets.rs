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

pub const VIDEO_QUALITIES: &[&str] = &[
    QUALITY_360P,
    QUALITY_640X480,
    QUALITY_720P,
    QUALITY_1080P,
    QUALITY_1440P,
    QUALITY_2160P,
    QUALITY_MAX,
];

pub const MUSIC_QUALITIES: &[&str] = &[
    QUALITY_AUDIO_MP3,
    QUALITY_AUDIO_FLAC,
    QUALITY_AUDIO_M4A,
    QUALITY_AUDIO_OPUS,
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
        _ => "Формат",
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
        other => return Err(format!("Unsupported quality preset: {other}")),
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
                return Some(trimmed.to_string());
            }
        }
    }
    detect_windows_registry_proxy()
}

pub fn build_http_client(proxy_setting: &str, timeout_secs: u64) -> Result<Client, String> {
    let mut builder = Client::builder()
        .user_agent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
        .timeout(Duration::from_secs(timeout_secs));
    match resolve_effective_proxy(proxy_setting) {
        Some(p) if p.is_empty() => {
            builder = builder.no_proxy();
        }
        Some(p) => {
            if let Ok(px) = Proxy::all(&p) {
                builder = builder.proxy(px);
            }
        }
        None => {}
    }
    builder.build().map_err(|e| format!("HTTP client error: {e}"))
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
    } else if host.ends_with("soundcloud.com") || host == "snd.sc" {
        MediaUrlKind::SoundCloud
    } else if host.ends_with("spotify.com") || host == "spotify.link" {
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
}
