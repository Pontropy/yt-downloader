use lofty::picture::PictureType;
use lofty::prelude::*;
use lofty::probe::Probe;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use crate::config::{MusicPlaylist, PlayStatEntry};
use crate::history::DownloadHistoryEntry;
use crate::lyrics::lrc_sidecar_path;
use crate::proxy_server::LocalMediaServer;
use crate::youtube::format_duration_seconds;

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct MediaLibraryTrack {
    #[serde(default)]
    pub file_identity: Option<String>,
    pub id: String,
    pub path: String,
    pub filename: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub format: String,
    pub duration_seconds: u64,
    pub duration_label: String,
    pub size_bytes: u64,
    pub modified_epoch: u64,
    pub stream_url: String,
    pub cover_url: Option<String>,
    pub is_video: bool,
    pub subtitle_paths: Vec<String>,
    #[serde(default)]
    pub has_lrc: bool,
    #[serde(default)]
    pub lrc_path: Option<String>,
    #[serde(default)]
    pub genre: String,
    #[serde(default)]
    pub year: String,
    #[serde(default)]
    pub track_number: Option<u32>,
}

fn hash_path_id(path: &Path) -> String {
    let s = path.to_string_lossy();
    let h = s
        .bytes()
        .fold(0xcbf29ce484222325u64, |acc, b| (acc ^ (b as u64)).wrapping_mul(0x100000001b3));
    format!("lib_{h:x}")
}

fn collect_files_recursive(dir: &Path, exts: &[&str], out: &mut Vec<PathBuf>) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.filter_map(Result::ok) {
        let p = entry.path();
        let name = p.file_name().and_then(|s| s.to_str()).unwrap_or("");
        if name.starts_with(".yt_stage_") || name.starts_with(".yt_tui_stage_") {
            continue;
        }
        if p.is_dir() {
            collect_files_recursive(&p, exts, out);
        } else if p.is_file() {
            let ext = p
                .extension()
                .and_then(|e| e.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            if exts.contains(&ext.as_str()) {
                out.push(p);
            }
        }
    }
}

pub fn scan_single_music_track(path: &Path, server: &LocalMediaServer) -> Option<MediaLibraryTrack> {
    if !path.is_file() {
        return None;
    }
    let meta = fs::metadata(path).ok();
    let size_bytes = meta.as_ref().map(|m| m.len()).unwrap_or(0);
    let modified_epoch = meta
        .and_then(|m| m.modified().ok())
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let filename = path.file_name().and_then(|s| s.to_str()).unwrap_or("track").to_string();
    let fallback_title = path.file_stem().and_then(|s| s.to_str()).unwrap_or("Без названия").to_string();
    let ext = path.extension().and_then(|s| s.to_str()).unwrap_or("audio").to_ascii_uppercase();

    let mut title = fallback_title;
    let mut artist = String::new();
    let mut album = String::new();
    let mut genre = String::new();
    let mut year = String::new();
    let mut track_number = None;
    let mut duration_seconds = 0;
    let mut cover_url = None;

    if let Ok(probe) = Probe::open(path) {
        if let Ok(tagged) = probe.read() {
            duration_seconds = tagged.properties().duration().as_secs();
            if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
                if let Some(t) = tag.title().filter(|s| !s.trim().is_empty()) { title = t.trim().to_string(); }
                if let Some(a) = tag.artist().filter(|s| !s.trim().is_empty()) { artist = a.trim().to_string(); }
                if let Some(alb) = tag.album().filter(|s| !s.trim().is_empty()) { album = alb.trim().to_string(); }
                if let Some(g) = tag.genre().filter(|s| !s.trim().is_empty()) { genre = g.trim().to_string(); }
                if let Some(y) = tag.year().filter(|y| *y > 0) { year = y.to_string(); }
                if let Some(tn) = tag.track().filter(|n| *n > 0) { track_number = Some(tn); }
                if let Some(pic) = tag.get_picture_type(PictureType::CoverFront).or_else(|| tag.pictures().first()) {
                    let mime = pic.mime_type().map(|m| m.as_str().to_string()).unwrap_or_else(|| "image/jpeg".to_string());
                    cover_url = Some(server.register_cover(&path.to_string_lossy(), mime, pic.data().to_vec()));
                }
            }
        }
    }
    if cover_url.is_none() {
        if let Some((mime, bytes)) = find_sidecar_cover_bytes(path) {
            cover_url = Some(server.register_cover(&path.to_string_lossy(), mime, bytes));
        }
    }
    if artist.is_empty() {
        artist = "Локальная медиатека".to_string();
    }
    let lrc_sidecar = lrc_sidecar_path(path);
    let has_lrc = lrc_sidecar.is_file();
    let lrc_path = if has_lrc { Some(lrc_sidecar.to_string_lossy().to_string()) } else { None };
    let stream_url = server.register_file(path.to_path_buf());
    Some(MediaLibraryTrack {
        file_identity: crate::lyrics::file_identity(path),
        id: hash_path_id(path),
        path: path.to_string_lossy().to_string(),
        filename,
        title,
        artist,
        album,
        format: ext,
        duration_seconds,
        duration_label: format_duration_seconds(duration_seconds),
        size_bytes,
        modified_epoch,
        stream_url,
        cover_url,
        is_video: false,
        subtitle_paths: Vec::new(),
        has_lrc,
        lrc_path,
        genre,
        year,
        track_number,
    })
}

pub fn scan_music_library(music_dir: &Path, server: &LocalMediaServer) -> Vec<MediaLibraryTrack> {
    let mut files = Vec::new();
    collect_files_recursive(
        music_dir,
        &["mp3", "flac", "m4a", "opus", "ogg", "wav", "aac"],
        &mut files,
    );

    let mut tracks = Vec::new();
    for path in files {
        if let Some(tr) = scan_single_music_track(&path, server) {
            tracks.push(tr);
        }
    }

    tracks.sort_by(|a, b| b.modified_epoch.cmp(&a.modified_epoch));
    tracks
}

pub fn find_sidecar_cover_bytes(track_path: &Path) -> Option<(String, Vec<u8>)> {
    let parent = track_path.parent()?;
    let stem = track_path.file_stem().and_then(|s| s.to_str()).unwrap_or("");
    let mut candidates = Vec::new();
    if !stem.is_empty() {
        for ext in ["jpg", "jpeg", "png", "webp"] {
            candidates.push(parent.join(format!("{stem}.{ext}")));
            candidates.push(parent.join(format!("{stem}.cover.{ext}")));
        }
    }
    for name in ["cover.jpg", "cover.png", "folder.jpg", "folder.png", "front.jpg", "album.jpg"] {
        candidates.push(parent.join(name));
    }
    for c in candidates {
        if c.is_file() {
            if let Ok(bytes) = fs::read(&c) {
                if bytes.len() > 256 {
                    let ext = c.extension().and_then(|e| e.to_str()).unwrap_or("jpg").to_ascii_lowercase();
                    let mime = match ext.as_str() {
                        "png" => "image/png",
                        "webp" => "image/webp",
                        _ => "image/jpeg",
                    };
                    return Some((mime.to_string(), bytes));
                }
            }
        }
    }
    None
}

pub fn extract_audio_cover_bytes(track_path: &Path) -> Option<(String, Vec<u8>)> {
    if let Ok(probe) = Probe::open(track_path) {
        if let Ok(tagged) = probe.read() {
            if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
                if let Some(pic) = tag
                    .get_picture_type(PictureType::CoverFront)
                    .or_else(|| tag.pictures().first())
                {
                    let mime = pic
                        .mime_type()
                        .map(|m| m.as_str().to_string())
                        .unwrap_or_else(|| "image/jpeg".to_string());
                    return Some((mime, pic.data().to_vec()));
                }
            }
        }
    }
    find_sidecar_cover_bytes(track_path)
}

fn clean_m3u_text(raw: &str) -> String {
    raw.replace(['\r', '\n'], " ").trim().to_string()
}

pub fn export_m3u8_content(playlist: &MusicPlaylist, library: &[MediaLibraryTrack]) -> String {
    let mut out = String::from("#EXTM3U\n");
    out.push_str(&format!("#PLAYLIST:{}\n", clean_m3u_text(&playlist.name)));
    for p in &playlist.track_paths {
        let safe_path = clean_m3u_text(p);
        if let Some(tr) = library.iter().find(|t| t.path == *p) {
            out.push_str(&format!(
                "#EXTINF:{},{} - {}\n{}\n",
                tr.duration_seconds,
                clean_m3u_text(&tr.artist),
                clean_m3u_text(&tr.title),
                safe_path
            ));
        } else {
            out.push_str(&format!("{safe_path}\n"));
        }
    }
    for ot in &playlist.online_tracks {
        out.push_str(&format!(
            "#EXTINF:{},{} - {}\n{}\n",
            ot.duration_seconds,
            clean_m3u_text(&ot.artist),
            clean_m3u_text(&ot.title),
            clean_m3u_text(&ot.url)
        ));
    }
    out
}

pub fn parse_m3u_playlist_with_base(
    raw: &str,
    default_name: &str,
    music_lib: &[MediaLibraryTrack],
    base_dir: Option<&Path>,
) -> MusicPlaylist {
    let mut name = default_name.trim().to_string();
    let mut pending_title = String::new();
    let mut pending_dur = 0u64;
    let mut track_paths = Vec::new();
    let mut online_tracks: Vec<crate::config::OnlineTrackBookmark> = Vec::new();
    let mut seen_online = std::collections::HashSet::new();

    for line in raw.lines() {
        let t = line.trim_start_matches('\u{feff}').trim();
        if t.is_empty() {
            continue;
        }
        if let Some(pname) = t.strip_prefix("#PLAYLIST:") {
            let p = pname.trim();
            if !p.is_empty() {
                name = p.to_string();
            }
            continue;
        }
        if let Some(rest) = t.strip_prefix("#EXTINF:") {
            let (d_str, label) = rest.split_once(',').unwrap_or((rest, ""));
            pending_dur = d_str.trim().parse::<i64>().unwrap_or(0).max(0) as u64;
            pending_title = label.trim().to_string();
            continue;
        }
        if t.starts_with('#') {
            continue;
        }
        let lower_t = t.to_ascii_lowercase();
        if lower_t.starts_with("http://")
            || lower_t.starts_with("https://")
            || lower_t.starts_with("spotify-match://")
        {
            if seen_online.insert(t.to_string()) {
                let (artist, title) = if let Some((a, b)) = pending_title.split_once(" - ") {
                    (a.trim().to_string(), b.trim().to_string())
                } else {
                    (String::new(), if pending_title.is_empty() { t.to_string() } else { pending_title.clone() })
                };
                let src = if lower_t.starts_with("spotify-match://")
                    || crate::presets::classify_url(t) == crate::presets::MediaUrlKind::Spotify
                {
                    "spotify"
                } else if crate::presets::classify_url(t) == crate::presets::MediaUrlKind::SoundCloud {
                    "soundcloud"
                } else {
                    "ytmusic"
                };
                online_tracks.push(crate::config::OnlineTrackBookmark {
                    id: format!("m3u_{:x}", t.bytes().fold(0u64, |acc, b| acc.wrapping_mul(131).wrapping_add(b as u64))),
                    title,
                    artist,
                    album: String::new(),
                    url: t.to_string(),
                    thumbnail_url: None,
                    duration_seconds: pending_dur,
                    duration_label: format_duration_seconds(pending_dur),
                    source: src.into(),
                });
            }
        } else {
            let unescaped = if lower_t.starts_with("file:///") {
                url::Url::parse(t)
                    .ok()
                    .and_then(|u| u.to_file_path().ok())
                    .map(|p| p.to_string_lossy().to_string())
                    .unwrap_or_else(|| {
                        let raw_p = t[8..].replace("%20", " ");
                        if cfg!(windows) { raw_p } else { format!("/{raw_p}") }
                    })
            } else {
                t.to_string()
            };
            let pb = Path::new(&unescaped);
            let candidate_path = if pb.is_relative() {
                base_dir.map(|b| b.join(pb)).unwrap_or_else(|| pb.to_path_buf())
            } else {
                pb.to_path_buf()
            };
            let matched = music_lib
                .iter()
                .find(|m| m.path.eq_ignore_ascii_case(&unescaped) || Path::new(&m.path) == candidate_path)
                .or_else(|| {
                    let fname = candidate_path.file_name().and_then(|s| s.to_str())?;
                    music_lib.iter().find(|m| m.filename.eq_ignore_ascii_case(fname))
                });
            let resolved_pb = matched
                .map(|m| PathBuf::from(&m.path))
                .unwrap_or(candidate_path);
            let ext_ok = resolved_pb
                .extension()
                .and_then(|e| e.to_str())
                .map(|e| {
                    matches!(
                        e.to_ascii_lowercase().as_str(),
                        "mp3" | "flac" | "m4a" | "opus" | "ogg" | "wav" | "aac"
                    )
                })
                .unwrap_or(false);
            let root_ok = if matched.is_some() {
                true
            } else if let Ok(canon) = fs::canonicalize(&resolved_pb) {
                if let Some(bd) = base_dir {
                    fs::canonicalize(bd).map(|cb| canon.starts_with(&cb)).unwrap_or(false)
                } else {
                    !music_lib.is_empty()
                        && music_lib.iter().any(|m| {
                            Path::new(&m.path)
                                .parent()
                                .and_then(|p| fs::canonicalize(p).ok())
                                .map(|cp| canon.starts_with(&cp))
                                .unwrap_or(false)
                        })
                }
            } else {
                false
            };
            if ext_ok && root_ok && resolved_pb.is_file() {
                let resolved_str = resolved_pb.to_string_lossy().to_string();
                if !track_paths.contains(&resolved_str) {
                    track_paths.push(resolved_str);
                }
            }
        }
        pending_title.clear();
        pending_dur = 0;
    }

    MusicPlaylist {
        id: format!("pl_{}", &uuid::Uuid::new_v4().to_string()[..8]),
        name: if name.is_empty() { "Импорт M3U".into() } else { name },
        track_paths,
        online_tracks,
    }
}

pub fn sanitize_folder_segment(raw: &str, fallback: &str) -> String {
    let cleaned: String = raw
        .trim()
        .chars()
        .map(|c| match c {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => '_',
            c if c.is_control() => ' ',
            _ => c,
        })
        .collect();
    let compact = cleaned
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
        .trim_matches(|c: char| c == '.' || c == ' ')
        .to_string();
    let truncated: String = compact.chars().take(80).collect();
    let trimmed = truncated.trim_matches(|c: char| c == '.' || c == ' ');
    if trimmed.is_empty() {
        return fallback.to_string();
    }
    let stem_upper = trimmed
        .split('.')
        .next()
        .unwrap_or("")
        .trim_end()
        .to_ascii_uppercase();
    let is_reserved_win = matches!(
        stem_upper.as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    );
    if is_reserved_win {
        match trimmed.split_once('.') {
            Some((head, rest)) => format!("{head}_.{rest}"),
            None => format!("{trimmed}_"),
        }
    } else {
        trimmed.to_string()
    }
}

pub fn smart_music_target_dir(music_root: &Path, artist: &str, album: &str) -> PathBuf {
    let artist_dir = sanitize_folder_segment(artist, "Неизвестный исполнитель");
    let album_dir = sanitize_folder_segment(album, "Синглы");
    music_root.join(artist_dir).join(album_dir)
}

pub fn norm_path_key(raw: &str) -> String {
    let trimmed = raw.trim();
    let stripped = trimmed
        .strip_prefix(r"\\?\UNC\")
        .map(|rest| format!(r"\\{rest}"))
        .or_else(|| trimmed.strip_prefix(r"\\?\").map(str::to_string))
        .unwrap_or_else(|| trimmed.to_string());
    if cfg!(windows) {
        stripped.replace('/', "\\").to_lowercase()
    } else {
        stripped
    }
}

fn move_target_is_free(audio_candidate: &Path, _require_free_lrc: bool) -> bool {
    crate::lyrics::free_audio_stem(audio_candidate)
}

fn find_unique_move_target(
    target_dir: &Path,
    file_name: &std::ffi::OsStr,
    require_free_lrc: bool,
) -> PathBuf {
    let candidate = target_dir.join(file_name);
    if move_target_is_free(&candidate, require_free_lrc) {
        return candidate;
    }
    let stem = Path::new(file_name)
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("track");
    let ext = Path::new(file_name).extension().and_then(|s| s.to_str());
    for idx in 2..=999 {
        let next_name = match ext {
            Some(e) if !e.is_empty() => format!("{stem} ({idx}).{e}"),
            _ => format!("{stem} ({idx})"),
        };
        let alt = target_dir.join(next_name);
        if move_target_is_free(&alt, require_free_lrc) {
            return alt;
        }
    }
    loop {
        let suffix = &uuid::Uuid::new_v4().to_string()[..6];
        let next_name = match ext {
            Some(e) if !e.is_empty() => format!("{stem}_{suffix}.{e}"),
            _ => format!("{stem}_{suffix}"),
        };
        let alt = target_dir.join(next_name);
        if move_target_is_free(&alt, require_free_lrc) {
            return alt;
        }
    }
}

fn move_single_file(from: &Path, to: &Path) -> Result<(), String> {
    if fs::rename(from, to).is_ok() {
        return Ok(());
    }
    if let Err(e) = fs::copy(from, to) {
        let _ = fs::remove_file(to);
        return Err(format!("не удалось скопировать файл ({e})"));
    }
    if let Err(e) = fs::remove_file(from) {
        let _ = fs::remove_file(to);
        return Err(format!("исходный файл занят и не может быть удалён ({e})"));
    }
    Ok(())
}

/// Moves an audio track and its sidecar `.lrc` atomically as a pair: selects a stem
/// free for both files and rolls back the audio move if moving `.lrc` fails.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MoveTrackError {
    pub message: String,
    pub relocated_audio: Option<PathBuf>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct MovedTrackRecord {
    pub old_path: String,
    pub new_path: String,
    #[serde(default)]
    pub old_identity: Option<String>,
    #[serde(default)]
    pub new_identity: Option<String>,
}

fn move_track_with_pinned_lrc_using_detailed<FA, FL>(
    src: &Path,
    target_dir: &Path,
    pinned_src_lrc: Option<&Path>,
    mut move_audio: FA,
    mut move_lrc: FL,
) -> Result<PathBuf, MoveTrackError>
where
    FA: FnMut(&Path, &Path) -> Result<(), String>,
    FL: FnMut(&Path, &Path) -> Result<(), String>,
{
    if !src.is_file() {
        return Err(MoveTrackError {
            message: "Исходный трек не найден".into(),
            relocated_audio: None,
        });
    }
    fs::create_dir_all(target_dir).map_err(|e| MoveTrackError {
        message: format!("Ошибка создания папки: {e}"),
        relocated_audio: None,
    })?;
    let canon_src_parent = src.parent().and_then(|p| p.canonicalize().ok());
    let canon_target = target_dir.canonicalize().ok();
    if canon_src_parent.is_some() && canon_src_parent == canon_target {
        return Ok(src.to_path_buf());
    }
    let fname = src.file_name().ok_or_else(|| MoveTrackError {
        message: "Некорректное имя файла трека".to_string(),
        relocated_audio: None,
    })?;
    let src_lrc_opt = pinned_src_lrc.filter(|p| p.is_file());
    let has_lrc = src_lrc_opt.is_some();
    let dest = find_unique_move_target(target_dir, fname, has_lrc);
    move_audio(src, &dest).map_err(|e| MoveTrackError {
        message: format!("Не удалось переместить трек {}: {e}", src.display()),
        relocated_audio: None,
    })?;
    if let Some(src_lrc) = src_lrc_opt {
        let dest_lrc = lrc_sidecar_path(&dest);
        if let Err(lrc_err) = move_lrc(src_lrc, &dest_lrc) {
            return match move_audio(&dest, src) {
                Ok(()) => Err(MoveTrackError {
                    message: format!(
                        "Не удалось переместить текст песни ({lrc_err}). Аудио возвращено в {}",
                        src.display()
                    ),
                    relocated_audio: None,
                }),
                Err(rb_err) => Err(MoveTrackError {
                    message: format!(
                        "Не удалось переместить текст песни ({lrc_err}), и откат аудио не удался ({rb_err}). Аудио осталось в: {}; текст (.lrc) остался в: {}",
                        dest.display(),
                        src_lrc.display()
                    ),
                    relocated_audio: Some(dest),
                }),
            };
        }
    }
    Ok(dest)
}

fn move_track_with_lrc_using_detailed<FA, FL>(
    src: &Path,
    target_dir: &Path,
    move_audio: FA,
    move_lrc: FL,
) -> Result<PathBuf, MoveTrackError>
where
    FA: FnMut(&Path, &Path) -> Result<(), String>,
    FL: FnMut(&Path, &Path) -> Result<(), String>,
{
    let pinned = crate::lyrics::pinned_lrc_for_move(src);
    move_track_with_pinned_lrc_using_detailed(src, target_dir, pinned.as_deref(), move_audio, move_lrc)
}

#[cfg(test)]
fn move_track_with_lrc_using<FA, FL>(
    src: &Path,
    target_dir: &Path,
    move_audio: FA,
    move_lrc: FL,
) -> Result<PathBuf, String>
where
    FA: FnMut(&Path, &Path) -> Result<(), String>,
    FL: FnMut(&Path, &Path) -> Result<(), String>,
{
    move_track_with_lrc_using_detailed(src, target_dir, move_audio, move_lrc)
        .map_err(|e| e.message)
}

pub fn move_track_with_lrc_detailed(src: &Path, target_dir: &Path) -> Result<PathBuf, MoveTrackError> {
    move_track_with_lrc_using_detailed(src, target_dir, move_single_file, move_single_file)
}

pub fn move_track_with_lrc(src: &Path, target_dir: &Path) -> Result<PathBuf, String> {
    move_track_with_lrc_detailed(src, target_dir).map_err(|e| e.message)
}

pub fn apply_moved_path_map(
    moved_map: &HashMap<String, String>,
    playlists: &mut [MusicPlaylist],
    favorites: &mut [String],
    history: &mut [DownloadHistoryEntry],
    play_stats: &mut [PlayStatEntry],
) {
    if moved_map.is_empty() {
        return;
    }
    let lookup: HashMap<String, &String> = moved_map
        .iter()
        .map(|(k, v)| (norm_path_key(k), v))
        .collect();
    let resolve = |p: &str| -> Option<&String> {
        moved_map.get(p).or_else(|| lookup.get(&norm_path_key(p)).copied())
    };
    for fav in favorites.iter_mut() {
        if let Some(new_str) = resolve(fav.as_str()) {
            *fav = new_str.clone();
        }
    }
    for pl in playlists.iter_mut() {
        for p in pl.track_paths.iter_mut() {
            if let Some(new_str) = resolve(p.as_str()) {
                *p = new_str.clone();
            }
        }
    }
    for h in history.iter_mut() {
        if let Some(new_str) = resolve(h.file_path.as_str()) {
            h.file_path = new_str.clone();
        }
    }
    for stat in play_stats.iter_mut() {
        if let Some(new_str) = resolve(stat.key.as_str()) {
            stat.key = new_str.clone();
        }
    }
}

fn reorganize_music_library_for_files<FA, FL>(
    music_root: &Path,
    files: Vec<PathBuf>,
    mut move_audio: FA,
    mut move_lrc: FL,
) -> (usize, usize, HashMap<String, String>, Vec<MovedTrackRecord>, Vec<String>)
where
    FA: FnMut(&Path, &Path) -> Result<(), String>,
    FL: FnMut(&Path, &Path) -> Result<(), String>,
{
    // Pin lyrics ownership for EVERY track BEFORE moving any file so disappearing siblings
    // never transfer an ambiguous plain `.lrc` to the next track.
    let mut pinned_lrcs: Vec<Option<PathBuf>> = files
        .iter()
        .map(|p| crate::lyrics::pinned_lrc_for_move(p))
        .collect();
    let mut lrc_claims: HashMap<String, usize> = HashMap::new();
    for cand in pinned_lrcs.iter().flatten() {
        *lrc_claims.entry(norm_path_key(&cand.to_string_lossy())).or_insert(0) += 1;
    }
    for slot in &mut pinned_lrcs {
        if let Some(ref p) = slot {
            if lrc_claims.get(&norm_path_key(&p.to_string_lossy())).copied().unwrap_or(0) > 1 {
                *slot = None;
            }
        }
    }

    let mut moved = 0usize;
    let total = files.len();
    let mut moved_map = HashMap::new();
    let mut moved_records = Vec::new();
    let mut errors = Vec::new();

    for (path, pinned_lrc) in files.into_iter().zip(pinned_lrcs) {
        let mut artist = String::new();
        let mut album = String::new();
        if let Ok(probe) = Probe::open(&path) {
            if let Ok(tagged) = probe.read() {
                if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
                    if let Some(a) = tag.artist() {
                        if !a.trim().is_empty() {
                            artist = a.trim().to_string();
                        }
                    }
                    if let Some(alb) = tag.album() {
                        if !alb.trim().is_empty() {
                            album = alb.trim().to_string();
                        }
                    }
                }
            }
        }
        let target_dir = smart_music_target_dir(music_root, &artist, &album);
        let old_str = path.to_string_lossy().to_string();
        let old_identity = crate::lyrics::file_identity(&path);
        match move_track_with_pinned_lrc_using_detailed(
            &path,
            &target_dir,
            pinned_lrc.as_deref(),
            &mut move_audio,
            &mut move_lrc,
        ) {
            Ok(new_path) => {
                if new_path != path {
                    let new_str = new_path.to_string_lossy().to_string();
                    let new_identity = crate::lyrics::file_identity(&new_path);
                    moved += 1;
                    moved_map.insert(old_str.clone(), new_str.clone());
                    moved_records.push(MovedTrackRecord {
                        old_path: old_str,
                        new_path: new_str,
                        old_identity,
                        new_identity,
                    });
                }
            }
            Err(e) => {
                if let Some(reloc) = e.relocated_audio {
                    if reloc != path {
                        let new_str = reloc.to_string_lossy().to_string();
                        let new_identity = crate::lyrics::file_identity(&reloc);
                        moved += 1;
                        moved_map.insert(old_str.clone(), new_str.clone());
                        moved_records.push(MovedTrackRecord {
                            old_path: old_str,
                            new_path: new_str,
                            old_identity,
                            new_identity,
                        });
                    }
                }
                errors.push(e.message);
            }
        }
    }

    (moved, total, moved_map, moved_records, errors)
}

/// Reorganizes the music library into Artist/Album folders, returning moved mappings, verified
/// `(old_path, old_identity) -> (new_path, new_identity)` records, and per-track errors.
pub fn reorganize_music_library_detailed(
    music_root: &Path,
) -> (usize, usize, HashMap<String, String>, Vec<MovedTrackRecord>, Vec<String>) {
    let mut files = Vec::new();
    collect_files_recursive(
        music_root,
        &["mp3", "flac", "m4a", "opus", "ogg", "wav", "aac"],
        &mut files,
    );
    reorganize_music_library_for_files(music_root, files, move_single_file, move_single_file)
}

/// Reorganizes the music library into Artist/Album folders, returning moved mappings and per-track errors.
pub fn reorganize_music_library_with_errors(
    music_root: &Path,
) -> (usize, usize, HashMap<String, String>, Vec<String>) {
    let (moved, total, moved_map, _records, errors) = reorganize_music_library_detailed(music_root);
    (moved, total, moved_map, errors)
}

pub fn reorganize_music_library_mapped(
    music_root: &Path,
) -> Result<(usize, usize, HashMap<String, String>), String> {
    let (moved, total, moved_map, errors) = reorganize_music_library_with_errors(music_root);
    if !errors.is_empty() {
        return Err(errors.join("\n"));
    }
    Ok((moved, total, moved_map))
}

#[cfg_attr(not(test), allow(dead_code))]
pub fn reorganize_music_library(
    music_root: &Path,
    playlists: &mut [MusicPlaylist],
    favorites: &mut [String],
    history: &mut [DownloadHistoryEntry],
) -> Result<(usize, usize), String> {
    let (moved, total, moved_map) = reorganize_music_library_mapped(music_root)?;
    apply_moved_path_map(&moved_map, playlists, favorites, history, &mut []);
    Ok((moved, total))
}

pub fn scan_video_library(video_dir: &Path, server: &LocalMediaServer) -> Vec<MediaLibraryTrack> {
    let mut files = Vec::new();
    collect_files_recursive(video_dir, &["mp4", "mkv", "webm"], &mut files);

    let mut videos = Vec::new();
    for path in files {
        let meta = fs::metadata(&path).ok();
        let size_bytes = meta.as_ref().map(|m| m.len()).unwrap_or(0);
        let modified_epoch = meta
            .and_then(|m| m.modified().ok())
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs())
            .unwrap_or(0);

        let filename = path
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("video")
            .to_string();
        let title = path
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("Видео")
            .to_string();
        let subfolder = path
            .parent()
            .and_then(|p| p.file_name())
            .and_then(|s| s.to_str())
            .unwrap_or("Видео")
            .to_string();
        let ext = path
            .extension()
            .and_then(|s| s.to_str())
            .unwrap_or("MP4")
            .to_ascii_uppercase();

        // Find matching .srt / .vtt sidecars
        let mut sub_urls = Vec::new();
        if let (Some(parent), Some(stem)) = (path.parent(), path.file_stem().and_then(|s| s.to_str())) {
            if let Ok(rd) = fs::read_dir(parent) {
                for ent in rd.filter_map(Result::ok) {
                    let ep = ent.path();
                    let is_sub = ep
                        .extension()
                        .and_then(|e| e.to_str())
                        .map(|e| e.eq_ignore_ascii_case("srt") || e.eq_ignore_ascii_case("vtt"))
                        .unwrap_or(false);
                    if is_sub {
                        let ename = ep.file_name().and_then(|s| s.to_str()).unwrap_or("").to_string();
                        let matches_stem = ename
                            .strip_prefix(stem)
                            .map(|rest| rest.starts_with('.'))
                            .unwrap_or(false);
                        if matches_stem {
                            sub_urls.push(server.register_file_with_hint(ep, &ename));
                        }
                    }
                }
            }
        }

        let stream_url = server.register_file(path.clone());
        videos.push(MediaLibraryTrack {
            file_identity: crate::lyrics::file_identity(&path),
            id: hash_path_id(&path),
            path: path.to_string_lossy().to_string(),
            filename,
            title,
            artist: subfolder,
            album: String::new(),
            format: ext,
            duration_seconds: 0,
            duration_label: String::new(),
            size_bytes,
            modified_epoch,
            stream_url,
            cover_url: None,
            is_video: true,
            subtitle_paths: sub_urls,
            has_lrc: false,
            lrc_path: None,
            ..Default::default()
        });
    }

    videos.sort_by(|a, b| b.modified_epoch.cmp(&a.modified_epoch));
    videos
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn scans_audio_and_video_libraries_with_srt_and_skips_staging() {
        let dir = std::env::temp_dir().join(format!("ytdl_lib_test_{}", uuid::Uuid::new_v4()));
        let vid_sub = dir.join("videos").join("1080p");
        let vid_stage = dir.join("videos").join(".yt_stage_temp");
        let mus_dir = dir.join("music");
        fs::create_dir_all(&vid_sub).unwrap();
        fs::create_dir_all(&vid_stage).unwrap();
        fs::create_dir_all(&mus_dir).unwrap();

        fs::write(vid_sub.join("clip.mp4"), b"mp4bytes").unwrap();
        fs::write(vid_sub.join("clip.ru.srt"), b"1\n00:00:00,000 --> 00:00:01,000\nhi\n").unwrap();
        fs::write(vid_sub.join("clip 2.ru.srt"), b"1\n00:00:00,000 --> 00:00:01,000\nother\n").unwrap();
        fs::write(vid_stage.join("partial.mp4"), b"ignored").unwrap();
        fs::write(mus_dir.join("song.mp3"), b"mp3bytes").unwrap();

        let srv = LocalMediaServer::start(|| "direct".into()).await.unwrap();
        let vids = scan_video_library(&dir.join("videos"), &srv);
        assert_eq!(vids.len(), 1);
        assert_eq!(vids[0].title, "clip");
        assert_eq!(vids[0].subtitle_paths.len(), 1);
        assert!(vids[0].stream_url.contains("/file/"));

        let mus = scan_music_library(&mus_dir, &srv);
        assert_eq!(mus.len(), 1);
        assert_eq!(mus[0].format, "MP3");
        assert!(mus[0].stream_url.contains("/file/"));

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn reorganize_music_library_moves_into_artist_album_and_updates_refs() {
        let dir = std::env::temp_dir().join(format!("ytdl_smart_test_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        let src = dir.join("Demo Track.mp3");
        let src_lrc = dir.join("Demo Track.lrc");
        fs::write(&src, b"not-real-mp3").unwrap();
        fs::write(&src_lrc, b"[00:05.00]Hello\n").unwrap();

        let old_str = src.to_string_lossy().to_string();
        let mut playlists = vec![MusicPlaylist {
            id: "p1".into(),
            name: "Mix".into(),
            track_paths: vec![old_str.clone()],
            ..Default::default()
        }];
        let mut favorites = vec![old_str.clone()];
        let mut history = vec![DownloadHistoryEntry {
            id: "h1".into(),
            media_key: "yt:abc".into(),
            url: "https://music.youtube.com/watch?v=abc".into(),
            title: "Demo".into(),
            artist: "Author?".into(),
            album: "".into(),
            section: "music".into(),
            quality: "audio_mp3".into(),
            audio: "original".into(),
            file_path: old_str.clone(),
            file_size_bytes: 12,
            downloaded_epoch: 1,
            downloaded_label: "today".into(),
        }];

        let (moved, total) =
            reorganize_music_library(&dir, &mut playlists, &mut favorites, &mut history).unwrap();
        assert_eq!(total, 1);
        assert_eq!(moved, 1);
        let expected = dir.join("Неизвестный исполнитель").join("Синглы").join("Demo Track.mp3");
        assert!(expected.is_file());
        assert!(dir.join("Неизвестный исполнитель").join("Синглы").join("Demo Track.lrc").is_file());
        assert_eq!(favorites[0], expected.to_string_lossy());
        assert_eq!(playlists[0].track_paths[0], expected.to_string_lossy());
        assert_eq!(history[0].file_path, expected.to_string_lossy());
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn m3u_export_import_strips_crlf_resolves_relative_paths_and_ignores_non_audio() {
        let dir = std::env::temp_dir().join(format!("ytdl_m3u_test_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        let mp3 = dir.join("rel_song.mp3");
        let txt = dir.join("notes.txt");
        fs::write(&mp3, b"ID3test").unwrap();
        fs::write(&txt, b"plain").unwrap();

        let pl = MusicPlaylist {
            id: "p_inj".into(),
            name: "Bad\n#EXTINF:0,evil".into(),
            track_paths: vec![mp3.to_string_lossy().to_string()],
            online_tracks: vec![],
        };
        let exported = export_m3u8_content(&pl, &[]);
        assert!(!exported.contains("\n#EXTINF:0,evil\n"));

        let imported_raw = format!(
            "\u{feff}  #EXTM3U\n\u{feff}#PLAYLIST:  My Mix  \nrel_song.mp3\nnotes.txt\nHTTPS://music.youtube.com/watch?v=123\nHTTPS://music.youtube.com/watch?v=123\n"
        );
        let parsed = parse_m3u_playlist_with_base(&imported_raw, "fallback", &[], Some(&dir));
        assert_eq!(parsed.name, "My Mix");
        assert_eq!(parsed.track_paths.len(), 1);
        assert!(parsed.track_paths[0].ends_with("rel_song.mp3"));
        assert_eq!(parsed.online_tracks.len(), 1);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn apply_moved_path_map_remaps_play_stats_too() {
        let mut map = HashMap::new();
        map.insert("C:\\Music\\song.mp3".to_string(), "C:\\Music\\Artist\\song.mp3".to_string());
        let mut pls = vec![];
        let mut favs = vec![];
        let mut hist = vec![];
        let mut stats = vec![PlayStatEntry {
            key: "C:\\Music\\song.mp3".into(),
            title: "Song".into(),
            artist: "Artist".into(),
            play_count: 3,
            total_seconds: 120,
            last_played_epoch: 1000,
        }];
        apply_moved_path_map(&map, &mut pls, &mut favs, &mut hist, &mut stats);
        assert_eq!(stats[0].key, "C:\\Music\\Artist\\song.mp3");
    }

    #[test]
    fn move_track_with_lrc_avoids_lrc_only_collision_and_keeps_pair_suffix() {
        let dir = std::env::temp_dir().join(format!("ytdl_lrc_coll_{}", uuid::Uuid::new_v4()));
        let target_dir = dir.join("Artist").join("Album");
        fs::create_dir_all(&target_dir).unwrap();

        let src_mp3 = dir.join("Track.mp3");
        let src_lrc = dir.join("Track.lrc");
        fs::write(&src_mp3, b"new-audio-bytes").unwrap();
        fs::write(&src_lrc, b"[00:01.00]New lyrics\n").unwrap();

        // Target already has a foreign Track.lrc without Track.mp3
        let foreign_lrc = target_dir.join("Track.lrc");
        fs::write(&foreign_lrc, b"[00:00.00]Foreign lyrics\n").unwrap();

        let moved = move_track_with_lrc(&src_mp3, &target_dir).expect("pair move must succeed with suffix");
        let moved_lrc = lrc_sidecar_path(&moved);

        assert_eq!(moved, target_dir.join("Track (2).mp3"));
        assert_eq!(moved_lrc, target_dir.join("Track (2).lrc"));
        assert!(moved.is_file());
        assert!(moved_lrc.is_file());
        assert!(!src_mp3.exists());
        assert!(!src_lrc.exists());
        // Foreign .lrc stays completely untouched
        assert_eq!(fs::read_to_string(&foreign_lrc).unwrap(), "[00:00.00]Foreign lyrics\n");
        assert_eq!(fs::read_to_string(&moved_lrc).unwrap(), "[00:01.00]New lyrics\n");

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn move_track_with_lrc_rolls_back_audio_or_reports_both_paths_on_double_failure() {
        let dir = std::env::temp_dir().join(format!("ytdl_lrc_rb_{}", uuid::Uuid::new_v4()));
        let target_dir = dir.join("Target");
        fs::create_dir_all(&target_dir).unwrap();

        let src_mp3 = dir.join("Song.mp3");
        let src_lrc = dir.join("Song.lrc");
        fs::write(&src_mp3, b"audio-1").unwrap();
        fs::write(&src_lrc, b"[00:01.00]Lyrics\n").unwrap();

        // Case 1: LRC move fails, audio rollback succeeds -> audio returns to src_mp3
        let err_rb_ok = move_track_with_lrc_using(
            &src_mp3,
            &target_dir,
            move_single_file,
            |_from, _to| Err("denied lrc".into()),
        )
        .expect_err("must fail when .lrc move fails");
        assert!(err_rb_ok.contains("Аудио возвращено"), "err: {err_rb_ok}");
        assert!(src_mp3.is_file(), "audio must be rolled back to source");
        assert!(src_lrc.is_file(), ".lrc must still exist at source");
        assert!(!target_dir.join("Song.mp3").exists());

        // Case 2: LRC move fails AND rollback also fails -> error reports where BOTH files remained
        let mut audio_attempts = 0usize;
        let err_double = move_track_with_lrc_using(
            &src_mp3,
            &target_dir,
            |from, to| {
                audio_attempts += 1;
                if audio_attempts == 1 {
                    move_single_file(from, to)
                } else {
                    Err("rollback locked".into())
                }
            },
            |_from, _to| Err("denied lrc".into()),
        )
        .expect_err("must fail when both .lrc move and rollback fail");
        let expected_dest = target_dir.join("Song.mp3");
        assert!(err_double.contains(&expected_dest.to_string_lossy().to_string()), "err: {err_double}");
        assert!(err_double.contains(&src_lrc.to_string_lossy().to_string()), "err: {err_double}");
        assert!(expected_dest.is_file());
        assert!(src_lrc.is_file());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn sanitize_folder_segment_escapes_windows_reserved_device_names() {
        assert_eq!(sanitize_folder_segment("CON", "fallback"), "CON_");
        assert_eq!(sanitize_folder_segment("aux", "fallback"), "aux_");
        assert_eq!(sanitize_folder_segment("NUL.txt", "fallback"), "NUL_.txt");
        assert_eq!(sanitize_folder_segment("COM1", "fallback"), "COM1_");
        assert_eq!(sanitize_folder_segment("LPT9", "fallback"), "LPT9_");
        assert_eq!(sanitize_folder_segment("Artist", "fallback"), "Artist");
    }

    #[test]
    fn reorganize_ambiguous_shared_lrc_never_handed_to_second_track_in_either_order() {
        for first_mp3 in [true, false] {
            let dir = tempfile::tempdir().unwrap();
            let mp3 = dir.path().join("Intro.mp3");
            let flac = dir.path().join("Intro.flac");
            let shared_lrc = dir.path().join("Intro.lrc");
            fs::write(&mp3, b"MP3_AUDIO").unwrap();
            fs::write(&flac, b"FLAC_AUDIO").unwrap();
            fs::write(&shared_lrc, b"[00:01.00]Manual Intro MP3\n").unwrap();

            let files = if first_mp3 { vec![mp3.clone(), flac.clone()] } else { vec![flac.clone(), mp3.clone()] };
            let (moved, total, _map, records, errors) =
                reorganize_music_library_for_files(dir.path(), files, move_single_file, move_single_file);
            assert!(errors.is_empty(), "unexpected errors: {errors:?}");
            assert_eq!(total, 2);
            assert_eq!(moved, 2);
            assert_eq!(records.len(), 2);
            assert!(shared_lrc.is_file(), "ambiguous Intro.lrc must stay untouched in root (first_mp3={first_mp3})");
            let target_dir = smart_music_target_dir(dir.path(), "", "");
            let moved_mp3 = PathBuf::from(records.iter().find(|r| r.old_path == mp3.to_string_lossy()).unwrap().new_path.clone());
            let moved_flac = PathBuf::from(records.iter().find(|r| r.old_path == flac.to_string_lossy()).unwrap().new_path.clone());
            assert!(moved_mp3.is_file(), "moved mp3 must exist (first_mp3={first_mp3})");
            assert!(moved_flac.is_file(), "moved flac must exist (first_mp3={first_mp3})");
            assert!(!lrc_sidecar_path(&moved_mp3).exists(), "mp3 must not steal shared Intro.lrc");
            assert!(!lrc_sidecar_path(&moved_flac).exists(), "flac must not steal shared Intro.lrc");
            assert!(!target_dir.join("Intro.lrc").exists(), "neither track may steal shared Intro.lrc");
            assert!(!target_dir.join("Intro.mp3.lrc").exists());
            assert!(!target_dir.join("Intro.flac.lrc").exists());
        }

        // Qualified Intro.mp3.lrc moves ONLY with Intro.mp3; ambiguous plain Intro.lrc stays untouched.
        for first_mp3 in [true, false] {
            let dir = tempfile::tempdir().unwrap();
            let mp3 = dir.path().join("Intro.mp3");
            let flac = dir.path().join("Intro.flac");
            let plain = dir.path().join("Intro.lrc");
            let qual = dir.path().join("Intro.mp3.lrc");
            fs::write(&mp3, b"MP3_AUDIO").unwrap();
            fs::write(&flac, b"FLAC_AUDIO").unwrap();
            fs::write(&plain, b"SHARED").unwrap();
            fs::write(&qual, b"MP3_QUAL").unwrap();
            let files = if first_mp3 { vec![mp3.clone(), flac.clone()] } else { vec![flac.clone(), mp3.clone()] };
            let (moved, _total, map, _records, errors) =
                reorganize_music_library_for_files(dir.path(), files, move_single_file, move_single_file);
            assert!(errors.is_empty(), "{errors:?}");
            assert_eq!(moved, 2);
            let moved_mp3 = PathBuf::from(map.get(&mp3.to_string_lossy().to_string()).unwrap());
            let moved_flac = PathBuf::from(map.get(&flac.to_string_lossy().to_string()).unwrap());
            assert!(plain.is_file(), "plain Intro.lrc must stay untouched");
            assert_eq!(fs::read_to_string(lrc_sidecar_path(&moved_mp3)).unwrap(), "MP3_QUAL");
            assert!(!lrc_sidecar_path(&moved_flac).exists());
        }
    }

    #[test]
    fn reorganize_records_new_identity_on_cross_volume_copy_move() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("CrossVol.mp3");
        fs::write(&src, b"CROSS_VOL_AUDIO").unwrap();
        let copy_move = |from: &Path, to: &Path| -> Result<(), String> {
            fs::copy(from, to).map_err(|e| e.to_string())?;
            fs::remove_file(from).map_err(|e| e.to_string())?;
            Ok(())
        };
        let (moved, total, _map, records, errors) =
            reorganize_music_library_for_files(dir.path(), vec![src.clone()], copy_move, copy_move);
        assert!(errors.is_empty(), "{errors:?}");
        assert_eq!((moved, total), (1, 1));
        let rec = records.first().expect("must emit MovedTrackRecord");
        assert_eq!(rec.old_path, src.to_string_lossy().to_string());
        assert!(rec.old_identity.is_some());
        assert!(rec.new_identity.is_some());
        assert!(PathBuf::from(&rec.new_path).is_file());
    }

    #[test]
    fn move_track_with_lrc_detailed_preserves_relocated_audio_on_double_failure() {
        let dir = std::env::temp_dir().join(format!("yt_lrc_detail_{}", uuid::Uuid::new_v4()));
        let target_dir = dir.join("Target");
        fs::create_dir_all(&target_dir).unwrap();
        let src_mp3 = dir.join("Track.mp3");
        let src_lrc = dir.join("Track.lrc");
        fs::write(&src_mp3, b"mp3-bytes").unwrap();
        fs::write(&src_lrc, b"[00:01.00]Line\n").unwrap();

        let mut attempts = 0usize;
        let err = move_track_with_lrc_using_detailed(
            &src_mp3,
            &target_dir,
            |from, to| {
                attempts += 1;
                if attempts == 1 {
                    move_single_file(from, to)
                } else {
                    Err("rollback denied".into())
                }
            },
            |_from, _to| Err("lrc denied".into()),
        )
        .expect_err("expected MoveTrackError");
        assert_eq!(err.relocated_audio, Some(target_dir.join("Track.mp3")));
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn sanitize_folder_segment_guards_reserved_name_with_extension() {
        assert_eq!(sanitize_folder_segment("NUL.txt", "fallback"), "NUL_.txt");
        assert_eq!(sanitize_folder_segment("con.mp3", "fallback"), "con_.mp3");
    }

    #[test]
    fn apply_moved_path_map_handles_windows_case_and_slashes() {
        let mut pls = vec![MusicPlaylist {
            id: "p1".into(),
            name: "Mix".into(),
            track_paths: vec![if cfg!(windows) { "c:/music/Track.mp3".into() } else { "/music/Track.mp3".into() }],
            online_tracks: vec![],
        }];
        let mut favs = vec![if cfg!(windows) { "c:\\music\\Track.mp3".into() } else { "/music/Track.mp3".into() }];
        let mut hist = vec![];
        let mut stats = vec![];
        let mut map = HashMap::new();
        map.insert(
            if cfg!(windows) { "C:\\Music\\Track.mp3".into() } else { "/music/Track.mp3".into() },
            if cfg!(windows) { "C:\\Music\\Artist\\Album\\Track.mp3".into() } else { "/music/Artist/Album/Track.mp3".into() },
        );
        apply_moved_path_map(&map, &mut pls, &mut favs, &mut hist, &mut stats);
        let expected = if cfg!(windows) { "C:\\Music\\Artist\\Album\\Track.mp3" } else { "/music/Artist/Album/Track.mp3" };
        assert_eq!(pls[0].track_paths[0], expected);
        assert_eq!(favs[0], expected);
    }

    #[test]
    fn m3u_import_supports_spotify_match_detects_sources_and_blocks_video_or_outside_paths() {
        let root = std::env::temp_dir().join(format!("ytdl_m3u_b2_in_{}", uuid::Uuid::new_v4()));
        let outside = std::env::temp_dir().join(format!("ytdl_m3u_b2_out_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&outside).unwrap();
        let ok_mp3 = root.join("ok.mp3");
        let vid_mp4 = root.join("clip.mp4");
        let out_mp3 = outside.join("secret.mp3");
        fs::write(&ok_mp3, b"ID3").unwrap();
        fs::write(&vid_mp4, b"mp4").unwrap();
        fs::write(&out_mp3, b"ID3").unwrap();

        let raw = format!(
            "#EXTM3U\n#PLAYLIST:Mix\nok.mp3\nclip.mp4\n{}\nspotify-match://Daft%20Punk%20-%20One%20More%20Time\nhttps://soundcloud.com/artist/track\nhttps://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT\n",
            out_mp3.display()
        );
        let parsed = parse_m3u_playlist_with_base(&raw, "fb", &[], Some(&root));
        assert_eq!(parsed.track_paths.len(), 1);
        assert!(parsed.track_paths[0].ends_with("ok.mp3"));
        assert_eq!(parsed.online_tracks.len(), 3);
        assert_eq!(parsed.online_tracks[0].source, "spotify");
        assert_eq!(parsed.online_tracks[1].source, "soundcloud");
        assert_eq!(parsed.online_tracks[2].source, "spotify");

        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&outside);
    }
}
