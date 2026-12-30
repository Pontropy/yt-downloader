use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

use crate::presets::build_http_client;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct LyricLine {
    pub time_ms: u64,
    pub text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LyricsResponse {
    pub source: String,
    pub synced: bool,
    pub lines: Vec<LyricLine>,
    pub plain_text: String,
    pub raw_lrc: Option<String>,
    pub lrc_path: Option<String>,
    pub saved_to_file: bool,
    pub track_name: String,
    pub artist_name: String,
}

#[derive(Debug, Deserialize)]
struct LrcLibRecord {
    #[serde(rename = "trackName", default)]
    track_name: Option<String>,
    #[serde(rename = "artistName", default)]
    artist_name: Option<String>,
    #[serde(default)]
    duration: Option<f64>,
    #[serde(rename = "plainLyrics", default)]
    plain_lyrics: Option<String>,
    #[serde(rename = "syncedLyrics", default)]
    synced_lyrics: Option<String>,
}

pub const AUDIO_EXTS: &[&str] = &["mp3", "flac", "m4a", "opus", "ogg", "wav", "aac"];

pub fn file_identity(path: &Path) -> Option<String> {
    #[cfg(windows)]
    {
        use std::os::windows::io::AsRawHandle;
        use windows_sys::Win32::Storage::FileSystem::{GetFileInformationByHandle, BY_HANDLE_FILE_INFORMATION};
        let file = fs::File::open(path).ok()?;
        let mut info = BY_HANDLE_FILE_INFORMATION::default();
        // The owned handle and the output buffer remain valid throughout this call.
        if unsafe { GetFileInformationByHandle(file.as_raw_handle(), &mut info) } == 0 { return None; }
        Some(format!("{:x}:{:08x}{:08x}:{:08x}{:08x}", info.dwVolumeSerialNumber,
            info.nFileIndexHigh, info.nFileIndexLow, info.ftCreationTime.dwHighDateTime,
            info.ftCreationTime.dwLowDateTime))
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        let m = path.metadata().ok()?;
        Some(format!("{}:{}", m.dev(), m.ino()))
    }
}

pub fn check_identity(path: &Path, expected: Option<&str>) -> Result<(), String> {
    let live = file_identity(path);
    if expected.is_none() || live.as_deref() != expected {
        return Err("Файл изменился или перемещён. Обновите медиатеку.".into());
    }
    Ok(())
}

pub fn free_audio_stem(path: &Path) -> bool {
    !path.exists() && !path.with_extension("lrc").exists() && !qualified_lrc(path).exists()
        && !AUDIO_EXTS.iter().any(|ext| path.with_extension(ext).exists())
}

fn qualified_lrc(path: &Path) -> PathBuf {
    let mut name = path.as_os_str().to_owned();
    name.push(".lrc");
    PathBuf::from(name)
}

pub fn has_conflicting_audio_sibling(audio_path: &Path) -> bool {
    let ext = audio_path.extension().and_then(|e| e.to_str()).unwrap_or("");
    if AUDIO_EXTS.iter().any(|other|
        !ext.eq_ignore_ascii_case(other) && audio_path.with_extension(other).exists()) {
        return true;
    }
    let Some(parent) = audio_path.parent() else { return false };
    let Some(stem) = audio_path.file_stem().and_then(|s| s.to_str()) else { return false };
    let Ok(rd) = fs::read_dir(parent) else { return false };
    for entry in rd.filter_map(Result::ok) {
        let p = entry.path();
        if !p.is_file() {
            continue;
        }
        let Some(pe) = p.extension().and_then(|e| e.to_str()) else { continue };
        let Some(ps) = p.file_stem().and_then(|s| s.to_str()) else { continue };
        if AUDIO_EXTS.iter().any(|a| pe.eq_ignore_ascii_case(a))
            && ps.eq_ignore_ascii_case(stem)
            && !pe.eq_ignore_ascii_case(ext)
        {
            return true;
        }
    }
    false
}

pub fn lrc_sidecar_path(audio_path: &Path) -> PathBuf {
    let qualified = qualified_lrc(audio_path);
    if qualified.exists() || has_conflicting_audio_sibling(audio_path) {
        qualified
    } else {
        audio_path.with_extension("lrc")
    }
}

/// Resolves the sidecar `.lrc` owned by `audio_path` BEFORE any move/delete begins.
/// On ambiguous plain `.lrc` alongside conflicting audio extensions (e.g. Intro.mp3 + Intro.flac),
/// returns `None` so the shared `.lrc` is never handed to the second track after the first disappears.
pub fn pinned_lrc_for_move(audio_path: &Path) -> Option<PathBuf> {
    let qualified = qualified_lrc(audio_path);
    if qualified.is_file() {
        return Some(qualified);
    }
    if has_conflicting_audio_sibling(audio_path) {
        return None;
    }
    let plain = audio_path.with_extension("lrc");
    plain.is_file().then_some(plain)
}

pub fn parse_lrc(raw: &str) -> Vec<LyricLine> {
    static TAG_RE: OnceLock<Regex> = OnceLock::new();
    static OFFSET_RE: OnceLock<Regex> = OnceLock::new();
    let tag_re = TAG_RE.get_or_init(|| Regex::new(r"\[([0-9]{1,3}):([0-9]{2})(?:[.:]([0-9]{1,3}))?\]").unwrap());
    let offset_re = OFFSET_RE.get_or_init(|| Regex::new(r"(?i)^\[offset:\s*([+-]?[0-9]+)\s*\]$").unwrap());

    let mut offset_ms: i64 = 0;
    let mut parsed: Vec<(i64, String)> = Vec::new();

    for raw_line in raw.lines() {
        let line = raw_line.trim().trim_start_matches('\u{feff}');
        if line.is_empty() {
            continue;
        }
        if let Some(cap) = offset_re.captures(line) {
            offset_ms = cap[1].parse::<i64>().unwrap_or(0);
            continue;
        }
        let matches: Vec<_> = tag_re.captures_iter(line).collect();
        if matches.is_empty() {
            continue;
        }
        let text = tag_re.replace_all(line, "").trim().to_string();
        for cap in matches {
            let mins = cap[1].parse::<i64>().unwrap_or(0);
            let secs = cap[2].parse::<i64>().unwrap_or(0);
            let frac_raw = cap.get(3).map(|m| m.as_str()).unwrap_or("0");
            let frac_chars = frac_raw.chars().count();
            let ms_part = match frac_chars {
                0 => 0,
                1 => frac_raw.parse::<i64>().unwrap_or(0) * 100,
                2 => frac_raw.parse::<i64>().unwrap_or(0) * 10,
                _ => frac_raw.chars().take(3).collect::<String>().parse::<i64>().unwrap_or(0),
            };
            let base_t = mins * 60_000 + secs * 1_000 + ms_part;
            parsed.push((base_t, text.clone()));
        }
    }

    let mut out: Vec<LyricLine> = parsed
        .into_iter()
        .map(|(base_t, text)| LyricLine {
            time_ms: (base_t - offset_ms).max(0) as u64,
            text,
        })
        .collect();
    out.sort_by_key(|l| l.time_ms);
    out
}

pub fn build_plain_lines(plain: &str) -> Vec<LyricLine> {
    plain
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty())
        .map(|l| LyricLine {
            time_ms: 0,
            text: l.to_string(),
        })
        .collect()
}

pub fn normalize_track_query(raw_title: &str, raw_artist: &str) -> (String, String) {
    static BRACKET_RE: OnceLock<Regex> = OnceLock::new();
    static FEAT_RE: OnceLock<Regex> = OnceLock::new();
    let bracket_re = BRACKET_RE.get_or_init(|| {
        Regex::new(r"(?i)\s*[\(\[](?:official\s*(?:music\s*)?(?:video|audio|lyric\s*video|visualizer)|lyrics?|audio|hd|4k|explicit|remastered(?:\s+\d{4})?|clip|клип|премьера)[^\)\]]*[\)\]]").unwrap()
    });
    let feat_re = FEAT_RE.get_or_init(|| {
        Regex::new(r"(?i)\s*(?:[\(\[]\s*(?:feat|ft)\.?\s+[^\)\]]*[\)\]]|\b(?:feat|ft)\.?\s+[^\-]+$)").unwrap()
    });

    let mut title = bracket_re.replace_all(raw_title.trim(), "").trim().to_string();
    title = feat_re.replace_all(&title, "").trim().to_string();

    let mut artist = raw_artist.trim().to_string();
    if artist.eq_ignore_ascii_case("Локальная медиатека")
        || artist.eq_ignore_ascii_case("YouTube Music")
        || artist.eq_ignore_ascii_case("SoundCloud")
        || artist.eq_ignore_ascii_case("Spotify")
    {
        artist.clear();
    }
    if let Some(stripped) = artist.strip_suffix(" - Topic") {
        artist = stripped.trim().to_string();
    }
    if let Some(stripped) = artist.strip_suffix("VEVO") {
        if !stripped.trim().is_empty() {
            artist = stripped.trim().to_string();
        }
    }

    if artist.is_empty() {
        if let Some((left, right)) = title.split_once(" - ") {
            if !left.trim().is_empty() && !right.trim().is_empty() {
                artist = left.trim().to_string();
                title = right.trim().to_string();
            }
        }
    }

    (title, artist)
}

fn token_set(s: &str) -> HashSet<String> {
    let lower = s.to_lowercase();
    let multi: HashSet<String> = lower
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| w.chars().count() >= 2)
        .map(str::to_string)
        .collect();
    if !multi.is_empty() {
        return multi;
    }
    lower
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .map(str::to_string)
        .collect()
}

fn score_lrclib_candidate(rec: &LrcLibRecord, target_title: &str, target_artist: &str, dur_sec: u64) -> i64 {
    let has_synced = rec.synced_lyrics.as_deref().map(|s| !s.trim().is_empty()).unwrap_or(false);
    let has_plain = rec.plain_lyrics.as_deref().map(|s| !s.trim().is_empty()).unwrap_or(false);
    if !has_synced && !has_plain {
        return -10_000;
    }

    let mut score: i64 = if has_synced { 60 } else { 15 };
    let r_title = rec.track_name.as_deref().unwrap_or("");
    let r_artist = rec.artist_name.as_deref().unwrap_or("");

    let t_want = token_set(target_title);
    let t_have = token_set(r_title);
    if !t_want.is_empty() {
        let overlap = t_want.intersection(&t_have).count();
        if overlap == 0 {
            return -10_000;
        }
        score += ((overlap as i64 * 45) / (t_want.len() as i64)).min(45);
    }

    let a_want = token_set(target_artist);
    let a_have = token_set(r_artist);
    if !a_want.is_empty() && !a_have.is_empty() {
        let overlap = a_want.intersection(&a_have).count();
        if overlap == 0 {
            score -= 35;
        } else {
            score += 30;
        }
    }

    if dur_sec > 0 {
        if let Some(rd) = rec.duration {
            let diff = (rd - dur_sec as f64).abs();
            if diff <= 3.0 {
                score += 25;
            } else if diff <= 10.0 {
                score += 10;
            } else if diff > 25.0 {
                score -= 35;
            }
        }
    }
    score
}

pub fn read_local_lrc(audio_path: &Path) -> Option<LyricsResponse> {
    let lrc_path = lrc_sidecar_path(audio_path);
    if !lrc_path.is_file() {
        return None;
    }
    let raw = fs::read_to_string(&lrc_path).ok()?;
    if raw.trim().is_empty() {
        return None;
    }
    let synced_lines = parse_lrc(&raw);
    let (synced, lines, plain_text) = if !synced_lines.is_empty() {
        let plain = synced_lines
            .iter()
            .map(|l| l.text.as_str())
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join("\n");
        (true, synced_lines, plain)
    } else {
        let plain_lines = build_plain_lines(&raw);
        (false, plain_lines, raw.trim().to_string())
    };
    let stem = audio_path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("")
        .to_string();

    Some(LyricsResponse {
        source: "local".into(),
        synced,
        lines,
        plain_text,
        raw_lrc: Some(raw),
        lrc_path: Some(lrc_path.to_string_lossy().to_string()),
        saved_to_file: true,
        track_name: stem,
        artist_name: String::new(),
    })
}

pub fn save_local_lrc(audio_path: &Path, raw_text: &str, expected: &str) -> Result<PathBuf, String> {
    check_identity(audio_path, Some(expected))?;
    let target = lyrics_target(audio_path).ok_or("Недоступен файл текста")?;
    if target.identity != expected { return Err("Трек заменён".into()); }
    write_lyrics(audio_path, raw_text, &target)
}

pub fn save_new_lrc(audio: &Path, text: &str, id: &str) -> Result<PathBuf, String> {
    let target = lyrics_target(audio).ok_or("Файл недоступен")?;
    if target.identity != id || target.sidecar.is_some() { return Err("Текст уже существует или трек заменён".into()); }
    write_lyrics(audio, text, &target)
}

fn write_lyrics(audio: &Path, text: &str, expected: &LyricsTarget) -> Result<PathBuf, String> {
    use std::io::Write;
    let mut temp = tempfile::NamedTempFile::new_in(audio.parent().ok_or("Нет папки")?)
        .map_err(|e| e.to_string())?;
    temp.write_all(text.as_bytes()).and_then(|_| temp.as_file().sync_all()).map_err(|e| e.to_string())?;
    // Deny replacement of this audio file between the final identity check and the commit.
    #[cfg(windows)]
    let _guard = {
        use std::os::windows::fs::OpenOptionsExt;
        fs::OpenOptions::new().read(true).share_mode(1).open(audio).map_err(|e| e.to_string())?
    };
    if lyrics_target(audio).as_ref() != Some(expected) {
        return Err("Трек или текст уже изменился".into());
    }
    if expected.sidecar.is_some() {
        temp.persist(&expected.path).map_err(|e| e.to_string())?;
    } else {
        temp.persist_noclobber(&expected.path).map_err(|e| e.to_string())?;
    }
    Ok(expected.path.clone())
}

pub async fn fetch_lyrics_lrclib(
    title: &str,
    artist: &str,
    album: &str,
    duration_seconds: u64,
    proxy_setting: &str,
) -> Result<LyricsResponse, String> {
    let (norm_title, norm_artist) = normalize_track_query(title, artist);
    if norm_title.is_empty() {
        return Err("Недостаточно данных о треке для поиска текста.".into());
    }

    let client = build_http_client(proxy_setting, 7)?;
    let ua = concat!("YT-Downloader/", env!("CARGO_PKG_VERSION"), " (https://github.com/Pontropy/yt-downloader)");

    // Primary exact lookup when artist is known
    let mut best: Option<LrcLibRecord> = None;
    if !norm_artist.is_empty() {
        let mut url = format!(
            "https://lrclib.net/api/get?track_name={}&artist_name={}",
            urlencoding::encode(&norm_title),
            urlencoding::encode(&norm_artist),
        );
        let trimmed_album = album.trim();
        let is_placeholder_album = trimmed_album.is_empty()
            || trimmed_album.eq_ignore_ascii_case("YouTube Music")
            || trimmed_album.eq_ignore_ascii_case("SoundCloud")
            || trimmed_album.eq_ignore_ascii_case("Spotify")
            || trimmed_album.eq_ignore_ascii_case("Spotify Match");
        if !is_placeholder_album {
            url.push_str("&album_name=");
            url.push_str(&urlencoding::encode(trimmed_album));
        }
        if duration_seconds > 0 {
            url.push_str(&format!("&duration={duration_seconds}"));
        }

        if let Ok(resp) = client.get(&url).header("User-Agent", ua).send().await {
            if resp.status().is_success() {
                if let Ok(rec) = resp.json::<LrcLibRecord>().await {
                    let has_any = rec.synced_lyrics.as_deref().map(|s| !s.trim().is_empty()).unwrap_or(false)
                        || rec.plain_lyrics.as_deref().map(|s| !s.trim().is_empty()).unwrap_or(false);
                    if has_any {
                        best = Some(rec);
                    }
                }
            }
        }
    }

    // Fallback fuzzy search if direct match did not return synced or any lyrics
    let needs_search = match &best {
        None => true,
        Some(r) => r.synced_lyrics.as_deref().map(|s| s.trim().is_empty()).unwrap_or(true),
    };
    if needs_search {
        let q = if norm_artist.is_empty() {
            norm_title.clone()
        } else {
            format!("{norm_artist} {norm_title}")
        };
        let search_url = format!("https://lrclib.net/api/search?q={}", urlencoding::encode(&q));
        if let Ok(resp) = client.get(&search_url).header("User-Agent", ua).send().await {
            if resp.status().is_success() {
                if let Ok(candidates) = resp.json::<Vec<LrcLibRecord>>().await {
                    let top = candidates
                        .into_iter()
                        .map(|c| {
                            let s = score_lrclib_candidate(&c, &norm_title, &norm_artist, duration_seconds);
                            (s, c)
                        })
                        .filter(|(s, _)| *s > 10)
                        .max_by_key(|(s, _)| *s)
                        .map(|(_, c)| c);
                    if let Some(found) = top {
                        if best.is_none() || found.synced_lyrics.as_deref().map(|s| !s.trim().is_empty()).unwrap_or(false) {
                            best = Some(found);
                        }
                    }
                }
            }
        }
    }

    let rec = best.ok_or_else(|| format!("Текст для «{norm_title}» на LRCLIB не найден"))?;
    let raw_synced = rec.synced_lyrics.unwrap_or_default();
    let raw_plain = rec.plain_lyrics.unwrap_or_default();

    let parsed = parse_lrc(&raw_synced);
    if !parsed.is_empty() {
        let plain = if raw_plain.trim().is_empty() {
            parsed.iter().map(|l| l.text.as_str()).filter(|s| !s.is_empty()).collect::<Vec<_>>().join("\n")
        } else {
            raw_plain.trim().to_string()
        };
        return Ok(LyricsResponse {
            source: "lrclib".into(),
            synced: true,
            lines: parsed,
            plain_text: plain,
            raw_lrc: Some(raw_synced),
            lrc_path: None,
            saved_to_file: false,
            track_name: rec.track_name.unwrap_or(norm_title),
            artist_name: rec.artist_name.unwrap_or(norm_artist),
        });
    }

    let plain_lines = build_plain_lines(&raw_plain);
    if plain_lines.is_empty() {
        return Err("Текст песни пуст".into());
    }
    Ok(LyricsResponse {
        source: "lrclib".into(),
        synced: false,
        lines: plain_lines,
        plain_text: raw_plain.trim().to_string(),
        raw_lrc: None,
        lrc_path: None,
        saved_to_file: false,
        track_name: rec.track_name.unwrap_or(norm_title),
        artist_name: rec.artist_name.unwrap_or(norm_artist),
    })
}

// LRCLIB may return after a move, a replacement at the old path, or a manual save.
#[derive(PartialEq, Eq)]
struct LyricsTarget {
    identity: String,
    path: PathBuf,
    audio: (u64, std::time::SystemTime),
    sidecar: Option<(u64, std::time::SystemTime)>,
}

fn lyrics_target(path: &Path) -> Option<LyricsTarget> {
    let stamp = |m: fs::Metadata| {
        if !m.is_file() { return None; }
        Some((m.len(), m.modified().ok()?))
    };
    let audio = stamp(fs::metadata(path).ok()?)?;
    let sidecar = match fs::symlink_metadata(lrc_sidecar_path(path)) {
        Ok(m) => Some(stamp(m)?),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => None,
        Err(_) => return None,
    };
    Some(LyricsTarget { audio, sidecar, identity: file_identity(path)?, path: lrc_sidecar_path(path) })
}

pub async fn resolve_lyrics_for_track(
    title: &str,
    artist: &str,
    album: &str,
    duration_seconds: u64,
    local_audio_path: Option<&Path>,
    save_sidecar: bool,
    force_refresh: bool,
    proxy_setting: &str,
) -> Result<LyricsResponse, String> {
    if !force_refresh {
        if let Some(ap) = local_audio_path {
            if let Some(mut local) = read_local_lrc(ap) {
                if local.track_name.is_empty() || local.track_name == ap.file_stem().and_then(|s| s.to_str()).unwrap_or("") {
                    local.track_name = title.to_string();
                }
                local.artist_name = artist.to_string();
                return Ok(local);
            }
        }
    }

    let target = local_audio_path.filter(|_| save_sidecar).and_then(lyrics_target);
    let mut res = fetch_lyrics_lrclib(title, artist, album, duration_seconds, proxy_setting).await?;
    if let Some(ap) = local_audio_path {
        if let Some(expected) = target {
            let payload = res.raw_lrc.as_deref().unwrap_or(&res.plain_text);
            if let Ok(saved) = write_lyrics(ap, payload, &expected) {
                res.lrc_path = Some(saved.to_string_lossy().to_string());
                res.saved_to_file = true;
            }
        }
    }
    Ok(res)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn late_lyrics_are_ignored_after_move_replacement_or_manual_save() {
        let dir = std::env::temp_dir().join(format!("yt-lyrics-{}", uuid::Uuid::new_v4()));
        fs::create_dir(&dir).unwrap();
        let audio = dir.join("song.mp3");
        fs::write(&audio, b"track A").unwrap();
        let original = lyrics_target(&audio);
        assert!(original.is_some() && original == lyrics_target(&audio));
        fs::rename(&audio, dir.join("moved.mp3")).unwrap();
        assert!(lyrics_target(&audio).is_none());
        fs::write(&audio, b"replacement B").unwrap();
        let replacement = lyrics_target(&audio);
        assert!(original != replacement);
        save_local_lrc(&audio, "draft", &file_identity(&audio).unwrap()).unwrap();
        assert!(replacement != lyrics_target(&audio));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn replacement_with_matching_length_and_time_is_not_the_same_track() {
        let dir = tempfile::tempdir().unwrap();
        let a = dir.path().join("song.mp3");
        fs::write(&a, b"aaaa").unwrap();
        let old = lyrics_target(&a).unwrap();
        fs::rename(&a, dir.path().join("sorted.mp3")).unwrap();
        fs::write(&a, b"bbbb").unwrap();
        fs::File::options().write(true).open(&a).unwrap().set_modified(old.audio.1).unwrap();
        assert!(write_lyrics(&a, "stale", &old).is_err());
        assert!(save_local_lrc(&a, "stale", &old.identity).is_err());
        assert!(!lrc_sidecar_path(&a).exists());
        let b = a.with_extension("flac");
        fs::write(&b, b"B").unwrap();
        fs::write(a.with_extension("lrc"), b"unclaimed").unwrap();
        assert!(read_local_lrc(&b).is_none());
        for track in [&a, &b] {
            save_local_lrc(track, "own", &file_identity(track).unwrap()).unwrap();
        }
        assert_ne!(lrc_sidecar_path(&a), lrc_sidecar_path(&b));
        assert_eq!(fs::read(a.with_extension("lrc")).unwrap(), b"unclaimed");
    }

    #[test]
    fn parses_synced_lrc_multi_timestamps_and_offset() {
        let lrc = "\
[ar:Demo]\n\
[ti:Song]\n\
[offset:500]\n\
[00:10.50][00:30.00]Repeated chorus\n\
[00:05.000]Intro line\n\
[00:01.20]First\n";

        let lines = parse_lrc(lrc);
        assert_eq!(lines.len(), 4);
        assert_eq!(lines[0], LyricLine { time_ms: 700, text: "First".into() });
        assert_eq!(lines[1], LyricLine { time_ms: 4500, text: "Intro line".into() });
        assert_eq!(lines[2], LyricLine { time_ms: 10_000, text: "Repeated chorus".into() });
        assert_eq!(lines[3], LyricLine { time_ms: 29_500, text: "Repeated chorus".into() });
    }

    #[test]
    fn normalizes_youtube_titles_and_topic_artists() {
        let (t, a) = normalize_track_query("After Hours (Official Music Video) [HD]", "The Weeknd - Topic");
        assert_eq!(t, "After Hours");
        assert_eq!(a, "The Weeknd");

        let (t2, a2) = normalize_track_query("Daft Punk - Harder Better (feat. Guest)", "Локальная медиатека");
        assert_eq!(t2, "Harder Better");
        assert_eq!(a2, "Daft Punk");
    }

    #[test]
    fn parse_lrc_ignores_non_ascii_digits_without_panicking() {
        let lrc = "[00:10.١١]Arabic digits\n[00:12.345]Valid line\n";
        let lines = parse_lrc(lrc);
        assert_eq!(lines.len(), 1);
        assert_eq!(lines[0], LyricLine { time_ms: 12_345, text: "Valid line".into() });
    }

    #[test]
    fn score_lrclib_candidate_matches_cyrillic_case_insensitively() {
        let rec = LrcLibRecord {
            track_name: Some("Группа крови".into()),
            artist_name: Some("КИНО".into()),
            duration: Some(284.0),
            synced_lyrics: Some("[00:10.00]Тёплое место".into()),
            plain_lyrics: None,
        };
        let score = score_lrclib_candidate(&rec, "ГРУППА КРОВИ", "Кино", 284);
        assert!(score > 50, "Cyrillic case mismatch must score high, got {score}");
    }

    #[test]
    fn lrclib_rejects_zero_title_overlap_and_parse_lrc_applies_trailing_offset() {
        let wrong = LrcLibRecord {
            track_name: Some("Группа крови".into()),
            artist_name: Some("КИНО".into()),
            duration: Some(284.0),
            synced_lyrics: Some("[00:10.00]Wrong song".into()),
            plain_lyrics: None,
        };
        assert_eq!(score_lrclib_candidate(&wrong, "Несуществующий трек", "КИНО", 284), -10_000);

        let lines = parse_lrc("[00:10.00]Line\n[offset:1000]\n");
        assert_eq!(lines.len(), 1);
        assert_eq!(lines[0].time_ms, 9_000);
    }
}
