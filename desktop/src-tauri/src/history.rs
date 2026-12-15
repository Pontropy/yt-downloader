use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use url::Url;

pub const MAX_HISTORY_ENTRIES: usize = 2000;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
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
    pub file_path: String,
    #[serde(default)]
    pub file_size_bytes: u64,
    #[serde(default)]
    pub downloaded_epoch: u64,
    #[serde(default)]
    pub downloaded_label: String,
}

pub fn default_history_path() -> PathBuf {
    let home = dirs::home_dir().unwrap_or_else(|| PathBuf::from("."));
    home.join(".config").join("yt-tui").join("download_history.json")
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
        let t = title.unwrap_or("").trim().to_ascii_lowercase();
        let a = artist.unwrap_or("").trim().to_ascii_lowercase();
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

        if host.ends_with("spotify.com") && path_segs.len() >= 2 {
            // Skip optional intl-xx locale prefix such as /intl-ru/track/...
            let idx = if path_segs[0].starts_with("intl-") && path_segs.len() >= 3 {
                1
            } else {
                0
            };
            if idx + 1 < path_segs.len() {
                return format!("sp:{}:{}", path_segs[idx], path_segs[idx + 1]);
            }
        }

        if host.ends_with("soundcloud.com") && !path_segs.is_empty() {
            return format!("sc:{}", path_segs.join("/").to_ascii_lowercase());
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

pub fn find_existing_duplicate<'a>(
    history: &'a [DownloadHistoryEntry],
    media_key: &str,
    section: &str,
) -> Option<&'a DownloadHistoryEntry> {
    if media_key.is_empty() {
        return None;
    }
    history.iter().find(|entry| {
        entry.media_key == media_key
            && entry.section == section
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
    file_path: &Path,
) -> DownloadHistoryEntry {
    let media_key = extract_canonical_media_key(url, Some(title), Some(artist));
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
        file_path: file_path.to_string_lossy().to_string(),
        file_size_bytes,
        downloaded_epoch: now_epoch,
        downloaded_label: now_label,
    };

    // Keep the freshest completed record per (media_key, section) while preserving distinct formats/tracks
    history.retain(|old| !(old.media_key == media_key && old.section == section));
    history.insert(0, entry.clone());
    if history.len() > MAX_HISTORY_ENTRIES {
        history.truncate(MAX_HISTORY_ENTRIES);
    }
    entry
}

pub fn merge_history_entries(existing: &mut Vec<DownloadHistoryEntry>, incoming: &[DownloadHistoryEntry]) -> usize {
    let mut added = 0usize;
    for inc in incoming {
        let already = existing
            .iter()
            .any(|e| e.media_key == inc.media_key && e.section == inc.section);
        if !already && !inc.media_key.is_empty() && !inc.url.is_empty() {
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
            &saved,
        );

        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "music").is_some());
        // Same video in "video" section is NOT blocked by music download
        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "video").is_none());

        // Removing the local file allows clean re-download
        fs::remove_file(&saved).unwrap();
        assert!(find_existing_duplicate(&hist, "yt:dQw4w9WgXcQ", "music").is_none());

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
            &file,
        );
        save_history(&hist, Some(&hpath)).unwrap();

        let loaded = load_history(Some(&hpath));
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].media_key, "yt:dQw4w9WgXcQ");
        assert_eq!(loaded[0].file_size_bytes, 8);

        let _ = fs::remove_dir_all(&dir);
    }
}
