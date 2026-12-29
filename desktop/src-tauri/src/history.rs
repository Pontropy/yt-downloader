use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use url::Url;

pub const MAX_HISTORY_ENTRIES: usize = 2000;

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct DownloadHistoryEntry {
    pub id: String,
    pub media_key: String,
    pub url: String,
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub album: String,
    #[serde(default)]
    pub section: String, // "video" | "music"
    #[serde(default)]
    pub quality: String,
    #[serde(default)]
    pub audio: String,
    #[serde(default)]
    pub file_path: String,
    #[serde(default)]
    pub file_size_bytes: u64,
    #[serde(default)]
    pub downloaded_epoch: u64,
    #[serde(default)]
    pub downloaded_label: String,
}

pub fn default_history_path() -> PathBuf {
    #[cfg(test)]
    {
        return std::env::temp_dir()
            .join(format!("ytdl_test_history_{}", std::process::id()))
            .join("download_history.json");
    }
    #[cfg(not(test))]
    {
        let home = dirs::home_dir().unwrap_or_else(|| PathBuf::from("."));
        home.join(".config").join("yt-tui").join("download_history.json")
    }
}

fn is_valid_yt_id(raw: &str) -> bool {
    raw.len() == 11
        && raw
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
}

/// Extracts a stable, cross-URL canonical key so tracking params or switching between
/// youtube.com and music.youtube.com map to the same underlying media item.
pub fn extract_canonical_media_key(url: &str, title: Option<&str>, artist: Option<&str>) -> String {
    let trimmed = url.trim();
    if trimmed.starts_with("spotify-match://") {
        let t = title.unwrap_or("").trim().to_lowercase();
        let a = artist.unwrap_or("").trim().to_lowercase();
        if !t.is_empty() {
            return format!("match:{a}|{t}");
        }
    }

    if let Ok(parsed) = Url::parse(trimmed) {
        let host = parsed.host_str().unwrap_or("").to_ascii_lowercase();
        let path_segs: Vec<&str> = parsed
            .path_segments()
            .map(|s| s.filter(|p| !p.is_empty()).collect())
            .unwrap_or_default();

        if host == "youtu.be" {
            if let Some(id) = path_segs.first().copied().filter(|s| is_valid_yt_id(s)) {
                return format!("yt:{id}");
            }
        }

        if host == "music.youtube.com" || host == "youtube.com" || host.ends_with(".youtube.com") {
            for (k, v) in parsed.query_pairs() {
                if k == "v" && is_valid_yt_id(v.as_ref()) {
                    return format!("yt:{v}");
                }
            }
            if path_segs.len() >= 2 && matches!(path_segs[0], "shorts" | "live" | "embed" | "v") {
                if is_valid_yt_id(path_segs[1]) {
                    return format!("yt:{}", path_segs[1]);
                }
            }
        }

        if (host == "spotify.com" || host.ends_with(".spotify.com")) && path_segs.len() >= 2 {
            // Skip optional intl-xx locale prefix and /embed prefix (e.g. /intl-ru/embed/track/<id>).
            let mut idx = 0usize;
            while idx < path_segs.len()
                && (path_segs[idx].starts_with("intl-") || path_segs[idx].eq_ignore_ascii_case("embed"))
            {
                idx += 1;
            }
            if idx + 1 < path_segs.len() {
                return format!("sp:{}:{}", path_segs[idx], path_segs[idx + 1]);
            }
        }

        if (host == "soundcloud.com" || host.ends_with(".soundcloud.com")) && !path_segs.is_empty() {
            return format!("sc:{}", path_segs.join("/").to_lowercase());
        }

        let clean_query: Vec<String> = parsed
            .query_pairs()
            .filter(|(k, _)| {
                !matches!(
                    k.as_ref(),
                    "si" | "pp" | "feature" | "utm_source" | "utm_medium" | "utm_campaign"
                )
            })
            .map(|(k, v)| format!("{k}={v}"))
            .collect();
        let base = format!("{}://{}{}", parsed.scheme(), host, parsed.path());
        if clean_query.is_empty() {
            return format!("url:{base}");
        }
        return format!("url:{base}?{}", clean_query.join("&"));
    }

    format!("raw:{}", trimmed.to_ascii_lowercase())
}

/// Normalizes quality identifiers for history variant matching.
pub fn normalize_history_quality(raw: &str) -> String {
    raw.trim().to_ascii_lowercase()
}

/// Normalizes audio language/track codes, mapping legacy empty values to `original`.
pub fn normalize_history_audio(raw: &str) -> String {
    let cleaned = raw.trim().to_ascii_lowercase();
    if cleaned.is_empty() || cleaned == "orig" {
        crate::presets::AUDIO_ORIGINAL.to_string()
    } else {
        cleaned
    }
}

/// Returns true if an existing history entry represents the same quality and audio format variant.
pub fn same_history_variant(entry: &DownloadHistoryEntry, quality: &str, audio: &str) -> bool {
    normalize_history_quality(&entry.quality) == normalize_history_quality(quality)
        && normalize_history_audio(&entry.audio) == normalize_history_audio(audio)
}

pub fn find_existing_duplicate<'a>(
    history: &'a [DownloadHistoryEntry],
    media_key: &str,
    section: &str,
    quality: &str,
    audio: &str,
) -> Option<&'a DownloadHistoryEntry> {
    if media_key.is_empty() {
        return None;
    }
    history.iter().find(|entry| {
        entry.media_key == media_key
            && entry.section == section
            && same_history_variant(entry, quality, audio)
            && !entry.file_path.trim().is_empty()
            && Path::new(&entry.file_path).is_file()
    })
}

pub fn record_completed_download(
    history: &mut Vec<DownloadHistoryEntry>,
    url: &str,
    title: &str,
    artist: &str,
    album: &str,
    section: &str,
    quality: &str,
    audio: &str,
    file_path: &Path,
) -> DownloadHistoryEntry {
    let media_key = extract_canonical_media_key(url, Some(title), Some(artist));
    let norm_audio = normalize_history_audio(audio);
    let file_size_bytes = fs::metadata(file_path).map(|m| m.len()).unwrap_or(0);
    let now_epoch = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let now_label = chrono::Local::now().format("%d.%m %H:%M").to_string();

    let entry = DownloadHistoryEntry {
        id: format!("hist_{}", &uuid::Uuid::new_v4().to_string()[..12]),
        media_key: media_key.clone(),
        url: url.to_string(),
        title: title.trim().to_string(),
        artist: artist.trim().to_string(),
        album: album.trim().to_string(),
        section: section.to_string(),
        quality: quality.to_string(),
        audio: norm_audio,
        file_path: file_path.to_string_lossy().to_string(),
        file_size_bytes,
        downloaded_epoch: now_epoch,
        downloaded_label: now_label,
    };

    // Replace only the matching (media_key, section, quality, audio) variant while keeping other qualities intact
    history.retain(|old| {
        !(old.media_key == media_key
            && old.section == section
            && same_history_variant(old, quality, audio))
    });
    history.insert(0, entry.clone());
    if history.len() > MAX_HISTORY_ENTRIES {
        history.truncate(MAX_HISTORY_ENTRIES);
    }
    entry
}

pub fn is_allowed_history_url(raw: &str) -> bool {
    let trimmed = raw.trim();
    trimmed.starts_with("http://")
        || trimmed.starts_with("https://")
        || trimmed.starts_with("spotify-match://")
}

pub fn merge_history_entries(existing: &mut Vec<DownloadHistoryEntry>, incoming: &[DownloadHistoryEntry]) -> usize {
    let mut added = 0usize;
    for inc in incoming {
        let already = existing.iter().any(|e| {
            e.media_key == inc.media_key
                && e.section == inc.section
                && same_history_variant(e, &inc.quality, &inc.audio)
        });
        if !already && !inc.media_key.is_empty() && is_allowed_history_url(&inc.url) {
            existing.push(inc.clone());
            added += 1;
        }
    }
    existing.sort_by(|a, b| b.downloaded_epoch.cmp(&a.downloaded_epoch));
    if existing.len() > MAX_HISTORY_ENTRIES {
        existing.truncate(MAX_HISTORY_ENTRIES);
    }
    added
}

pub fn load_history(path_override: Option<&Path>) -> Vec<DownloadHistoryEntry> {
    let path = path_override
        .map(PathBuf::from)
        .unwrap_or_else(default_history_path);
    let Ok(raw) = fs::read_to_string(&path) else {
        return Vec::new();
    };
    let mut list: Vec<DownloadHistoryEntry> = serde_json::from_str(&raw).unwrap_or_default();
    list.sort_by(|a, b| b.downloaded_epoch.cmp(&a.downloaded_epoch));
    list.truncate(MAX_HISTORY_ENTRIES);
    list
}

pub fn save_history(history: &[DownloadHistoryEntry], path_override: Option<&Path>) -> Result<PathBuf, String> {
    let path = path_override
        .map(PathBuf::from)
        .unwrap_or_else(default_history_path);
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Не удалось создать папку истории: {e}"))?;
    }
    let trimmed = if history.len() > MAX_HISTORY_ENTRIES {
        &history[..MAX_HISTORY_ENTRIES]
    } else {
        history
    };
    let json = serde_json::to_string_pretty(trimmed).map_err(|e| e.to_string())?;
    let tmp = path.with_extension(format!(
        "json.{}.{}.tmp",
        std::process::id(),
        uuid::Uuid::new_v4().simple()
    ));
    if let Err(e) = fs::write(&tmp, format!("{json}\n")) {
        let _ = fs::remove_file(&tmp);
        return Err(format!("Ошибка записи истории: {e}"));
    }
    if let Err(e) = fs::rename(&tmp, &path) {
        let _ = fs::remove_file(&tmp);
        return Err(format!("Ошибка сохранения истории: {e}"));
    }
    Ok(path)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn canonical_media_keys_normalize_platforms_and_tracking_params() {
        assert_eq!(
            extract_canonical_media_key("https://www.youtube.com/watch?v=dQw4w9WgXcQ&pp=ygUQ", None, None),
            "yt:dQw4w9WgXcQ"
        );
        assert_eq!(
            extract_canonical_media_key("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RD123", None, None),
            "yt:dQw4w9WgXcQ"
        );
        assert_eq!(
            extract_canonical_media_key("https://youtu.be/dQw4w9WgXcQ?si=abc", None, None),
            "yt:dQw4w9WgXcQ"
        );
        assert_eq!(
            extract_canonical_media_key("https://www.youtube.com/shorts/dQw4w9WgXcQ", None, None),
            "yt:dQw4w9WgXcQ"
        );
        assert_eq!(
            extract_canonical_media_key("https://open.spotify.com/intl-ru/track/4cOdK2wGLETKBW3PvgPWqT?si=1", None, None),
            "sp:track:4cOdK2wGLETKBW3PvgPWqT"
        );
        assert_eq!(
            extract_canonical_media_key("https://soundcloud.com/Artist/Track-One?in=set", None, None),
            "sc:artist/track-one"
        );
    }

    #[test]
    fn duplicate_check_respects_section_and_file_existence() {
        let dir = std::env::temp_dir().join(format!("ytdl_hist_test_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        let saved = dir.join("song.mp3");
        fs::write(&saved, b"audio").unwrap();

        let mut hist = Vec::new();
        record_completed_download(
            &mut hist,
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            "Never Gonna Give You Up",
            "Rick Astley",
            "",
            "music",
            "audio_mp3",
            "original",
            &saved,
        );

        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "music", "audio_mp3", "original").is_some());
        // Different format/quality in the same section is NOT blocked
        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "music", "audio_flac", "original").is_none());
        // Same video in "video" section is NOT blocked by music download
        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "video", "audio_mp3", "original").is_none());

        // Removing the local file allows clean re-download
        fs::remove_file(&saved).unwrap();
        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "music", "audio_mp3", "original").is_none());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn duplicate_check_and_history_preserve_multiple_qualities_per_video() {
        let dir = std::env::temp_dir().join(format!("ytdl_hist_qual_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        let file_720 = dir.join("clip_720p.mp4");
        let file_1080 = dir.join("clip_1080p.mp4");
        fs::write(&file_720, b"720bytes").unwrap();
        fs::write(&file_1080, b"1080bytes").unwrap();

        let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
        let mut hist = Vec::new();
        record_completed_download(&mut hist, url, "Clip", "Author", "", "video", "720p", "original", &file_720);
        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "video", "1080p", "original").is_none());

        record_completed_download(&mut hist, url, "Clip", "Author", "", "video", "1080p", "original", &file_1080);
        assert_eq!(hist.len(), 2, "both 720p and 1080p history records must remain");
        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "video", "720p", "original").is_some());
        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "video", "1080p", "original").is_some());
        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "video", "1080p", "ru").is_none());

        // Legacy JSON without audio field deserializes and matches original variant
        let legacy_json = r#"[{"id":"h_old","media_key":"yt:dQw4w9WgXcQ","url":"https://youtu.be/dQw4w9WgXcQ","title":"Clip","section":"video","quality":"720p","file_path":""}]"#;
        let legacy_entries: Vec<DownloadHistoryEntry> = serde_json::from_str(legacy_json).unwrap();
        assert_eq!(legacy_entries.len(), 1);
        assert!(same_history_variant(&legacy_entries[0], "720p", "original"));

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn save_and_reload_history_roundtrip() {
        let dir = std::env::temp_dir().join(format!("ytdl_hist_rt_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        let file = dir.join("video.mp4");
        fs::write(&file, b"mp4bytes").unwrap();
        let hpath = dir.join("download_history.json");

        let mut hist = Vec::new();
        record_completed_download(
            &mut hist,
            "https://youtu.be/dQw4w9WgXcQ",
            "Clip",
            "Author",
            "",
            "video",
            "1080p",
            "original",
            &file,
        );
        save_history(&hist, Some(&hpath)).unwrap();

        let loaded = load_history(Some(&hpath));
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].media_key, "yt:dQw4w9WgXcQ");
        assert_eq!(loaded[0].file_size_bytes, 8);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn merge_history_entries_rejects_disallowed_schemes() {
        let mut hist = Vec::new();
        let incoming = vec![
            DownloadHistoryEntry {
                id: "bad_file".into(),
                media_key: "file:secret".into(),
                url: "file:///C:/Windows/win.ini".into(),
                title: "Bad".into(),
                section: "video".into(),
                quality: "720p".into(),
                ..Default::default()
            },
            DownloadHistoryEntry {
                id: "bad_js".into(),
                media_key: "js:1".into(),
                url: "javascript:alert(1)".into(),
                title: "BadJs".into(),
                section: "video".into(),
                quality: "720p".into(),
                ..Default::default()
            },
            DownloadHistoryEntry {
                id: "good_http".into(),
                media_key: "yt:dQw4w9WgXcQ".into(),
                url: "https://www.youtube.com/watch?v=dQw4w9WgXcQ".into(),
                title: "Good".into(),
                section: "video".into(),
                quality: "720p".into(),
                ..Default::default()
            },
            DownloadHistoryEntry {
                id: "good_sp".into(),
                media_key: "sp:track:1".into(),
                url: "spotify-match://Artist%20-%20Track".into(),
                title: "Match".into(),
                section: "music".into(),
                quality: "audio_mp3".into(),
                ..Default::default()
            },
        ];
        let added = merge_history_entries(&mut hist, &incoming);
        assert_eq!(added, 2);
        assert!(hist.iter().all(|h| is_allowed_history_url(&h.url)));
    }

    #[test]
    fn canonical_key_handles_embed_spotify_cyrillic_and_rejects_spoofed_hosts() {
        let a = extract_canonical_media_key("https://open.spotify.com/embed/track/AAA", None, None);
        let b = extract_canonical_media_key("https://open.spotify.com/embed/track/BBB", None, None);
        assert_eq!(a, "sp:track:AAA");
        assert_eq!(b, "sp:track:BBB");
        assert_ne!(a, b);
        assert_eq!(
            extract_canonical_media_key("spotify-match://x", Some("Группа крови"), Some("КИНО")),
            extract_canonical_media_key("spotify-match://x", Some("Группа Крови"), Some("Кино"))
        );
        assert_ne!(
            extract_canonical_media_key("https://evilspotify.com/track/1", None, None),
            "sp:track:1"
        );
    }
}
