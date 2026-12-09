use lofty::picture::PictureType;
use lofty::prelude::*;
use lofty::probe::Probe;
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use crate::config::MusicPlaylist;
use crate::history::DownloadHistoryEntry;
use crate::lyrics::lrc_sidecar_path;
use crate::proxy_server::LocalMediaServer;
use crate::youtube::format_duration_seconds;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MediaLibraryTrack {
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

pub fn scan_music_library(music_dir: &Path, server: &LocalMediaServer) -> Vec<MediaLibraryTrack> {
    let mut files = Vec::new();
    collect_files_recursive(
        music_dir,
        &["mp3", "flac", "m4a", "opus", "ogg", "wav"],
        &mut files,
    );

    let mut tracks = Vec::new();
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
            .unwrap_or("track")
            .to_string();
        let fallback_title = path
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("Без названия")
            .to_string();
        let ext = path
            .extension()
            .and_then(|s| s.to_str())
            .unwrap_or("audio")
            .to_ascii_uppercase();

        let mut title = fallback_title;
        let mut artist = String::new();
        let mut album = String::new();
        let mut duration_seconds = 0;
        let mut cover_url = None;

        if let Ok(probe) = Probe::open(&path) {
            if let Ok(tagged) = probe.read() {
                duration_seconds = tagged.properties().duration().as_secs();
                if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
                    if let Some(t) = tag.title() {
                        if !t.trim().is_empty() {
                            title = t.trim().to_string();
                        }
                    }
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
                    if let Some(pic) = tag
                        .get_picture_type(PictureType::CoverFront)
                        .or_else(|| tag.pictures().first())
                    {
                        let mime = pic
                            .mime_type()
                            .map(|m| m.as_str().to_string())
                            .unwrap_or_else(|| "image/jpeg".to_string());
                        cover_url = Some(server.register_cover(
                            &path.to_string_lossy(),
                            mime,
                            pic.data().to_vec(),
                        ));
                    }
                }
            }
        }

        if artist.is_empty() {
            artist = "Локальная медиатека".to_string();
        }
        let lrc_sidecar = lrc_sidecar_path(&path);
        let has_lrc = lrc_sidecar.is_file();
        let lrc_path = if has_lrc {
            Some(lrc_sidecar.to_string_lossy().to_string())
        } else {
            None
        };
        let stream_url = server.register_file(path.clone());
        tracks.push(MediaLibraryTrack {
            id: hash_path_id(&path),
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
        });
    }

    tracks.sort_by(|a, b| b.modified_epoch.cmp(&a.modified_epoch));
    tracks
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
        fallback.to_string()
    } else {
        trimmed.to_string()
    }
}

pub fn smart_music_target_dir(music_root: &Path, artist: &str, album: &str) -> PathBuf {
    let artist_dir = sanitize_folder_segment(artist, "Неизвестный исполнитель");
    let album_dir = sanitize_folder_segment(album, "Синглы");
    music_root.join(artist_dir).join(album_dir)
}

fn find_unique_move_target(target_dir: &Path, file_name: &std::ffi::OsStr) -> PathBuf {
    let candidate = target_dir.join(file_name);
    if !candidate.exists() {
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
        if !alt.exists() {
            return alt;
        }
    }
    target_dir.join(format!("{stem}_{}", &uuid::Uuid::new_v4().to_string()[..6]))
}

pub fn move_track_with_lrc(src: &Path, target_dir: &Path) -> Result<PathBuf, String> {
    if !src.is_file() {
        return Err("Исходный трек не найден".into());
    }
    fs::create_dir_all(target_dir).map_err(|e| format!("Ошибка создания папки: {e}"))?;
    let canon_src_parent = src.parent().and_then(|p| p.canonicalize().ok());
    let canon_target = target_dir.canonicalize().ok();
    if canon_src_parent.is_some() && canon_src_parent == canon_target {
        return Ok(src.to_path_buf());
    }
    let fname = src
        .file_name()
        .ok_or_else(|| "Некорректное имя файла трека".to_string())?;
    let dest = find_unique_move_target(target_dir, fname);
    if fs::rename(src, &dest).is_err() {
        fs::copy(src, &dest).map_err(|e| format!("Не удалось переместить трек: {e}"))?;
        let _ = fs::remove_file(src);
    }
    let src_lrc = lrc_sidecar_path(src);
    if src_lrc.is_file() {
        let dest_lrc = lrc_sidecar_path(&dest);
        if !dest_lrc.exists() && fs::rename(&src_lrc, &dest_lrc).is_err() {
            let _ = fs::copy(&src_lrc, &dest_lrc);
            let _ = fs::remove_file(&src_lrc);
        }
    }
    Ok(dest)
}

pub fn reorganize_music_library(
    music_root: &Path,
    playlists: &mut [MusicPlaylist],
    favorites: &mut [String],
    history: &mut [DownloadHistoryEntry],
) -> Result<(usize, usize), String> {
    let mut files = Vec::new();
    collect_files_recursive(
        music_root,
        &["mp3", "flac", "m4a", "opus", "ogg", "wav"],
        &mut files,
    );
    let mut moved = 0usize;
    let total = files.len();

    for path in files {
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
        if let Ok(new_path) = move_track_with_lrc(&path, &target_dir) {
            if new_path != path {
                moved += 1;
                let new_str = new_path.to_string_lossy().to_string();
                for fav in favorites.iter_mut() {
                    if *fav == old_str {
                        *fav = new_str.clone();
                    }
                }
                for pl in playlists.iter_mut() {
                    for p in pl.track_paths.iter_mut() {
                        if *p == old_str {
                            *p = new_str.clone();
                        }
                    }
                }
                for h in history.iter_mut() {
                    if h.file_path == old_str {
                        h.file_path = new_str.clone();
                    }
                }
            }
        }
    }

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

        // Find matching .srt sidecars
        let mut sub_urls = Vec::new();
        if let (Some(parent), Some(stem)) = (path.parent(), path.file_stem().and_then(|s| s.to_str())) {
            if let Ok(rd) = fs::read_dir(parent) {
                for ent in rd.filter_map(Result::ok) {
                    let ep = ent.path();
                    if ep.extension().and_then(|e| e.to_str()).map(|e| e.eq_ignore_ascii_case("srt")).unwrap_or(false) {
                        let ename = ep.file_name().and_then(|s| s.to_str()).unwrap_or("");
                        let matches_stem = ename
                            .strip_prefix(stem)
                            .map(|rest| rest.starts_with('.'))
                            .unwrap_or(false);
                        if matches_stem {
                            sub_urls.push(server.register_file(ep));
                        }
                    }
                }
            }
        }

        let stream_url = server.register_file(path.clone());
        videos.push(MediaLibraryTrack {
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
}
