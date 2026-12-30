use serde::Serialize;
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use tauri::{AppHandle, Emitter, State};
use tokio::sync::{Mutex, Notify};

use crate::config::{
    apply_profile_backup, build_profile_backup, default_config_path, load_config, normalize_str_list,
    open_folder_in_os, resolve_item_output_dir, resolve_music_dir, resolve_video_dir, save_config,
    valid_themes, AppConfig, CustomEqPreset, MusicPlaylist, OnlineTrackBookmark, PlayStatEntry,
    ProfileBackup, SavedLanPeer, SubscribedChannel, DEFAULT_CUSTOM_PRESETS,
};
use crate::downloader::{
    apply_audio_tags_and_cover, fetch_metadata_with_po_token, fetch_playlist_entries_with_po_token,
    format_probe_error_short, run_download_task, DownloadProgressEvent,
    MetadataOverrides, PlaylistEntry, QueueItem, VideoMetadata,
};
use crate::history::{
    default_history_path, extract_canonical_media_key, find_existing_duplicate, load_history,
    normalize_history_audio, normalize_history_quality, record_completed_download, save_history,
    DownloadHistoryEntry,
};
use crate::lan_sync::{
    fetch_phone_lan_manifest, pull_tracks_from_phone_lan_selective, LanSyncManager, LanSyncManifest,
    LanSyncStateSnapshot,
};
use crate::library::{
    apply_moved_path_map, export_m3u8_content, parse_m3u_playlist_with_base,
    reorganize_music_library_detailed, sanitize_folder_segment, scan_music_library, MovedTrackRecord,
    scan_single_music_track, scan_video_library, MediaLibraryTrack,
};
use crate::lyrics::{resolve_lyrics_for_track, save_local_lrc, LyricsResponse};
use crate::media_controls::{remove_single_instance_port_file, MediaControlsBridge};
use crate::music_discovery::{
    fetch_album_profile, fetch_artist_profile, probe_track_sources,
    search_artist_from_spotify_url, search_music_unified, MusicAlbumProfile, MusicAlbumSummary,
    MusicArtistProfile, MusicArtistSummary, VerifiedTrackSource,
};
use crate::presets::{
    classify_url, is_audio_quality, normalize_cookies_browser, normalize_cookies_file,
    normalize_proxy_setting, parse_multiple_urls, validate_media_url, MediaUrlKind, AUDIO_ORIGINAL,
    QUALITY_MAX, VIDEO_QUALITIES,
};
use crate::proxy_server::LocalMediaServer;
use crate::runtime_bundle::{check_dependencies, update_ytdlp_binary, DependencyStatus};
use crate::soundcloud::{resolve_soundcloud_stream, search_soundcloud};
use crate::spotify::{
    fetch_spotify_collection, parse_spotify_target, resolve_matching_audio_source,
    search_spotify_catalog, SpotifyCollection,
};
use crate::updater::{
    cleanup_update_dir, download_release_exe, trusted_cached_update, verify_update_digest,
    spawn_self_update_helper_in_dir, staged_exe_path, updates_staging_dir,
    validate_pe_executable, MIN_VALID_EXE_BYTES,
};
use crate::youtube::{
    check_latest_github_release, clean_potok_seed_query, extract_youtube_video_id,
    fetch_channel_popular, fetch_channel_profile, fetch_ytmusic_radio_with_cookies,
    find_new_videos_since, pick_best_potok_seed_candidate, resolve_online_streams_with_options,
    search_youtube_authors, search_youtube_videos, search_ytmusic, test_network_proxy_connection,
    ChannelProfile, ChannelSearchEntry, ReleaseUpdateInfo, SearchResultEntry,
    DEFAULT_DESKTOP_REPO_SLUG,
};

#[derive(Debug, Clone, Serialize)]
pub struct LogEntry {
    pub id: u64,
    pub time: String,
    pub text: String,
    pub level: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct ToastEvent {
    pub id: u64,
    pub message: String,
    pub severity: String,
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct PreviewState {
    pub loading: bool,
    pub error: Option<String>,
    pub metadata: Option<VideoMetadata>,
    #[serde(skip)]
    pub spotify_collection: Option<SpotifyCollection>,
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct PromptState {
    pub open: bool,
    pub prompt_id: u64,
    pub urls: Vec<String>,
    pub title: String,
    pub subtitle: String,
    pub loading_formats: bool,
    pub probe_error: Option<String>,
    pub metadata: Option<VideoMetadata>,
    pub is_playlist: bool,
    pub loading_playlist: bool,
    pub playlist_loaded: bool,
    pub playlist_entries: Vec<PlaylistEntry>,
    #[serde(skip)]
    pub spotify_collection: Option<SpotifyCollection>,
}

#[derive(Debug, Clone, Serialize)]
pub struct SearchState {
    pub loading: bool,
    pub mode: String,         // "youtube" | "authors" | "music_all" | "music_tracks" | "music_artists" | "music_albums"
    pub music_source: String, // "all" | "ytmusic" | "soundcloud" | "spotify"
    pub query: String,
    pub error: Option<String>,
    pub videos: Vec<SearchResultEntry>,
    pub channels: Vec<ChannelSearchEntry>,
    pub spotify_collection: Option<SpotifyCollection>,
    pub music_artists: Vec<MusicArtistSummary>,
    pub music_albums: Vec<MusicAlbumSummary>,
}

impl Default for SearchState {
    fn default() -> Self {
        Self {
            loading: false,
            mode: "youtube".into(),
            music_source: "all".into(),
            query: String::new(),
            error: None,
            videos: Vec::new(),
            channels: Vec::new(),
            spotify_collection: None,
            music_artists: Vec::new(),
            music_albums: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct MusicArtistViewState {
    pub open: bool,
    pub loading: bool,
    pub error: Option<String>,
    pub summary: Option<MusicArtistSummary>,
    pub profile: Option<MusicArtistProfile>,
    pub selected_album: Option<MusicAlbumProfile>,
    pub album_loading: bool,
    pub album_error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct MusicSourceProbeState {
    pub open: bool,
    pub probe_id: u64,
    pub loading: bool,
    pub anchor: Option<SearchResultEntry>,
    pub candidates: Vec<VerifiedTrackSource>,
    pub spotify_metadata: Option<SearchResultEntry>,
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct ChannelViewState {
    pub open: bool,
    pub loading: bool,
    pub error: Option<String>,
    pub profile: Option<ChannelProfile>,
    pub popular_videos: Vec<SearchResultEntry>,
    pub popular_loading: bool,
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct SubscriptionsState {
    pub checking: bool,
    pub new_counts: HashMap<String, usize>,
    pub last_checked: Option<String>,
    pub last_summary: Option<String>,
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct PlayerModalState {
    pub open: bool,
    pub loading: bool,
    pub error: Option<String>,
    pub title: String,
    pub artist: String,
    pub url: String,
    pub thumbnail_url: Option<String>,
    pub stream_url: Option<String>,
    pub audio_stream_url: Option<String>,
    pub is_audio_only: bool,
    pub height: Option<u32>,
    pub fps: Option<f64>,
    pub subtitle_urls: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct UpdatesState {
    pub checking: bool,
    pub downloading: bool,
    pub download_percent: f32,
    pub downloaded_bytes: u64,
    pub total_bytes: u64,
    pub ready_version: Option<String>,
    pub staged_path: Option<String>,
    pub restart_prompt_open: bool,
    pub applying: bool,
    pub auto_triggered: bool,
    pub updating_ytdlp: bool,
    pub info: Option<ReleaseUpdateInfo>,
    pub error: Option<String>,
    pub ytdlp_message: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct ThemeOption {
    pub id: String,
    pub label: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct RuntimeSnapshot {
    pub version: u64,
    pub app_version: String,
    pub config: AppConfig,
    pub config_path: String,
    pub resolved_video_dir: String,
    pub resolved_music_dir: String,
    pub dependencies: DependencyStatus,
    pub themes: Vec<ThemeOption>,
    pub preview: PreviewState,
    pub prompt: PromptState,
    pub search: SearchState,
    pub channel: ChannelViewState,
    pub music_artist: MusicArtistViewState,
    pub music_probe: MusicSourceProbeState,
    pub subscriptions: SubscriptionsState,
    pub player: PlayerModalState,
    pub updates: UpdatesState,
    pub queue: Vec<QueueItem>,
    pub downloading: bool,
    pub overall_percent: f32,
    pub overall_label: String,
    pub logs: Vec<LogEntry>,
    pub toast: Option<ToastEvent>,
    pub music_library: Vec<MediaLibraryTrack>,
    pub video_library: Vec<MediaLibraryTrack>,
    pub download_history: Vec<DownloadHistoryEntry>,
    pub lan_sync: LanSyncStateSnapshot,
    pub last_moved_paths: HashMap<String, String>,
    #[serde(default)]
    pub last_moved_records: Vec<MovedTrackRecord>,
}

pub struct InnerState {
    pub version: u64,
    pub config: AppConfig,
    pub config_path: PathBuf,
    pub dependencies: DependencyStatus,
    pub preview: PreviewState,
    pub prompt: PromptState,
    pub search: SearchState,
    pub channel: ChannelViewState,
    pub music_artist: MusicArtistViewState,
    pub music_probe: MusicSourceProbeState,
    pub subscriptions: SubscriptionsState,
    pub player: PlayerModalState,
    pub updates: UpdatesState,
    pub queue: Vec<QueueItem>,
    pub next_item_id: u64,
    pub queue_dirty: bool,
    pub checking_music: bool,
    pub active_workers: usize,
    pub cancelling_all: bool,
    pub cancel_tokens: HashMap<u64, (Arc<Notify>, Arc<AtomicBool>)>,
    pub logs: Vec<LogEntry>,
    pub next_log_id: u64,
    pub toast: Option<ToastEvent>,
    pub next_toast_id: u64,
    pub music_library: Vec<MediaLibraryTrack>,
    pub video_library: Vec<MediaLibraryTrack>,
    pub download_history: Vec<DownloadHistoryEntry>,
    pub history_path: PathBuf,
    pub lan_sync: LanSyncManager,
    pub preview_seq: u64,
    pub search_seq: u64,
    pub channel_seq: u64,
    pub artist_seq: u64,
    pub album_seq: u64,
    pub player_seq: u64,
    pub music_scan_seq: u64,
    pub video_scan_seq: u64,
    pub last_moved_paths: HashMap<String, String>,
    pub last_moved_records: Vec<MovedTrackRecord>,
    pub app_handle: Option<AppHandle>,
}

fn section_matches(item_section: &str, filter: Option<&str>) -> bool {
    match filter.map(str::trim).filter(|s| !s.is_empty()) {
        None => true,
        Some(s) if s.eq_ignore_ascii_case("music") => item_section.eq_ignore_ascii_case("music"),
        Some(_) => !item_section.eq_ignore_ascii_case("music"),
    }
}

fn is_placeholder_album_label(s: &str) -> bool {
    let t = s.trim();
    t.is_empty()
        || t.eq_ignore_ascii_case("YouTube Music")
        || t.eq_ignore_ascii_case("SoundCloud")
        || t.eq_ignore_ascii_case("Spotify")
        || t.eq_ignore_ascii_case("Spotify Match")
}

fn audio_sponsorblock_enabled(categories: &str) -> bool {
    let norm = crate::presets::normalize_sponsorblock_categories(categories);
    let raw = norm.strip_prefix("mark:").unwrap_or(&norm);
    raw == "all" || raw == "music" || raw.split(',').any(|t| t == "music_offtopic")
}

impl InnerState {
    pub fn next_music_scan_seq(&mut self) -> u64 {
        self.music_scan_seq += 1;
        self.music_scan_seq
    }

    pub fn next_video_scan_seq(&mut self) -> u64 {
        self.video_scan_seq += 1;
        self.video_scan_seq
    }

    pub fn apply_music_library_scan(&mut self, seq: u64, music: Vec<MediaLibraryTrack>) {
        if self.music_scan_seq == seq {
            self.music_library = music;
        }
    }

    pub fn apply_video_library_scan(&mut self, seq: u64, video: Vec<MediaLibraryTrack>) {
        if self.video_scan_seq == seq {
            self.video_library = video;
        }
    }

    /// Checks queue and download history for duplicates when `skip_duplicates` is enabled
    /// unless `force` is true (e.g. retrying an entry directly from History).
    pub fn try_enqueue_item(&mut self, mut item: QueueItem, force: bool) -> bool {
        let mkey = extract_canonical_media_key(
            &item.url,
            item.title.as_deref(),
            item.artist.as_deref(),
        );
        let norm_q = normalize_history_quality(&item.quality);
        let norm_a = normalize_history_audio(&item.audio);
        let active_dup = self.queue.iter().any(|q| {
            (q.status == "pending" || q.status == "downloading")
                && q.section == item.section
                && normalize_history_quality(&q.quality) == norm_q
                && normalize_history_audio(&q.audio) == norm_a
                && extract_canonical_media_key(&q.url, q.title.as_deref(), q.artist.as_deref()) == mkey
        });
        if active_dup {
            return false;
        }
        if !force && self.config.skip_duplicates {
            if let Some(existing) = find_existing_duplicate(
                &self.download_history,
                &mkey,
                &item.section,
                &item.quality,
                &item.audio,
            ) {
                let label = item
                    .title
                    .as_deref()
                    .filter(|s| !s.is_empty())
                    .unwrap_or(&existing.title);
                self.add_log(format!("⏭ Пропущено (уже скачано): {label}"), "info");
                return false;
            }
        }
        let iid = self.next_item_id;
        self.next_item_id += 1;
        item.item_id = iid;
        // A Spotify collection can expand by cloning an existing job.
        item.resume_id = uuid::Uuid::new_v4().to_string();
        item.auto_fetch_lyrics = self.config.auto_fetch_lyrics && is_audio_quality(&item.quality);
        self.queue.push(item);
        self.queue_dirty = true;
        true
    }

    pub fn enqueue_single_music_item(
        &mut self,
        track: SearchResultEntry,
        q_fmt: &str,
        overrides: Option<MetadataOverrides>,
    ) -> bool {
        let m_dir = resolve_music_dir(&self.config).0;
        let eff_overrides = overrides.or_else(|| {
            if track.source == "spotify" {
                Some(MetadataOverrides {
                    title: Some(track.title.clone()),
                    artist: if track.artist.is_empty() {
                        None
                    } else {
                        Some(track.artist.clone())
                    },
                    album: if is_placeholder_album_label(&track.album) {
                        None
                    } else {
                        Some(track.album.clone())
                    },
                    cover_url: track.thumbnail_url.clone(),
                    ..Default::default()
                })
            } else {
                None
            }
        });
        let item = QueueItem {
            resume_id: String::new(),
            album_group: track.album.clone(),
            item_id: 0,
            url: track.url,
            section: "music".into(),
            source_label: match track.source.as_str() {
                "soundcloud" => "SoundCloud".into(),
                "spotify" => "Spotify".into(),
                _ => "YT Music".into(),
            },
            quality: q_fmt.to_string(),
            audio: AUDIO_ORIGINAL.to_string(),
            output_dir: m_dir.to_string_lossy().to_string(),
            format_suffix: None,
            title: Some(track.title),
            artist: Some(track.artist),
            thumbnail_url: track.thumbnail_url,
            duration_str: track.duration_label,
            status: "pending".into(),
            percent: Some(0.0),
            stage_label: "В очереди".into(),
            filename: None,
            error: None,
            download_subtitles: false,
            sponsorblock: self.config.sponsorblock_enabled && audio_sponsorblock_enabled(&self.config.sponsorblock_categories),
            auto_fetch_lyrics: self.config.auto_fetch_lyrics,
            metadata_overrides: eff_overrides,
            smart_folders: self.config.smart_folders,
            sponsorblock_categories: self.config.sponsorblock_categories.clone(),
            embed_chapters: self.config.embed_chapters,
            split_chapters: self.config.split_chapters,
            po_token: self.config.po_token.clone(),
        };
        self.try_enqueue_item(item, false)
    }

    pub fn bump(&mut self) {
        if self.queue_dirty {
            self.queue_dirty = false;
            #[cfg(not(test))]
            if crate::recovery::save(&self.config_path.with_file_name("pending-v1.json"), &self.queue).is_err() {
                eprintln!("Не удалось сохранить очередь");
                self.queue_dirty = true;
            }
        }
        self.version += 1;
        if let Some(ref handle) = self.app_handle {
            let _ = handle.emit("state-changed", self.version);
        }
    }

    pub fn bump_progress(&self, item_id: u64, percent: Option<f32>, stage_label: &str) {
        if let Some(ref handle) = self.app_handle {
            let total = self.queue.len().max(1);
            let sum_pct: f32 = self
                .queue
                .iter()
                .map(|q| match q.status.as_str() {
                    "done" | "cancelled" | "error" => 100.0,
                    _ => q.percent.unwrap_or(0.0).clamp(0.0, 100.0),
                })
                .sum();
            let active_count = self
                .queue
                .iter()
                .filter(|q| q.status == "pending" || q.status == "downloading")
                .count();
            let overall_pct = (sum_pct / total as f32).clamp(0.0, 100.0);
            let overall_lbl = if active_count > 0 {
                format!("Активных: {active_count} · {overall_pct:.0}%")
            } else {
                String::new()
            };
            let _ = handle.emit(
                "download-progress",
                serde_json::json!({
                    "item_id": item_id,
                    "percent": percent,
                    "stage_label": stage_label,
                    "overall_percent": overall_pct,
                    "overall_label": overall_lbl,
                }),
            );
        }
    }

    pub fn add_log(&mut self, text: impl Into<String>, level: &str) {
        self.next_log_id += 1;
        let now = chrono::Local::now().format("%H:%M:%S").to_string();
        self.logs.push(LogEntry {
            id: self.next_log_id,
            time: now,
            text: text.into(),
            level: level.to_string(),
        });
        if self.logs.len() > 250 {
            let drain = self.logs.len() - 250;
            self.logs.drain(0..drain);
        }
        self.bump();
    }

    pub fn notify(&mut self, msg: impl Into<String>, severity: &str) {
        self.next_toast_id += 1;
        let toast = ToastEvent {
            id: self.next_toast_id,
            message: msg.into(),
            severity: severity.to_string(),
        };
        if let Some(ref handle) = self.app_handle {
            let _ = handle.emit("app-toast", &toast);
        }
        self.toast = Some(toast);
        self.bump();
    }

    pub fn require_runtime_ready(&mut self) -> Result<(), String> {
        #[cfg(test)]
        let deps = if self.dependencies.bundle_error.is_some() && !self.dependencies.ok {
            self.dependencies.clone()
        } else {
            let live = check_dependencies();
            self.dependencies = live.clone();
            live
        };
        #[cfg(not(test))]
        let deps = {
            let live = check_dependencies();
            self.dependencies = live.clone();
            live
        };
        if !deps.ok {
            let msg = deps
                .bundle_error
                .clone()
                .unwrap_or_else(|| "Не найдены обязательные компоненты yt-dlp, ffmpeg или ffprobe.".into());
            self.notify(msg.clone(), "error");
            self.bump();
            return Err(msg);
        }
        Ok(())
    }

    pub fn snapshot(&self) -> RuntimeSnapshot {
        let (v_dir, _) = resolve_video_dir(&self.config);
        let (m_dir, _) = resolve_music_dir(&self.config);
        let total = self.queue.len();
        let active_or_pending = self
            .queue
            .iter()
            .any(|q| q.status == "pending" || q.status == "downloading");
        let overall_pct = if total == 0 {
            0.0
        } else {
            let sum: f32 = self
                .queue
                .iter()
                .map(|q| match q.status.as_str() {
                    "done" | "error" | "cancelled" => 100.0,
                    _ => q.percent.unwrap_or(0.0).clamp(0.0, 100.0),
                })
                .sum();
            (sum / (total as f32)).clamp(0.0, 100.0)
        };
        let done_cnt = self.queue.iter().filter(|q| q.status == "done").count();
        let err_cnt = self.queue.iter().filter(|q| q.status == "error").count();
        let cancel_cnt = self.queue.iter().filter(|q| q.status == "cancelled").count();
        let overall_label = if active_or_pending {
            format!("Загрузка... {overall_pct:.0}% ({done_cnt}/{total})")
        } else if total > 0 && err_cnt > 0 {
            format!("Завершено с ошибками: {done_cnt} готово, {err_cnt} с ошибкой")
        } else if total > 0 && cancel_cnt > 0 {
            if done_cnt > 0 {
                format!("Готово: {done_cnt} из {total} (отменено: {cancel_cnt})")
            } else {
                format!("Отменено ({cancel_cnt})")
            }
        } else if total > 0 {
            format!("Готово: {done_cnt} из {total}")
        } else {
            "Готов к загрузке".to_string()
        };

        RuntimeSnapshot {
            version: self.version,
            app_version: env!("CARGO_PKG_VERSION").to_string(),
            config: {
                let mut config=self.config.clone();
                for sub in &mut config.watched_music { sub.seen.clear(); }
                config
            },
            config_path: self.config_path.to_string_lossy().to_string(),
            resolved_video_dir: v_dir.to_string_lossy().to_string(),
            resolved_music_dir: m_dir.to_string_lossy().to_string(),
            dependencies: self.dependencies.clone(),
            themes: valid_themes()
                .iter()
                .map(|(id, label)| ThemeOption {
                    id: (*id).into(),
                    label: (*label).into(),
                })
                .collect(),
            preview: self.preview.clone(),
            prompt: self.prompt.clone(),
            search: self.search.clone(),
            channel: self.channel.clone(),
            music_artist: self.music_artist.clone(),
            music_probe: self.music_probe.clone(),
            subscriptions: self.subscriptions.clone(),
            player: self.player.clone(),
            updates: self.updates.clone(),
            queue: self.queue.clone(),
            downloading: active_or_pending,
            overall_percent: overall_pct,
            overall_label,
            logs: self.logs.clone(),
            toast: self.toast.clone(),
            music_library: self.music_library.iter().filter(|t| {
                !self.config.merged_tracks.get(&t.path).is_some_and(|(main,size,time)|
                    *size==t.size_bytes && *time==t.modified_epoch && self.music_library.iter().any(|m|m.path==*main))
            }).cloned().collect(),
            video_library: self.video_library.clone(),
            download_history: self.download_history.clone(),
            lan_sync: self.lan_sync.snapshot(),
            last_moved_paths: self.last_moved_paths.clone(),
            last_moved_records: self.last_moved_records.clone(),
        }
    }
}

#[derive(Clone)]
pub struct SharedBackend {
    pub inner: Arc<Mutex<InnerState>>,
    pub media_server: LocalMediaServer,
    pub queue_kick: Arc<Notify>,
    pub proxy_shared: Arc<std::sync::RwLock<String>>,
    pub minimize_to_tray_flag: Arc<AtomicBool>,
    pub media_keys_flag: Arc<AtomicBool>,
    pub exit_requested_flag: Arc<AtomicBool>,
    pub active_cancels: Arc<std::sync::Mutex<HashMap<u64, (Arc<Notify>, Arc<AtomicBool>)>>>,
    pub active_workers_atomic: Arc<AtomicUsize>,
    pub media_bridge: Arc<std::sync::RwLock<Option<MediaControlsBridge>>>,
    pub compact_restore_bounds: Arc<Mutex<Option<(f64, f64, i32, i32, bool)>>>,
}

impl SharedBackend {
    pub async fn shutdown_gracefully(&self) {
        self.exit_requested_flag.store(true, Ordering::SeqCst);
        remove_single_instance_port_file();
        {
            let mut st = self.inner.lock().await;
            st.cancelling_all = st.active_workers > 0;
            for (_, (notify, flag)) in &st.cancel_tokens {
                flag.store(true, Ordering::Relaxed);
                notify.notify_one();
            }
        }
        let deadline = std::time::Instant::now() + std::time::Duration::from_millis(1500);
        while std::time::Instant::now() < deadline {
            let active = {
                let st = self.inner.lock().await;
                st.active_workers
            };
            if active == 0 {
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(60)).await;
        }
        self.media_server.cleanup_hls_dir();
        if let Ok(g) = self.media_bridge.read() {
            if let Some(ref br) = *g {
                br.shutdown();
            }
        }
    }

    pub fn trigger_shutdown_nonblocking(&self) {
        self.exit_requested_flag.store(true, Ordering::SeqCst);
        remove_single_instance_port_file();
        if let Ok(cancels) = self.active_cancels.lock() {
            for (_, (notify, flag)) in cancels.iter() {
                flag.store(true, Ordering::Relaxed);
                notify.notify_one();
            }
        }
        if let Ok(mut st) = self.inner.try_lock() {
            st.cancelling_all = st.active_workers > 0;
            for (_, (notify, flag)) in &st.cancel_tokens {
                flag.store(true, Ordering::Relaxed);
                notify.notify_one();
            }
        }
        let deadline = std::time::Instant::now() + std::time::Duration::from_millis(800);
        while self.active_workers_atomic.load(Ordering::Relaxed) > 0
            && std::time::Instant::now() < deadline
        {
            std::thread::sleep(std::time::Duration::from_millis(40));
        }
        self.media_server.cleanup_hls_dir();
        if let Ok(g) = self.media_bridge.read() {
            if let Some(ref br) = *g {
                br.shutdown();
            }
        }
    }
}

fn is_pure_yt_playlist_url(raw: &str) -> bool {
    let low = raw.trim().to_ascii_lowercase();
    (low.contains("youtube.com/") || low.contains("youtu.be/"))
        && low.contains("list=")
        && !low.contains("v=")
        && !low.contains("youtu.be/")
}

fn apply_worker_finished_state(
    st: &mut InnerState,
    iid: u64,
    success: bool,
    cancelled: bool,
    file_path: Option<PathBuf>,
    error_message: Option<String>,
) {
    st.queue_dirty = true;
    st.cancel_tokens.remove(&iid);
    if st.active_workers > 0 {
        st.active_workers -= 1;
    }
    if st.active_workers == 0 {
        st.cancelling_all = false;
    }
    let mut completed_info: Option<(String, String, String, String, String, String, String, PathBuf)> = None;
    if let Some(q) = st.queue.iter_mut().find(|x| x.item_id == iid) {
        if cancelled {
            q.status = "cancelled".into();
            q.stage_label = "Отменено".into();
        } else if success {
            q.status = "done".into();
            q.percent = Some(100.0);
            q.stage_label = "Готово".into();
            if let Some(ref fp) = file_path {
                let fname = fp.file_name().and_then(|s| s.to_str()).map(str::to_string);
                q.filename = fname.clone();
                let rec_title = q
                    .metadata_overrides
                    .as_ref()
                    .and_then(|o| o.title.clone())
                    .or_else(|| q.title.clone())
                    .or(fname)
                    .unwrap_or_else(|| "Файл".into());
                let rec_artist = q
                    .metadata_overrides
                    .as_ref()
                    .and_then(|o| o.artist.clone())
                    .or_else(|| q.artist.clone())
                    .unwrap_or_default();
                let rec_album = q
                    .metadata_overrides
                    .as_ref()
                    .and_then(|o| o.album.clone())
                    .unwrap_or_default();
                completed_info = Some((
                    q.url.clone(),
                    rec_title,
                    rec_artist,
                    rec_album,
                    q.section.clone(),
                    q.quality.clone(),
                    q.audio.clone(),
                    fp.clone(),
                ));
            }
        } else {
            q.status = "error".into();
            q.stage_label = "Ошибка".into();
            q.error = error_message.clone();
        }
    }
    if let Some((u, t, a, al, sec, qual, aud, fp)) = completed_info {
        record_completed_download(&mut st.download_history, &u, &t, &a, &al, &sec, &qual, &aud, &fp);
        let _ = save_history(&st.download_history, Some(&st.history_path));
    }
    if success {
        let name = file_path
            .as_ref()
            .and_then(|p| p.file_name())
            .and_then(|s| s.to_str())
            .unwrap_or("файл");
        st.add_log(format!("Сохранено: {name}"), "success");
        st.notify(format!("Готово: {name}"), "success");
    } else if cancelled {
        st.add_log("Отменено: задача загрузки", "warn");
    } else {
        let err_msg = error_message.unwrap_or_else(|| "Ошибка загрузки".into());
        let dup = st
            .logs
            .last()
            .map(|l| l.level == "error" && l.text == err_msg)
            .unwrap_or(false);
        if !dup {
            st.add_log(err_msg, "error");
        }
    }
    st.bump();
}

impl SharedBackend {
    pub async fn new() -> Result<Self, String> {
        #[cfg(test)]
        let (cfg_path, history_path) = {
            let td = std::env::temp_dir().join(format!("ytdl_test_backend_{}", uuid::Uuid::new_v4()));
            let _ = std::fs::create_dir_all(&td);
            (td.join("config.json"), td.join("download_history.json"))
        };
        #[cfg(not(test))]
        let (cfg_path, history_path) = (default_config_path(), default_history_path());
        let (cfg, warn) = load_config(Some(&cfg_path));
        let download_history = load_history(Some(&history_path));
        let deps = check_dependencies();

        let minimize_to_tray_flag = Arc::new(AtomicBool::new(cfg.minimize_to_tray));
        let media_keys_flag = Arc::new(AtomicBool::new(cfg.media_keys_enabled));
        let exit_requested_flag = Arc::new(AtomicBool::new(false));
        let lan_sync = LanSyncManager::new();

        let proxy_shared = Arc::new(std::sync::RwLock::new(cfg.proxy.clone()));
        let proxy_getter_clone = proxy_shared.clone();
        let media_server = LocalMediaServer::start(move || {
            proxy_getter_clone
                .read()
                .map(|s| s.clone())
                .unwrap_or_else(|_| "auto".to_string())
        })
        .await?;

        let (v_dir, v_warn) = resolve_video_dir(&cfg);
        let (m_dir, m_warn) = resolve_music_dir(&cfg);
        let m_lib = scan_music_library(&m_dir, &media_server);
        let v_lib = scan_video_library(&v_dir, &media_server);

        let mut restored = crate::recovery::load(&cfg_path.with_file_name("pending-v1.json"));
        restored.retain(|q| validate_download_url(&q.url).is_ok());
        let next_id = restored.iter().map(|q|q.item_id).max().unwrap_or(0)+1;
        let mut inner = InnerState {
            version: 1,
            config: cfg,
            config_path: cfg_path,
            dependencies: deps.clone(),
            preview: PreviewState::default(),
            prompt: PromptState::default(),
            search: SearchState::default(),
            channel: ChannelViewState::default(),
            music_artist: MusicArtistViewState::default(),
            music_probe: MusicSourceProbeState::default(),
            subscriptions: SubscriptionsState::default(),
            player: PlayerModalState::default(),
            updates: UpdatesState::default(),
            queue: restored,
            next_item_id: next_id,
            queue_dirty: false,
            checking_music:false,
            active_workers: 0,
            cancelling_all: false,
            cancel_tokens: HashMap::new(),
            logs: Vec::new(),
            next_log_id: 0,
            toast: None,
            next_toast_id: 0,
            music_library: m_lib,
            video_library: v_lib,
            download_history,
            history_path,
            lan_sync,
            preview_seq: 0,
            search_seq: 0,
            channel_seq: 0,
            artist_seq: 0,
            album_seq: 0,
            player_seq: 0,
            music_scan_seq: 0,
            video_scan_seq: 0,
            last_moved_paths: HashMap::new(),
            last_moved_records: Vec::new(),
            app_handle: None,
        };
        if !deps.ok {
            let msg = deps
                .bundle_error
                .clone()
                .unwrap_or_else(|| "Не найдены обязательные компоненты yt-dlp, ffmpeg или ffprobe.".into());
            inner.add_log(msg.clone(), "error");
            inner.notify(msg, "error");
        }
        if let Some(w) = warn {
            inner.add_log(w, "warn");
        }
        if let Some(w) = v_warn {
            inner.add_log(w, "warn");
        }
        if let Some(w) = m_warn {
            inner.add_log(w, "warn");
        }
        inner.add_log(
            format!("Rust-ядро запущено · Медиатека: {} треков, {} видео", inner.music_library.len(), inner.video_library.len()),
            "success",
        );

        let backend = Self {
            inner: Arc::new(Mutex::new(inner)),
            media_server,
            queue_kick: Arc::new(Notify::new()),
            proxy_shared,
            minimize_to_tray_flag,
            media_keys_flag,
            exit_requested_flag,
            active_cancels: Arc::new(std::sync::Mutex::new(HashMap::new())),
            active_workers_atomic: Arc::new(AtomicUsize::new(0)),
            media_bridge: Arc::new(std::sync::RwLock::new(None)),
            compact_restore_bounds: Arc::new(Mutex::new(None)),
        };

        backend.spawn_queue_dispatcher();
        #[cfg(not(test))]
        {
            backend.spawn_subscription_scheduler();
            backend.spawn_auto_update_checker();
        }
        Ok(backend)
    }

    pub fn spawn_queue_dispatcher(&self) {
        let this = self.clone();
        tokio::spawn(async move {
            loop {
                this.queue_kick.notified().await;
                loop {
                    if this.exit_requested_flag.load(Ordering::SeqCst) { return; }
                    let mut next_job: Option<(QueueItem, String, String, Option<String>, Arc<Notify>, Arc<AtomicBool>)> = None;
                    {
                        let mut st = this.inner.lock().await;
                        if st.cancelling_all || st.updates.updating_ytdlp {
                            break;
                        }
                        if !st.dependencies.ok {
                            if st.queue.iter().any(|q| q.status == "pending") {
                                let msg = st
                                    .dependencies
                                    .bundle_error
                                    .clone()
                                    .unwrap_or_else(|| "Не найдены обязательные компоненты yt-dlp, ffmpeg или ffprobe.".into());
                                st.add_log(msg.clone(), "error");
                                st.notify(msg, "error");
                                st.bump();
                            }
                            break;
                        }
                        let max_c = st.config.max_concurrent.clamp(1, 4);
                        if st.active_workers >= max_c {
                            break;
                        }
                        if let Some(pos) = st.queue.iter().position(|q| q.status == "pending") {
                            st.active_workers += 1;
                            st.queue[pos].status = "downloading".into();
                            st.queue[pos].stage_label = "Подготовка...".into();
                            let item = st.queue[pos].clone();
                            let cancel_notify = Arc::new(Notify::new());
                            let cancel_flag = Arc::new(AtomicBool::new(false));
                            st.cancel_tokens
                                .insert(item.item_id, (cancel_notify.clone(), cancel_flag.clone()));
                            this.active_workers_atomic.fetch_add(1, Ordering::Relaxed);
                            if let Ok(mut ac) = this.active_cancels.lock() {
                                ac.insert(item.item_id, (cancel_notify.clone(), cancel_flag.clone()));
                            }
                            let px = st.config.proxy.clone();
                            let cb = st.config.cookies_browser.clone();
                            let cf = st.config.cookies_file.clone();
                            st.bump();
                            next_job = Some((item, px, cb, cf, cancel_notify, cancel_flag));
                        }
                    }

                    let Some((mut item, proxy, cb, cf, cancel_notify, cancel_flag)) = next_job else {
                        break;
                    };

                    let worker_this = this.clone();
                    tokio::spawn(async move {
                        let iid = item.item_id;
                        let item_is_audio = is_audio_quality(&item.quality);

                        // If URL is a Spotify track or match URL, resolve actual full audio track on YT Music / SoundCloud first
                        let mut spotify_failed: Option<String> = None;
                        if (classify_url(&item.url) == MediaUrlKind::Spotify
                            || item.url.starts_with("spotify-match://"))
                            && !cancel_flag.load(Ordering::Relaxed)
                        {
                            let prev_ov = item.metadata_overrides.clone();
                            let expected_title = item
                                .title
                                .clone()
                                .or_else(|| prev_ov.as_ref().and_then(|o| o.title.clone()))
                                .unwrap_or_default();
                            let expected_artist = item
                                .artist
                                .clone()
                                .or_else(|| prev_ov.as_ref().and_then(|o| o.artist.clone()))
                                .unwrap_or_default();
                            let mut resolved_cover = item
                                .thumbnail_url
                                .clone()
                                .or_else(|| prev_ov.as_ref().and_then(|o| o.cover_url.clone()));
                            let mut resolved_title = expected_title;
                            let mut resolved_artist = expected_artist;
                            let mut resolved_album = prev_ov.as_ref().and_then(|o| o.album.clone());
                            let mut expected_dur = 0;

                            let cancel_wait = cancel_notify.clone();
                            tokio::select! {
                                _ = cancel_wait.notified() => {}
                                _ = async {
                                    if classify_url(&item.url) == MediaUrlKind::Spotify {
                                        match fetch_spotify_collection(&item.url, &proxy).await {
                                            Ok(col) => {
                                                if col.tracks.len() > 1 {
                                                    let mut st = worker_this.inner.lock().await;
                                                    let mut added_extra = 0usize;
                                                    for extra_tr in col.tracks.iter().skip(1) {
                                                        let mut extra = item.clone();
                                                        extra.url = extra_tr.url.clone();
                                                        extra.title = Some(extra_tr.title.clone());
                                                        extra.artist = if extra_tr.artist.is_empty() {
                                                            None
                                                        } else {
                                                            Some(extra_tr.artist.clone())
                                                        };
                                                        extra.thumbnail_url = extra_tr.thumbnail_url.clone();
                                                        extra.duration_str = extra_tr.duration_label.clone();
                                                        extra.status = "pending".into();
                                                        extra.percent = Some(0.0);
                                                        extra.stage_label = "В очереди".into();
                                                        extra.filename = None;
                                                        extra.error = None;
                                                        extra.metadata_overrides = Some(MetadataOverrides {
                                                            title: Some(extra_tr.title.clone()),
                                                            artist: if extra_tr.artist.is_empty() {
                                                                None
                                                            } else {
                                                                Some(extra_tr.artist.clone())
                                                            },
                                                            album: if is_placeholder_album_label(&extra_tr.album) {
                                                                None
                                                            } else {
                                                                Some(extra_tr.album.clone())
                                                            },
                                                            cover_url: extra_tr.thumbnail_url.clone(),
                                                            ..Default::default()
                                                        });
                                                        if st.try_enqueue_item(extra, false) {
                                                            added_extra += 1;
                                                        }
                                                    }
                                                    if added_extra > 0 {
                                                        st.add_log(
                                                            format!("Spotify: добавлено ещё {added_extra} трек(ов) из коллекции в очередь"),
                                                            "info",
                                                        );
                                                        st.bump();
                                                        worker_this.queue_kick.notify_one();
                                                    }
                                                }
                                                if let Some(t0) = col.tracks.first() {
                                                    if resolved_title.is_empty() {
                                                        resolved_title = t0.title.clone();
                                                    }
                                                    if resolved_artist.is_empty() {
                                                        resolved_artist = t0.artist.clone();
                                                    }
                                                    if resolved_album.is_none() && !t0.album.is_empty() {
                                                        resolved_album = Some(t0.album.clone());
                                                    }
                                                    if resolved_cover.is_none() {
                                                        resolved_cover = t0.thumbnail_url.clone();
                                                    }
                                                    expected_dur = t0.duration_seconds;
                                                    if col.tracks.len() > 1 {
                                                        let mut st = worker_this.inner.lock().await;
                                                        if let Some(q0) = st.queue.iter_mut().find(|q| q.item_id == iid) {
                                                            q0.url = t0.url.clone();
                                                            q0.title = Some(t0.title.clone());
                                                            q0.artist = if t0.artist.is_empty() {
                                                                None
                                                            } else {
                                                                Some(t0.artist.clone())
                                                            };
                                                            if q0.thumbnail_url.is_none() {
                                                                q0.thumbnail_url = t0.thumbnail_url.clone();
                                                            }
                                                            st.queue_dirty = true;
                                                            st.bump();
                                                        }
                                                    }
                                                }
                                            }
                                            Err(e) => {
                                                if resolved_title.trim().is_empty() {
                                                    spotify_failed = Some(e);
                                                    return;
                                                }
                                            }
                                        }
                                    }

                                    if resolved_title.trim().is_empty() {
                                        spotify_failed = Some("Не удалось получить название трека Spotify.".into());
                                        return;
                                    }

                                    if cancel_flag.load(Ordering::Relaxed) {
                                        return;
                                    }

                                    match resolve_matching_audio_source(
                                        &resolved_title,
                                        &resolved_artist,
                                        expected_dur,
                                        &proxy,
                                        &cb,
                                        cf.as_deref(),
                                    )
                                    .await
                                    {
                                        Ok((matched, mut overrides)) => {
                                            item.url = matched.url;
                                            overrides.album = overrides.album.or(resolved_album);
                                            overrides.cover_url = overrides.cover_url.or(resolved_cover);
                                            if let Some(prev) = prev_ov {
                                                overrides.title = overrides.title.or(prev.title);
                                                overrides.artist = overrides.artist.or(prev.artist);
                                                overrides.genre = overrides.genre.or(prev.genre);
                                                overrides.year = overrides.year.or(prev.year);
                                                overrides.track_number = overrides.track_number.or(prev.track_number);
                                            }
                                            item.metadata_overrides = Some(overrides);
                                            let mut st = worker_this.inner.lock().await;
                                            st.add_log(
                                                format!("Spotify → найден оригинал: {} — {}", resolved_artist, resolved_title),
                                                "info",
                                            );
                                        }
                                        Err(e) => {
                                            spotify_failed = Some(e);
                                        }
                                    }
                                } => {}
                            }
                        }

                        let (success, cancelled, file_path, error_message) = if cancel_flag.load(Ordering::Relaxed) {
                            (false, true, None, None)
                        } else if let Some(err_msg) = spotify_failed {
                            (false, false, None, Some(err_msg))
                        } else {
                            let inner_arc = worker_this.inner.clone();
                            let handle = tokio::runtime::Handle::current();
                            let (fin_tx, fin_rx) =
                                tokio::sync::oneshot::channel::<(bool, bool, Option<PathBuf>, Option<String>)>();
                            let fin_tx = Arc::new(std::sync::Mutex::new(Some(fin_tx)));
                            let fin_tx_cb = fin_tx.clone();
                            let cancel_flag_run = cancel_flag.clone();
                            run_download_task(
                                item.clone(),
                                proxy,
                                cb,
                                cf,
                                cancel_notify,
                                cancel_flag,
                                worker_this.exit_requested_flag.clone(),
                                move |ev| match ev {
                                    DownloadProgressEvent::Progress {
                                        percent,
                                        speed,
                                        eta,
                                        stage_label,
                                    } => {
                                        let inner_arc2 = inner_arc.clone();
                                        handle.spawn(async move {
                                            let mut st = inner_arc2.lock().await;
                                            if let Some(q) = st.queue.iter_mut().find(|x| x.item_id == iid) {
                                                if q.status != "downloading" {
                                                    return;
                                                }
                                                if let Some(p) = percent {
                                                    let cur = q.percent.unwrap_or(0.0);
                                                    if p >= cur {
                                                        q.percent = Some(p);
                                                    }
                                                }
                                                if !speed.is_empty() || !eta.is_empty() {
                                                    let mut parts = vec![stage_label];
                                                    if !speed.is_empty() {
                                                        parts.push(speed);
                                                    }
                                                    if !eta.is_empty() {
                                                        parts.push(format!("ETA {eta}"));
                                                    }
                                                    q.stage_label = parts.join(" · ");
                                                } else {
                                                    q.stage_label = stage_label;
                                                }
                                                let q_pct = q.percent;
                                                let q_lbl = q.stage_label.clone();
                                                st.bump_progress(iid, q_pct, &q_lbl);
                                            }
                                        });
                                    }
                                    DownloadProgressEvent::Log { text, level } => {
                                        let inner_arc2 = inner_arc.clone();
                                        handle.spawn(async move {
                                            let mut st = inner_arc2.lock().await;
                                            st.add_log(text, &level);
                                        });
                                    }
                                    DownloadProgressEvent::Finished {
                                        success,
                                        cancelled,
                                        file_path,
                                        error_message,
                                    } => {
                                        if let Ok(mut guard) = fin_tx_cb.lock() {
                                            if let Some(tx) = guard.take() {
                                                let _ = tx.send((success, cancelled, file_path, error_message));
                                            }
                                        }
                                    }
                                },
                            )
                            .await;
                            fin_rx.await.unwrap_or_else(|_| {
                                (
                                    false,
                                    cancel_flag_run.load(Ordering::Relaxed),
                                    None,
                                    Some("Задача загрузки завершилась неожиданно".into()),
                                )
                            })
                        };

                        if let Ok(mut ac) = worker_this.active_cancels.lock() {
                            ac.remove(&iid);
                        }
                        let (v_dir, m_dir, scan_seq) = {
                            let mut st = worker_this.inner.lock().await;
                            apply_worker_finished_state(
                                &mut st,
                                iid,
                                success,
                                cancelled && !worker_this.exit_requested_flag.load(Ordering::SeqCst),
                                file_path,
                                error_message,
                            );
                            let seq = if item_is_audio {
                                st.next_music_scan_seq()
                            } else {
                                st.next_video_scan_seq()
                            };
                            (resolve_video_dir(&st.config).0, resolve_music_dir(&st.config).0, seq)
                        };
                        let _ = worker_this.active_workers_atomic.fetch_update(
                            Ordering::Relaxed,
                            Ordering::Relaxed,
                            |v| Some(v.saturating_sub(1)),
                        );

                        let srv_scan = worker_this.media_server.clone();
                        let scanned = tokio::task::spawn_blocking(move || {
                            if item_is_audio {
                                (Some(scan_music_library(&m_dir, &srv_scan)), None)
                            } else {
                                (None, Some(scan_video_library(&v_dir, &srv_scan)))
                            }
                        })
                        .await
                        .unwrap_or((None, None));

                        {
                            let mut st = worker_this.inner.lock().await;
                            if let Some(m) = scanned.0 {
                                st.apply_music_library_scan(scan_seq, m);
                            }
                            if let Some(v) = scanned.1 {
                                st.apply_video_library_scan(scan_seq, v);
                            }
                            if st.active_workers == 0 {
                                st.cancelling_all = false;
                            }
                            st.bump();
                        }
                        worker_this.queue_kick.notify_one();
                    });
                }
            }
        });
    }

    pub fn spawn_subscription_scheduler(&self) {
        let this = self.clone();
        tokio::spawn(async move {
            let mut last_music:Option<std::time::Instant>=None;
            let mut last_check: Option<std::time::Instant> = None;
            loop {
                tokio::time::sleep(std::time::Duration::from_secs(60)).await;
                let (should_run, interval_secs) = {
                    let st = this.inner.lock().await;
                    let iv = (st.config.auto_check_interval_hours.max(1) as u64) * 3600;
                    let ready = st.config.auto_check_subscriptions
                        && !st.config.subscribed_channels.is_empty()
                        && !st.subscriptions.checking;
                    (ready, iv)
                };
                if this.exit_requested_flag.load(Ordering::SeqCst) { return; }
                let should_update={
                    let st=this.inner.lock().await;
                    st.config.auto_engine && st.active_workers==0 && !st.updates.updating_ytdlp
                        && epoch_now().saturating_sub(st.config.engine_checked)>=86400
                };
                if should_update { start_engine_update(&this,true).await.ok(); }
                if last_music.map_or(true,|t|t.elapsed().as_secs()>=interval_secs) {
                    if !this.inner.lock().await.config.watched_music.is_empty(){
                        last_music=Some(std::time::Instant::now());
                        if let Err(e)=sync_watched(&this).await { this.inner.lock().await.add_log(e,"warn"); }
                    }
                }
                if should_run
                    && last_check
                        .map(|t| t.elapsed().as_secs() >= interval_secs)
                        .unwrap_or(true)
                {
                    last_check = Some(std::time::Instant::now());
                    let _ = this.check_subscriptions_internal().await;
                }
            }
        });
    }

    pub async fn check_subscriptions_internal(&self) -> Result<String, String> {
        let (channels, proxy, v_dir, v_audio, global_auto_dl) = {
            let mut st = self.inner.lock().await;
            if st.subscriptions.checking {
                return Ok("Проверка подписок уже идёт".into());
            }
            st.subscriptions.checking = true;
            st.bump();
            let (vd, _) = resolve_video_dir(&st.config);
            (
                st.config.subscribed_channels.clone(),
                st.config.proxy.clone(),
                vd,
                st.config.video_audio.clone(),
                st.config.auto_download_subscriptions,
            )
        };

        let mut total_new = 0usize;
        let mut updated_channels = Vec::new();
        let mut new_counts = HashMap::new();
        let mut to_enqueue = Vec::new();

        for mut ch in channels {
            let dummy = ChannelSearchEntry {
                channel_id: ch.channel_id.clone(),
                title: ch.title.clone(),
                handle: ch.handle.clone(),
                subscriber_count_text: ch.subscriber_count_text.clone(),
                description: String::new(),
                avatar_url: ch.avatar_url.clone(),
                banner_url: ch.banner_url.clone(),
                is_verified: ch.is_verified,
            };
            if let Ok(prof) = fetch_channel_profile(&dummy, &proxy).await {
                if let Some(first) = prof.latest_videos.first() {
                    if ch.last_seen_video_id.is_some() {
                        let new_vids =
                            find_new_videos_since(&prof.latest_videos, ch.last_seen_video_id.as_deref(),
                                    if prof.latest_videos.iter().any(|v| Some(&v.id)==ch.last_seen_video_id.as_ref()) {
                                        prof.latest_videos.len()
                                    } else { 3 });
                        if !new_vids.is_empty() {
                            total_new += new_vids.len();
                            new_counts.insert(ch.channel_id.clone(), new_vids.len());
                            if ch.auto_download || global_auto_dl {
                                for v in &new_vids {
                                    to_enqueue.push(v.clone());
                                }
                            }
                        }
                    }
                    ch.last_seen_video_id = Some(first.id.clone());
                }
            }
            updated_channels.push(ch);
        }

        let summary = if total_new > 0 {
            format!("Найдено новых видео в подписках: {total_new}")
        } else {
            "Новых видео по подписках не найдено".to_string()
        };

        {
            let mut st = self.inner.lock().await;
            let seen_by_id: HashMap<String, Option<String>> = updated_channels
                .into_iter()
                .map(|c| (c.channel_id, c.last_seen_video_id))
                .collect();
            for ch in st.config.subscribed_channels.iter_mut() {
                if let Some(seen) = seen_by_id.get(&ch.channel_id) {
                    if seen.is_some() {
                        ch.last_seen_video_id = seen.clone();
                    }
                }
            }
            st.subscriptions.checking = false;
            st.subscriptions.new_counts = new_counts;
            st.subscriptions.last_checked = Some(chrono::Local::now().format("%H:%M").to_string());
            st.subscriptions.last_summary = Some(summary.clone());

            let dl_subs = st.config.download_subtitles;
            let sb_on = st.config.sponsorblock_enabled;
            let def_v_quality = st
                .config
                .video_formats
                .iter()
                .find(|q| !is_audio_quality(q))
                .cloned()
                .unwrap_or_else(|| QUALITY_MAX.to_string());
            for v in to_enqueue {
                let out_dir = resolve_item_output_dir(&v_dir, &def_v_quality);
                let item = QueueItem {
                    resume_id: String::new(),
                    album_group: String::new(),
                    item_id: 0,
                    url: v.url,
                    section: "video".into(),
                    source_label: "Подписка".into(),
                    quality: def_v_quality.clone(),
                    audio: v_audio.clone(),
                    output_dir: out_dir.to_string_lossy().to_string(),
                    format_suffix: None,
                    title: Some(v.title),
                    artist: Some(v.artist),
                    thumbnail_url: v.thumbnail_url,
                    duration_str: v.duration_label,
                    status: "pending".into(),
                    percent: Some(0.0),
                    stage_label: "В очереди (подписка)".into(),
                    filename: None,
                    error: None,
                    download_subtitles: dl_subs,
                    sponsorblock: sb_on,
                    auto_fetch_lyrics: false,
                    metadata_overrides: None,
                    smart_folders: false,
                    sponsorblock_categories: st.config.sponsorblock_categories.clone(),
                    embed_chapters: st.config.embed_chapters,
                    split_chapters: st.config.split_chapters,
                    po_token: st.config.po_token.clone(),
                };
                st.try_enqueue_item(item, false);
            }
            st.add_log(&summary, if total_new > 0 { "success" } else { "info" });
            if total_new > 0 {
                st.notify(&summary, "success");
            }
            st.bump();
            // The marker is durable only once the new work has been checkpointed.
            if !st.queue_dirty { let _=save_config(&st.config,Some(&st.config_path)); }
        }
        self.queue_kick.notify_one();
        Ok(summary)
    }
}

// ── Tauri Commands ─────────────────────────────────────────────────────────────

#[tauri::command]
pub async fn get_state(state: State<'_, SharedBackend>) -> Result<RuntimeSnapshot, String> {
    let st = state.inner.lock().await;
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn set_active_section(
    section: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    st.config.active_section = if section == "music" { "music".into() } else { "video".into() };
    let _ = save_config(&st.config, Some(&st.config_path));
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn save_settings(
    payload: serde_json::Value,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    if let Some(v) = payload.get("theme").and_then(|x| x.as_str()) {
        st.config.theme = v.to_string();
    }
    if let Some(v) = payload.get("video_dir") {
        st.config.video_dir = v.as_str().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string);
    }
    if let Some(v) = payload.get("music_dir") {
        st.config.music_dir = v.as_str().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string);
    }
    if let Some(v) = payload.get("max_concurrent").and_then(|x| x.as_u64()) {
        st.config.max_concurrent = (v as usize).clamp(1, 4);
    }
    if let Some(v) = payload.get("video_audio").and_then(|x| x.as_str()) {
        st.config.video_audio = v.to_string();
    }
    if let Some(v) = payload.get("default_video_format").and_then(|x| x.as_str()) {
        if VIDEO_QUALITIES.contains(&v) {
            st.config.video_formats = vec![v.to_string()];
        }
    }
    st.config.music_audio = AUDIO_ORIGINAL.to_string();
    if let Some(v) = payload.get("default_music_format").and_then(|x| x.as_str()) {
        st.config.default_music_format = v.to_string();
    }
    if let Some(v) = payload.get("proxy").and_then(|x| x.as_str()) {
        st.config.proxy = normalize_proxy_setting(Some(v));
    }
    if let Some(v) = payload.get("cookies_browser").and_then(|x| x.as_str()) {
        st.config.cookies_browser = normalize_cookies_browser(Some(v));
    }
    if let Some(v) = payload.get("cookies_file") {
        st.config.cookies_file = normalize_cookies_file(v.as_str());
    }
    if let Some(v) = payload.get("download_subtitles").and_then(|x| x.as_bool()) {
        st.config.download_subtitles = v;
    }
    if let Some(v) = payload.get("sponsorblock_enabled").and_then(|x| x.as_bool()) {
        st.config.sponsorblock_enabled = v;
    }
    if let Some(v) = payload.get("auto_check_subscriptions").and_then(|x| x.as_bool()) {
        st.config.auto_check_subscriptions = v;
    }
    if let Some(v) = payload.get("auto_check_interval_hours").and_then(|x| x.as_u64()) {
        st.config.auto_check_interval_hours = if v == 24 { 24 } else { 12 };
    }
    if let Some(v) = payload.get("auto_engine").and_then(|x| x.as_bool()) {
        st.config.auto_engine = v;
    }
    let old_auto_update = st.config.auto_update;
    if let Some(v) = payload.get("auto_download_subscriptions").and_then(|x| x.as_bool()) {
        st.config.auto_download_subscriptions = v;
    }
    if let Some(v) = payload.get("auto_update").and_then(|x| x.as_bool()) {
        st.config.auto_update = v;
    }
    if let Some(v) = payload.get("skip_duplicates").and_then(|x| x.as_bool()) {
        st.config.skip_duplicates = v;
    }
    if let Some(v) = payload.get("auto_fetch_lyrics").and_then(|x| x.as_bool()) {
        st.config.auto_fetch_lyrics = v;
    }
    if let Some(v) = payload.get("minimize_to_tray").and_then(|x| x.as_bool()) {
        st.config.minimize_to_tray = v;
    }
    if let Some(v) = payload.get("media_keys_enabled").and_then(|x| x.as_bool()) {
        st.config.media_keys_enabled = v;
    }
    if let Some(v) = payload.get("crossfade_seconds").and_then(|x| x.as_u64()) {
        st.config.crossfade_seconds = (v as u32).min(8);
    }
    if let Some(v) = payload.get("auto_mix_wave").and_then(|x| x.as_bool()) {
        st.config.auto_mix_wave = v;
    }
    if let Some(v) = payload.get("smart_folders").and_then(|x| x.as_bool()) {
        st.config.smart_folders = v;
    }
    if let Some(v) = payload.get("clipboard_watch").and_then(|x| x.as_bool()) {
        st.config.clipboard_watch = v;
    }
    if let Some(v) = payload.get("normalize_volume").and_then(|x| x.as_bool()) {
        st.config.normalize_volume = v;
    }
    if let Some(v) = payload.get("sponsorblock_categories").and_then(|x| x.as_str()) {
        st.config.sponsorblock_categories = crate::presets::normalize_sponsorblock_categories(v);
    }
    if let Some(v) = payload.get("embed_chapters").and_then(|x| x.as_bool()) {
        st.config.embed_chapters = v;
    }
    if let Some(v) = payload.get("split_chapters").and_then(|x| x.as_bool()) {
        st.config.split_chapters = v;
    }
    if let Some(v) = payload.get("po_token") {
        st.config.po_token = v.as_str().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string);
    }
    if let Some(v) = payload.get("video_quality_stream").and_then(|x| x.as_str()) {
        st.config.video_quality_stream = v.trim().to_string();
    }
    st.config = st.config.normalized();
    state
        .minimize_to_tray_flag
        .store(st.config.minimize_to_tray, Ordering::Relaxed);
    state
        .media_keys_flag
        .store(st.config.media_keys_enabled, Ordering::Relaxed);
    if let Ok(mut pg) = state.proxy_shared.write() {
        *pg = st.config.proxy.clone();
    }
    save_config(&st.config, Some(&st.config_path))?;

    let (vd, _) = resolve_video_dir(&st.config);
    let (md, _) = resolve_music_dir(&st.config);
    let should_kick_auto_update = !old_auto_update
        && st.config.auto_update
        && !st.updates.checking
        && !st.updates.downloading
        && st.updates.ready_version.is_none();
    let m_scan_seq = st.next_music_scan_seq();
    let v_scan_seq = st.next_video_scan_seq();
    drop(st);

    let srv_m = state.media_server.clone();
    let srv_v = state.media_server.clone();
    let (mus_res, vid_res) = tokio::join!(
        tokio::task::spawn_blocking(move || scan_music_library(&md, &srv_m)),
        tokio::task::spawn_blocking(move || scan_video_library(&vd, &srv_v)),
    );
    let mut st = state.inner.lock().await;
    if let Ok(m) = mus_res {
        st.apply_music_library_scan(m_scan_seq, m);
    }
    if let Ok(v) = vid_res {
        st.apply_video_library_scan(v_scan_seq, v);
    }
    st.notify("Настройки сохранены", "success");
    let snap = st.snapshot();
    drop(st);

    if should_kick_auto_update {
        let backend = state.inner().clone();
        tokio::spawn(async move {
            backend.check_and_auto_download(true).await;
        });
    }
    Ok(snap)
}

#[tauri::command]
pub async fn pick_folder(initial_dir: Option<String>) -> Result<Option<String>, String> {
    let picked = tokio::task::spawn_blocking(move || {
        let mut dlg = rfd::FileDialog::new();
        if let Some(ref d) = initial_dir {
            let p = PathBuf::from(d);
            if p.is_dir() {
                dlg = dlg.set_directory(p);
            }
        }
        dlg.pick_folder().map(|p| p.to_string_lossy().to_string())
    })
    .await
    .map_err(|e| e.to_string())?;
    Ok(picked)
}

#[tauri::command]
pub async fn pick_cookies_file() -> Result<Option<String>, String> {
    let picked = tokio::task::spawn_blocking(|| {
        rfd::FileDialog::new()
            .add_filter("Cookies (.txt)", &["txt"])
            .pick_file()
            .map(|p| p.to_string_lossy().to_string())
    })
    .await
    .map_err(|e| e.to_string())?;
    Ok(picked)
}

#[tauri::command]
pub async fn open_folder(kind: String, state: State<'_, SharedBackend>) -> Result<(), String> {
    let target = {
        let st = state.inner.lock().await;
        if kind == "music" {
            resolve_music_dir(&st.config).0
        } else {
            resolve_video_dir(&st.config).0
        }
    };
    open_folder_in_os(&target)
}

#[tauri::command]
pub async fn paste_clipboard() -> Result<String, String> {
    tokio::task::spawn_blocking(|| {
        let mut cb = arboard::Clipboard::new().map_err(|e| e.to_string())?;
        cb.get_text().map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn schedule_preview(raw_text: String, state: State<'_, SharedBackend>) -> Result<(), String> {
    {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
    }
    let urls = parse_multiple_urls(&raw_text);
    let first = match urls.first() {
        Some(u) if classify_url(u) != MediaUrlKind::Invalid => u.clone(),
        _ => {
            let mut st = state.inner.lock().await;
            st.preview_seq += 1;
            st.preview = PreviewState::default();
            st.bump();
            return Ok(());
        }
    };

    let (seq, proxy, cb, cf, po_token) = {
        let mut st = state.inner.lock().await;
        st.preview_seq += 1;
        st.preview = PreviewState {
            loading: true,
            error: None,
            metadata: None,
            spotify_collection: None,
        };
        st.bump();
        (
            st.preview_seq,
            st.config.proxy.clone(),
            st.config.cookies_browser.clone(),
            st.config.cookies_file.clone(),
            st.config.po_token.clone(),
        )
    };

    let backend = state.inner().clone();
    tokio::spawn(async move {
        let kind = classify_url(&first);
        let res: Result<(VideoMetadata, Option<SpotifyCollection>), String> = if kind == MediaUrlKind::Spotify {
            match fetch_spotify_collection(&first, &proxy).await {
                Ok(col) => {
                    let first_tr = col.tracks.first();
                    let meta = VideoMetadata {
                        url: first.clone(),
                        title: if col.kind == "track" {
                            col.title.clone()
                        } else {
                            format!("{} ({} треков)", col.title, col.tracks.len())
                        },
                        channel: col.subtitle.clone(),
                        duration_str: first_tr.map(|t| t.duration_label.clone()).unwrap_or_default(),
                        has_ru_audio: false,
                        has_original_audio: true,
                        max_height: None,
                        is_music: true,
                        available_audio_tracks: vec![],
                        available_video_qualities: vec![],
                        available_music_qualities: vec![
                            "audio_mp3".into(),
                            "audio_flac".into(),
                            "audio_m4a".into(),
                            "audio_opus".into(),
                            "audio_source".into(),
                        ],
                        video_format_notes: HashMap::new(),
                        music_format_notes: HashMap::new(),
                        source_kbps: 0,
                        formats_probed: true,
                        thumbnail_url: col.cover_url.clone(),
                    };
                    Ok((meta, Some(col)))
                }
                Err(e) => Err(e),
            }
        } else {
            fetch_metadata_with_po_token(&first, &proxy, &cb, cf.as_deref(), po_token.as_deref())
                .await
                .map(|m| (m, None))
        };

        let mut st = backend.inner.lock().await;
        if st.preview_seq != seq {
            return;
        }
        match res {
            Ok((meta, sp_col)) => {
                st.preview = PreviewState {
                    loading: false,
                    error: None,
                    metadata: Some(meta),
                    spotify_collection: sp_col,
                };
            }
            Err(e) => {
                st.preview = PreviewState {
                    loading: false,
                    error: Some(format_probe_error_short(&e)),
                    metadata: None,
                    spotify_collection: None,
                };
            }
        }
        st.bump();
    });
    Ok(())
}

#[tauri::command]
pub async fn open_download_prompt(
    raw_text: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
    }
    let urls = parse_multiple_urls(&raw_text);
    if urls.is_empty() {
        return Err("Вставьте ссылку на видео, трек или плейлист.".into());
    }
    for u in &urls {
        validate_media_url(u)?;
    }

    let first = urls[0].clone();
    let kind = classify_url(&first);
    let base_is_playlist = first.contains("list=")
        || first.contains("/playlist")
        || first.contains("/album")
        || first.contains("/sets/");

    let (prompt_id, proxy, cb, cf, po_token, existing_preview) = {
        let mut st = state.inner.lock().await;
        let cached = st
            .preview
            .metadata
            .clone()
            .filter(|m| m.url == first);
        let cached_sp = if cached.is_some() {
            st.preview.spotify_collection.clone()
        } else {
            None
        };
        let sp_entries: Vec<PlaylistEntry> = cached_sp
            .as_ref()
            .filter(|c| c.tracks.len() > 1)
            .map(|col| {
                col.tracks
                    .iter()
                    .map(|t| PlaylistEntry {
                        entry_id: t.id.clone(),
                        title: t.title.clone(),
                        url: t.url.clone(),
                        duration_str: t.duration_label.clone(),
                        channel: t.artist.clone(),
                    })
                    .collect()
            })
            .unwrap_or_default();
        let has_sp_playlist = !sp_entries.is_empty();
        st.prompt.prompt_id += 1;
        let pid = st.prompt.prompt_id;
        st.prompt = PromptState {
            open: true,
            prompt_id: pid,
            urls: urls.clone(),
            title: cached
                .as_ref()
                .map(|m| m.title.clone())
                .unwrap_or_else(|| first.clone()),
            subtitle: if urls.len() > 1 {
                format!("Выбрано ссылок: {}", urls.len())
            } else if let Some(ref m) = cached {
                m.channel.clone()
            } else {
                "Проверка доступных форматов...".into()
            },
            loading_formats: cached.is_none(),
            probe_error: None,
            metadata: cached,
            is_playlist: base_is_playlist || has_sp_playlist,
            loading_playlist: false,
            playlist_loaded: has_sp_playlist,
            playlist_entries: sp_entries,
            spotify_collection: cached_sp,
        };
        st.bump();
        (
            pid,
            st.config.proxy.clone(),
            st.config.cookies_browser.clone(),
            st.config.cookies_file.clone(),
            st.config.po_token.clone(),
            st.prompt.metadata.clone(),
        )
    };

    if existing_preview.is_none() {
        let backend = state.inner().clone();
        tokio::spawn(async move {
            let res = if kind == MediaUrlKind::Spotify {
                fetch_spotify_collection(&first, &proxy).await.map(|col| {
                    let meta = VideoMetadata {
                        url: first.clone(),
                        title: if col.kind == "track" {
                            col.title.clone()
                        } else {
                            format!("{} ({} треков)", col.title, col.tracks.len())
                        },
                        channel: col.subtitle.clone(),
                        duration_str: col
                            .tracks
                            .first()
                            .map(|t| t.duration_label.clone())
                            .unwrap_or_default(),
                        has_ru_audio: false,
                        has_original_audio: true,
                        max_height: None,
                        is_music: true,
                        available_audio_tracks: vec![],
                        available_video_qualities: vec![],
                        available_music_qualities: vec![
                            "audio_mp3".into(),
                            "audio_flac".into(),
                            "audio_m4a".into(),
                            "audio_opus".into(),
                            "audio_source".into(),
                        ],
                        video_format_notes: HashMap::new(),
                        music_format_notes: HashMap::new(),
                        source_kbps: 0,
                        formats_probed: true,
                        thumbnail_url: col.cover_url.clone(),
                    };
                    (meta, Some(col))
                })
            } else {
                fetch_metadata_with_po_token(&first, &proxy, &cb, cf.as_deref(), po_token.as_deref())
                    .await
                    .map(|m| (m, None))
            };

            let mut st = backend.inner.lock().await;
            if st.prompt.prompt_id != prompt_id || !st.prompt.open {
                return;
            }
            st.prompt.loading_formats = false;
            match res {
                Ok((meta, sp_col)) => {
                    st.prompt.title = meta.title.clone();
                    st.prompt.subtitle = meta.channel.clone();
                    st.prompt.metadata = Some(meta);
                    st.prompt.spotify_collection = sp_col.clone();
                    if let Some(col) = sp_col {
                        if col.tracks.len() > 1 {
                            st.prompt.is_playlist = true;
                            st.prompt.playlist_loaded = true;
                            st.prompt.playlist_entries = col
                                .tracks
                                .into_iter()
                                .map(|t| PlaylistEntry {
                                    entry_id: t.id,
                                    title: t.title,
                                    url: t.url,
                                    duration_str: t.duration_label,
                                    channel: t.artist,
                                })
                                .collect();
                        }
                    }
                }
                Err(e) => {
                    st.prompt.probe_error = Some(format_probe_error_short(&e));
                }
            }
            st.bump();
        });
    }

    let st = state.inner.lock().await;
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn load_prompt_playlist(state: State<'_, SharedBackend>) -> Result<(), String> {
    let (pid, first_url, proxy, cb, cf, po_token) = {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        if !st.prompt.open || st.prompt.urls.is_empty() {
            return Ok(());
        }
        st.prompt.loading_playlist = true;
        st.bump();
        (
            st.prompt.prompt_id,
            st.prompt.urls[0].clone(),
            st.config.proxy.clone(),
            st.config.cookies_browser.clone(),
            st.config.cookies_file.clone(),
            st.config.po_token.clone(),
        )
    };

    let backend = state.inner().clone();
    tokio::spawn(async move {
        let entries = if parse_spotify_target(&first_url).is_some()
            || classify_url(&first_url) == MediaUrlKind::Spotify
        {
            fetch_spotify_collection(&first_url, &proxy)
                .await
                .map(|col| {
                    col.tracks
                        .into_iter()
                        .map(|t| PlaylistEntry {
                            entry_id: t.id,
                            title: t.title,
                            url: t.url,
                            duration_str: t.duration_label,
                            channel: t.artist,
                        })
                        .collect()
                })
        } else {
            fetch_playlist_entries_with_po_token(
                &first_url,
                &proxy,
                &cb,
                cf.as_deref(),
                po_token.as_deref(),
            )
            .await
        };

        let mut st = backend.inner.lock().await;
        if st.prompt.prompt_id != pid {
            return;
        }
        st.prompt.loading_playlist = false;
        st.prompt.playlist_loaded = true;
        match entries {
            Ok(list) => st.prompt.playlist_entries = list,
            Err(e) => st.add_log(format!("Ошибка списка плейлиста: {e}"), "warn"),
        }
        st.bump();
    });
    Ok(())
}

#[tauri::command]
pub async fn close_prompt(state: State<'_, SharedBackend>) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.prompt.open = false;
    st.bump();
    Ok(())
}

fn validate_download_url(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.starts_with("spotify-match://") && !trimmed.chars().any(char::is_whitespace) {
        return Ok(trimmed.to_string());
    }
    validate_media_url(trimmed)
}

fn resolve_confirm_download_urls(
    selected_playlist_urls: Option<Vec<String>>,
    prompt_urls: &[String],
) -> Result<Vec<String>, String> {
    match selected_playlist_urls {
        Some(list) if list.is_empty() => Err("Выберите хотя бы один элемент плейлиста!".into()),
        Some(list) => {
            let mut validated = Vec::with_capacity(list.len() + prompt_urls.len().saturating_sub(1));
            for raw in list {
                validated.push(validate_download_url(&raw)?);
            }
            if prompt_urls.len() > 1 {
                for extra in &prompt_urls[1..] {
                    if let Ok(u) = validate_download_url(extra) {
                        if !validated.contains(&u) {
                            validated.push(u);
                        }
                    }
                }
            }
            Ok(validated)
        }
        None => Ok(prompt_urls.to_vec()),
    }
}

#[tauri::command]
pub async fn confirm_download(
    qualities: Vec<String>,
    audio: String,
    download_subtitles: bool,
    sponsorblock: bool,
    selected_playlist_urls: Option<Vec<String>>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    if qualities.is_empty() {
        return Err("Выберите хотя бы один формат!".into());
    }

    {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        let has_explicit_playlist = selected_playlist_urls.is_some();
        let mut urls = resolve_confirm_download_urls(selected_playlist_urls, &st.prompt.urls)?;
        let sp_tracks_by_url: HashMap<String, SearchResultEntry> = st
            .prompt
            .spotify_collection
            .as_ref()
            .map(|c| c.tracks.iter().map(|t| (t.url.clone(), t.clone())).collect())
            .unwrap_or_default();
        if !has_explicit_playlist {
            if let Some(ref col) = st.prompt.spotify_collection {
                if col.tracks.len() > 1 {
                    urls = col.tracks.iter().map(|t| t.url.clone()).collect();
                }
            } else if urls.len() == 1 && is_pure_yt_playlist_url(&urls[0]) {
                if !st.prompt.playlist_entries.is_empty() {
                    urls = st
                        .prompt
                        .playlist_entries
                        .iter()
                        .map(|e| e.url.clone())
                        .collect();
                } else {
                    return Err("Сначала нажмите «Загрузить список плейлиста» и выберите нужные видео.".into());
                }
            }
        }
        let pl_entries_by_url: HashMap<String, PlaylistEntry> = st
            .prompt
            .playlist_entries
            .iter()
            .map(|e| (e.url.clone(), e.clone()))
            .collect();
        let multi_video = qualities.iter().filter(|q| !is_audio_quality(q)).count() > 1;
        let v_dir = resolve_video_dir(&st.config).0;
        let m_dir = resolve_music_dir(&st.config).0;
        let meta_title = st.prompt.metadata.as_ref().map(|m| m.title.clone());
        let meta_artist = st.prompt.metadata.as_ref().map(|m| m.channel.clone());
        let meta_thumb = st.prompt.metadata.as_ref().and_then(|m| m.thumbnail_url.clone());

        let mut enqueued_cnt = 0usize;
        let mut skipped_dups = 0usize;
        for url in &urls {
            let sp_track = sp_tracks_by_url.get(url);
            let pl_entry = pl_entries_by_url.get(url);
            let use_prompt_meta = !has_explicit_playlist && urls.len() == 1 && !st.prompt.is_playlist;
            let item_title = sp_track
                .map(|t| t.title.clone())
                .or_else(|| pl_entry.map(|e| e.title.clone()))
                .or_else(|| if use_prompt_meta { meta_title.clone() } else { None });
            let item_artist = sp_track
                .map(|t| t.artist.clone())
                .filter(|s| !s.is_empty())
                .or_else(|| {
                    pl_entry
                        .map(|e| e.channel.clone())
                        .filter(|s| !s.is_empty())
                })
                .or_else(|| if use_prompt_meta { meta_artist.clone() } else { None });
            let item_thumb = sp_track
                .and_then(|t| t.thumbnail_url.clone())
                .or_else(|| if use_prompt_meta { meta_thumb.clone() } else { None });

            for q in &qualities {
                let is_aud = is_audio_quality(q);
                let out_dir = if is_aud {
                    m_dir.clone()
                } else {
                    resolve_item_output_dir(&v_dir, q)
                };
                let eff_audio = if is_aud {
                    AUDIO_ORIGINAL.to_string()
                } else if audio == "__use_settings__" {
                    st.config.video_audio.clone()
                } else {
                    audio.clone()
                };
                let is_spotify = classify_url(url) == MediaUrlKind::Spotify || url.starts_with("spotify-match://");
                let item_overrides = if is_aud {
                    sp_track.map(|t| MetadataOverrides {
                        title: Some(t.title.clone()),
                        artist: if t.artist.is_empty() { None } else { Some(t.artist.clone()) },
                        album: if is_placeholder_album_label(&t.album) {
                            None
                        } else {
                            Some(t.album.clone())
                        },
                        cover_url: t.thumbnail_url.clone(),
                        ..Default::default()
                    })
                } else {
                    None
                };
                let item = QueueItem {
                    resume_id: String::new(),
                    album_group: sp_track.map(|t|t.album.clone()).or_else(|| if st.prompt.is_playlist {meta_title.clone()}else{None}).unwrap_or_default(),
                    item_id: 0,
                    url: url.clone(),
                    section: if is_aud { "music".into() } else { "video".into() },
                    source_label: if is_spotify {
                        "Spotify".into()
                    } else {
                        match classify_url(url) {
                            MediaUrlKind::YouTubeMusic => "YT Music".into(),
                            MediaUrlKind::SoundCloud => "SoundCloud".into(),
                            _ => "YouTube".into(),
                        }
                    },
                    quality: q.clone(),
                    audio: eff_audio,
                    output_dir: out_dir.to_string_lossy().to_string(),
                    format_suffix: if !is_aud && multi_video {
                        Some(q.clone())
                    } else {
                        None
                    },
                    title: item_title.clone(),
                    artist: item_artist.clone(),
                    thumbnail_url: item_thumb.clone(),
                    duration_str: sp_track
                        .map(|t| t.duration_label.clone())
                        .or_else(|| pl_entry.map(|e| e.duration_str.clone()))
                        .unwrap_or_default(),
                    status: "pending".into(),
                    percent: Some(0.0),
                    stage_label: "В очереди".into(),
                    filename: None,
                    error: None,
                    download_subtitles: download_subtitles && !is_aud,
                    sponsorblock: sponsorblock && (!is_aud || audio_sponsorblock_enabled(&st.config.sponsorblock_categories)),
                    auto_fetch_lyrics: st.config.auto_fetch_lyrics && is_aud,
                    metadata_overrides: item_overrides,
                    smart_folders: is_aud && st.config.smart_folders,
                    sponsorblock_categories: st.config.sponsorblock_categories.clone(),
                    embed_chapters: st.config.embed_chapters,
                    split_chapters: st.config.split_chapters,
                    po_token: st.config.po_token.clone(),
                };
                if st.try_enqueue_item(item, false) {
                    enqueued_cnt += 1;
                } else {
                    skipped_dups += 1;
                }
            }
        }
        st.prompt.open = false;
        if skipped_dups > 0 && enqueued_cnt == 0 {
            st.notify("Уже скачано (пропущено по анти-дубликату)", "info");
        } else if skipped_dups > 0 {
            st.notify(format!("Добавлено: {enqueued_cnt}, пропущено дубликатов: {skipped_dups}"), "info");
        }
        st.bump();
    }

    state.queue_kick.notify_one();
    let st = state.inner.lock().await;
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn cancel_all_downloads(
    section: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    let target_filter = section.as_deref().map(str::trim).filter(|s| !s.is_empty());
    if target_filter.is_none() {
        st.cancelling_all = st.active_workers > 0;
        for (_, (notify, flag)) in &st.cancel_tokens {
            flag.store(true, Ordering::Relaxed);
            notify.notify_one();
        }
        for q in &mut st.queue {
            if q.status == "pending" {
                crate::recovery::discard(q);
                q.status = "cancelled".into();
                q.stage_label = "Отменено".into();
            }
        }
        st.add_log("Отмена активных загрузок...", "warn");
    } else {
        let mut target_ids = HashSet::new();
        for q in &mut st.queue {
            if section_matches(&q.section, target_filter) {
                if q.status == "downloading" {
                    target_ids.insert(q.item_id);
                } else if q.status == "pending" {
                    crate::recovery::discard(q);
                    q.status = "cancelled".into();
                    q.stage_label = "Отменено".into();
                }
            }
        }
        for iid in target_ids {
            if let Some((notify, flag)) = st.cancel_tokens.get(&iid) {
                flag.store(true, Ordering::Relaxed);
                notify.notify_one();
            }
        }
        let lbl = if target_filter.is_some_and(|s| s.eq_ignore_ascii_case("music")) {
            "Отмена загрузок музыки..."
        } else {
            "Отмена загрузок видео..."
        };
        st.add_log(lbl, "warn");
    }
    st.queue_dirty = true;
    st.bump();
    Ok(())
}

#[tauri::command]
pub async fn retry_incomplete(
    section: String,
    item_id: Option<u64>,
    album: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<usize, String> {
    let mut st = state.inner.lock().await;
    st.require_runtime_ready()?;
    if st.cancelling_all {
        return Err("Дождитесь остановки очереди".into());
    }
    let token = st.config.po_token.clone();
    let count = retry_failed_jobs(&mut st.queue, &section, item_id, album.as_deref(), token);
    if count == 0 {
        return Ok(0);
    }
    st.queue_dirty = true;
    st.bump();
    drop(st);
    state.queue_kick.notify_one();
    Ok(count)
}

fn retry_failed_jobs(
    queue: &mut [QueueItem],
    section: &str,
    item_id: Option<u64>,
    album: Option<&str>,
    token: Option<String>,
) -> usize {
    let mut keys = HashSet::new();
    let key = |q: &QueueItem| {
        (
            extract_canonical_media_key(&q.url, q.title.as_deref(), q.artist.as_deref()),
            q.quality.clone(),
            q.audio.clone(),
        )
    };
    for q in queue.iter() {
        if q.section == section && matches!(q.status.as_str(), "pending" | "downloading") {
            keys.insert(key(q));
        }
    }
    let mut count = 0;
    for q in queue.iter_mut() {
        if q.section == section
            && q.status == "error"
            && album.map_or(true, |name| name == q.album_group)
            && item_id.map_or(true, |id| q.item_id == id)
            && keys.insert(key(q))
        {
            q.status = "pending".into();
            q.stage_label = "В очереди".into();
            q.error = None;
            q.po_token = token.clone();
            count += 1;
        }
    }
    count
}

#[tauri::command]
pub async fn clear_finished(
    section: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    let target_filter = section.as_deref().map(str::trim).filter(|s| !s.is_empty());
    st.queue_dirty=true;
    st.queue.retain(|q| {
        if q.status=="error" && section_matches(&q.section,target_filter){ crate::recovery::discard(q); }
        q.status == "pending"
            || q.status == "downloading"
            || !section_matches(&q.section, target_filter)
    });
    st.bump();
    Ok(())
}

#[tauri::command]
pub async fn search_media(
    query: String,
    mode: String, // "youtube" | "authors" | "ytmusic" | "soundcloud" | "spotify" | "music_all"
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
    }
    let cleaned = query.trim().to_string();
    if cleaned.is_empty() {
        return Err("Введите поисковый запрос или ссылку.".into());
    }

    let (seq, proxy, cb, cf, po_token) = {
        let mut st = state.inner.lock().await;
        st.search_seq += 1;
        let seq = st.search_seq;
        st.search.loading = true;
        st.search.mode = mode.clone();
        st.search.query = cleaned.clone();
        st.search.error = None;
        st.search.spotify_collection = None;
        if mode.starts_with("music_") || matches!(mode.as_str(), "ytmusic" | "soundcloud" | "spotify") {
            st.search.music_artists.clear();
            st.search.music_albums.clear();
            st.music_artist.open = false;
            st.music_artist.selected_album = None;
        } else {
            st.channel.open = false;
            st.channel_seq += 1;
        }

        // Record history unless raw URL
        if !cleaned.starts_with("http://") && !cleaned.starts_with("https://") {
            let mut h = vec![cleaned.clone()];
            for old in &st.config.recent_searches {
                if old != &cleaned {
                    h.push(old.clone());
                }
            }
            st.config.recent_searches = normalize_str_list(&h, 12);
            let _ = save_config(&st.config, Some(&st.config_path));
        }
        st.bump();
        (
            seq,
            st.config.proxy.clone(),
            st.config.cookies_browser.clone(),
            st.config.cookies_file.clone(),
            st.config.po_token.clone(),
        )
    };

    let backend = state.inner().clone();
    tokio::spawn(async move {
        let mut videos = Vec::new();
        let mut channels = Vec::new();
        let mut music_artists = Vec::new();
        let mut music_albums = Vec::new();
        let mut sp_col = None;
        let mut err_msg: Option<String> = None;

        match mode.as_str() {
            "authors" => match search_youtube_authors(&cleaned, &proxy).await {
                Ok(p) => channels = p.channels,
                Err(e) => err_msg = Some(e),
            },
            "ytmusic" => match search_ytmusic(&cleaned, &proxy, &cb, cf.as_deref()).await {
                Ok(v) => videos = v,
                Err(e) => err_msg = Some(e),
            },
            "soundcloud" => match search_soundcloud(&cleaned, &proxy).await {
                Ok(v) => videos = v,
                Err(e) => err_msg = Some(e),
            },
            "spotify" => {
                if parse_spotify_target(&cleaned).is_some()
                    || classify_url(&cleaned) == MediaUrlKind::Spotify
                {
                    match search_artist_from_spotify_url(&cleaned, &proxy, &cb, cf.as_deref()).await {
                        Ok((page, col)) => {
                            music_artists = page.artists;
                            music_albums = page.albums;
                            videos = page.tracks;
                            sp_col = col;
                        }
                        Err(e) => err_msg = Some(e),
                    }
                } else {
                    match search_spotify_catalog(&cleaned, &proxy).await {
                        Ok(v) => videos = v,
                        Err(e) => err_msg = Some(e),
                    }
                }
            }
            "music_all" | "music_tracks" | "music_artists" | "music_albums" => {
                let kind = classify_url(&cleaned);
                if parse_spotify_target(&cleaned).is_some() || kind == MediaUrlKind::Spotify {
                    match search_artist_from_spotify_url(&cleaned, &proxy, &cb, cf.as_deref()).await {
                        Ok((page, col)) => {
                            music_artists = page.artists;
                            music_albums = page.albums;
                            videos = page.tracks;
                            sp_col = col;
                        }
                        Err(e) => err_msg = Some(e),
                    }
                } else if matches!(kind, MediaUrlKind::YouTube | MediaUrlKind::YouTubeMusic | MediaUrlKind::SoundCloud) {
                    match fetch_metadata_with_po_token(&cleaned, &proxy, &cb, cf.as_deref(), po_token.as_deref()).await {
                        Ok(meta) => {
                            let src = match kind {
                                MediaUrlKind::SoundCloud => "soundcloud",
                                MediaUrlKind::YouTubeMusic => "ytmusic",
                                _ => "youtube",
                            };
                            let id = extract_youtube_video_id(&cleaned)
                                .unwrap_or_else(|| format!("url_{}", &uuid::Uuid::new_v4().to_string()[..8]));
                            videos = vec![SearchResultEntry {
                                id,
                                url: cleaned.clone(),
                                title: meta.title,
                                artist: meta.channel,
                                album: String::new(),
                                duration_seconds: 0,
                                duration_label: meta.duration_str,
                                thumbnail_url: meta.thumbnail_url,
                                view_count_text: String::new(),
                                published_ago: String::new(),
                                is_music: true,
                                source: src.to_string(),
                                stream_hint: None,
                            }];
                        }
                        Err(e) => err_msg = Some(e),
                    }
                } else {
                    let page = search_music_unified(&cleaned, mode.as_str(), &proxy, &cb, cf.as_deref()).await;
                    music_artists = page.artists;
                    music_albums = page.albums;
                    videos = page.tracks;
                    if music_artists.is_empty() && music_albums.is_empty() && videos.is_empty() {
                        err_msg = Some("Ничего не найдено ни на одном источнике.".into());
                    }
                }
            }
            _ => match search_youtube_videos(&cleaned, &proxy).await {
                Ok(p) => {
                    videos = p.videos;
                    channels = p.channels;
                }
                Err(e) => err_msg = Some(e),
            },
        }

        let mut st = backend.inner.lock().await;
        if st.search_seq != seq {
            return;
        }
        st.search.loading = false;
        st.search.videos = videos;
        st.search.channels = channels;
        st.search.music_artists = music_artists;
        st.search.music_albums = music_albums;
        st.search.spotify_collection = sp_col;
        st.search.error = err_msg;
        st.bump();
    });

    let st = state.inner.lock().await;
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn save_custom_search_presets(
    presets: Vec<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    st.config.custom_search_presets = if presets.is_empty() && st.config.custom_search_presets.is_empty() {
        DEFAULT_CUSTOM_PRESETS.iter().map(|s| (*s).to_string()).collect()
    } else {
        normalize_str_list(&presets, 12)
    };
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn reset_custom_search_presets(
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    st.config.custom_search_presets = DEFAULT_CUSTOM_PRESETS
        .iter()
        .map(|s| (*s).to_string())
        .collect();
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn remove_search_history(
    query: String,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.config.recent_searches.retain(|x| x != &query);
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(())
}

#[tauri::command]
pub async fn clear_search_history(state: State<'_, SharedBackend>) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.config.recent_searches.clear();
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(())
}

#[tauri::command]
pub async fn open_channel_profile(
    channel: ChannelSearchEntry,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let (seq, proxy) = {
        let mut st = state.inner.lock().await;
        st.channel_seq += 1;
        st.channel = ChannelViewState {
            open: true,
            loading: true,
            error: None,
            profile: None,
            popular_videos: Vec::new(),
            popular_loading: false,
        };
        st.bump();
        (st.channel_seq, st.config.proxy.clone())
    };
    let backend = state.inner().clone();
    tokio::spawn(async move {
        let res = fetch_channel_profile(&channel, &proxy).await;
        let mut st = backend.inner.lock().await;
        if st.channel_seq != seq || !st.channel.open {
            return;
        }
        st.channel.loading = false;
        match res {
            Ok(p) => st.channel.profile = Some(p),
            Err(e) => st.channel.error = Some(e),
        }
        st.bump();
    });
    Ok(())
}

#[tauri::command]
pub async fn close_channel_profile(state: State<'_, SharedBackend>) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.channel_seq += 1;
    st.channel.open = false;
    st.bump();
    Ok(())
}

#[tauri::command]
pub async fn load_channel_popular(state: State<'_, SharedBackend>) -> Result<(), String> {
    let (seq, token, title, proxy) = {
        let mut st = state.inner.lock().await;
        let (tok, ch_title) = match st.channel.profile.as_ref() {
            Some(prof) => match prof.popular_token.as_ref() {
                Some(t) => (t.clone(), prof.title.clone()),
                None => return Ok(()),
            },
            None => return Ok(()),
        };
        st.channel.popular_loading = true;
        st.bump();
        (st.channel_seq, tok, ch_title, st.config.proxy.clone())
    };
    let backend = state.inner().clone();
    tokio::spawn(async move {
        let res = fetch_channel_popular(&token, &title, &proxy).await;
        let mut st = backend.inner.lock().await;
        if st.channel_seq != seq || !st.channel.open {
            return;
        }
        st.channel.popular_loading = false;
        if let Ok(vids) = res {
            st.channel.popular_videos = vids;
        }
        st.bump();
    });
    Ok(())
}

#[tauri::command]
pub async fn toggle_subscribe(
    profile: ChannelProfile,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    if let Some(pos) = st
        .config
        .subscribed_channels
        .iter()
        .position(|c| c.channel_id == profile.channel_id)
    {
        st.config.subscribed_channels.remove(pos);
        st.notify(format!("Отписка от {}", profile.title), "info");
    } else {
        st.config.subscribed_channels.push(SubscribedChannel {
            channel_id: profile.channel_id,
            title: profile.title.clone(),
            handle: profile.handle,
            subscriber_count_text: profile.subscriber_count_text,
            avatar_url: profile.avatar_url,
            banner_url: profile.banner_url,
            is_verified: profile.is_verified,
            last_seen_video_id: profile.latest_videos.first().map(|v| v.id.clone()),
            auto_download: false,
        });
        st.notify(format!("Подписка на {}", profile.title), "success");
    }
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn toggle_channel_auto_download(
    channel_id: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    if let Some(ch) = st
        .config
        .subscribed_channels
        .iter_mut()
        .find(|c| c.channel_id == channel_id)
    {
        ch.auto_download = !ch.auto_download;
    }
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn check_subscriptions_now(state: State<'_, SharedBackend>) -> Result<String, String> {
    {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
    }
    state.check_subscriptions_internal().await
}

fn normalize_library_path(pb: PathBuf) -> PathBuf {
    #[cfg(windows)]
    {
        let s = pb.to_string_lossy();
        if let Some(rest) = s.strip_prefix(r"\\?\UNC\") {
            return PathBuf::from(format!(r"\\{rest}"));
        }
        if let Some(rest) = s.strip_prefix(r"\\?\") {
            return PathBuf::from(rest);
        }
    }
    pb
}

fn resolve_contained_library_path(raw: &str, cfg: &AppConfig) -> Result<(PathBuf, bool), String> {
    let pb = PathBuf::from(raw.trim());
    let canon_pb = pb
        .canonicalize()
        .map_err(|_| "Файл в медиатеке не найден.".to_string())?;
    let (v_dir, _) = resolve_video_dir(cfg);
    let (m_dir, _) = resolve_music_dir(cfg);
    let in_v = v_dir.canonicalize().map(|c| canon_pb.starts_with(&c)).unwrap_or(false);
    let in_m = m_dir.canonicalize().map(|c| canon_pb.starts_with(&c)).unwrap_or(false);
    if !in_v && !in_m {
        return Err("Операция разрешена только для файлов внутри медиатеки.".into());
    }
    Ok((normalize_library_path(canon_pb), in_v))
}

#[tauri::command]
pub async fn open_online_player(
    url: String,
    title: String,
    artist: String,
    thumbnail_url: Option<String>,
    subtitle_urls: Option<Vec<String>>,
    is_local_file: Option<bool>,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    if is_local_file.unwrap_or(false) {
        let verified_path = {
            let st = state.inner.lock().await;
            resolve_contained_library_path(&url, &st.config)?.0
        };
        let stream_url = state.media_server.register_file(verified_path);
        let mut st = state.inner.lock().await;
        st.player_seq += 1;
        st.player = PlayerModalState {
            open: true,
            loading: false,
            error: None,
            title,
            artist,
            url,
            thumbnail_url,
            stream_url: Some(stream_url),
            audio_stream_url: None,
            is_audio_only: false,
            height: None,
            fps: None,
            subtitle_urls: subtitle_urls.unwrap_or_default(),
        };
        st.bump();
        return Ok(());
    }
    {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
    }

    let (p_seq, proxy, cb, cf, v_qual_stream, po_token) = {
        let mut st = state.inner.lock().await;
        st.player_seq += 1;
        let p_seq = st.player_seq;
        st.player = PlayerModalState {
            open: true,
            loading: true,
            error: None,
            title: title.clone(),
            artist: artist.clone(),
            url: url.clone(),
            thumbnail_url: thumbnail_url.clone(),
            stream_url: None,
            audio_stream_url: None,
            is_audio_only: false,
            height: None,
            fps: None,
            subtitle_urls: Vec::new(),
        };
        st.bump();
        (
            p_seq,
            st.config.proxy.clone(),
            st.config.cookies_browser.clone(),
            st.config.cookies_file.clone(),
            st.config.video_quality_stream.clone(),
            st.config.po_token.clone(),
        )
    };

    let backend = state.inner().clone();
    tokio::spawn(async move {
        let max_h = match v_qual_stream.as_str() {
            "480" => Some(480),
            "720" => Some(720),
            "1080" => Some(1080),
            "best" => None,
            _ => Some(1080),
        };
        let res = resolve_online_streams_with_options(
            &url,
            false,
            max_h,
            &proxy,
            &cb,
            cf.as_deref(),
            po_token.as_deref(),
        )
        .await;
        let mut st = backend.inner.lock().await;
        if st.player_seq != p_seq || !st.player.open || st.player.url != url {
            return;
        }
        st.player.loading = false;
        match res {
            Ok(bundle) => {
                let v_proxy = backend
                    .media_server
                    .register_remote_media(bundle.stream_url, bundle.headers, true);
                let a_proxy = bundle
                    .audio_stream_url
                    .map(|au| backend.media_server.register_remote(au, bundle.audio_headers));
                st.player.stream_url = Some(v_proxy);
                st.player.audio_stream_url = a_proxy;
                st.player.height = bundle.height;
                st.player.fps = bundle.fps;
            }
            Err(e) => {
                st.player.error = Some(format_probe_error_short(&e));
            }
        }
        st.bump();
    });
    Ok(())
}

#[tauri::command]
pub async fn close_online_player(state: State<'_, SharedBackend>) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.player_seq += 1;
    st.player.open = false;
    st.player.loading = false;
    st.player.stream_url = None;
    st.player.audio_stream_url = None;
    st.bump();
    Ok(())
}

/// Resolves ANY Music track (YT Music, SoundCloud, or Spotify) into a local CORS-clean Range proxy URL
/// so our Music Mini-Player + 10-band Web Audio API Equalizer plays everything uniformly!
#[tauri::command]
pub async fn resolve_music_play_url(
    track: SearchResultEntry,
    state: State<'_, SharedBackend>,
) -> Result<serde_json::Value, String> {
    let (proxy, cb, cf, po_token) = {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        (
            st.config.proxy.clone(),
            st.config.cookies_browser.clone(),
            st.config.cookies_file.clone(),
            st.config.po_token.clone(),
        )
    };

    let mut actual_url = track.url.clone();
    let mut actual_source = track.source.clone();
    let mut actual_id = track.id.clone();
    let mut actual_hint = track.stream_hint.clone();

    if actual_source == "spotify"
        || classify_url(&actual_url) == MediaUrlKind::Spotify
        || actual_url.starts_with("spotify-match://")
    {
        let (matched, _) = resolve_matching_audio_source(
            &track.title,
            &track.artist,
            track.duration_seconds,
            &proxy,
            &cb,
            cf.as_deref(),
        )
        .await?;
        actual_url = matched.url;
        actual_source = matched.source;
        actual_id = matched.id;
        actual_hint = matched.stream_hint;
    }

    let bundle = if actual_source == "soundcloud" || actual_id.starts_with("sc_") {
        match resolve_soundcloud_stream(
            &actual_url,
            &actual_id,
            actual_hint.as_deref(),
            &proxy,
            &cb,
            cf.as_deref(),
        )
        .await
        {
            Ok(b) => b,
            Err(sc_err) => {
                if !track.title.trim().is_empty() {
                    let (matched, _) = resolve_matching_audio_source(
                        &track.title,
                        &track.artist,
                        track.duration_seconds,
                        &proxy,
                        &cb,
                        cf.as_deref(),
                    )
                    .await
                    .map_err(|_| sc_err)?;
                    actual_source = matched.source;
                    actual_url = matched.url;
                    resolve_online_streams_with_options(
                        &actual_url,
                        true,
                        None,
                        &proxy,
                        &cb,
                        cf.as_deref(),
                        po_token.as_deref(),
                    )
                    .await?
                } else {
                    return Err(sc_err);
                }
            }
        }
    } else {
        resolve_online_streams_with_options(
            &actual_url,
            true,
            None,
            &proxy,
            &cb,
            cf.as_deref(),
            po_token.as_deref(),
        )
        .await?
    };

    let proxied = state
        .media_server
        .register_remote(bundle.stream_url, bundle.headers);

    Ok(serde_json::json!({
        "stream_url": proxied,
        "resolved_source": actual_source,
        "title": track.title,
        "artist": track.artist,
        "thumbnail_url": track.thumbnail_url,
    }))
}

#[tauri::command]
pub async fn open_music_artist(
    artist: MusicArtistSummary,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let (seq, proxy) = {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        st.artist_seq += 1;
        st.music_artist = MusicArtistViewState {
            open: true,
            loading: true,
            error: None,
            summary: Some(artist.clone()),
            profile: None,
            selected_album: None,
            album_loading: false,
            album_error: None,
        };
        st.bump();
        (st.artist_seq, st.config.proxy.clone())
    };
    let backend = state.inner().clone();
    tokio::spawn(async move {
        let res = fetch_artist_profile(&artist, &proxy).await;
        let mut st = backend.inner.lock().await;
        if st.artist_seq != seq || !st.music_artist.open {
            return;
        }
        st.music_artist.loading = false;
        match res {
            Ok(p) => {
                st.music_artist.summary = Some(p.summary.clone());
                st.music_artist.profile = Some(p);
            }
            Err(e) => st.music_artist.error = Some(e),
        }
        st.bump();
    });
    Ok(())
}

#[tauri::command]
pub async fn close_music_artist(state: State<'_, SharedBackend>) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.artist_seq += 1;
    st.music_artist = MusicArtistViewState::default();
    st.bump();
    Ok(())
}

#[tauri::command]
pub async fn discography_release(
    artist_id: String,
    browse_id: String,
    state: State<'_, SharedBackend>,
) -> Result<Vec<SearchResultEntry>, String> {
    let (album, proxy) = {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        let p = st
            .music_artist
            .profile
            .as_ref()
            .filter(|p| p.summary.id == artist_id)
            .ok_or("Профиль закрыт")?;
        let album = p
            .albums
            .iter()
            .chain(&p.latest_releases)
            .find(|a| a.browse_id == browse_id)
            .ok_or("Релиз не найден")?;
        (album.clone(), st.config.proxy.clone())
    };
    Ok(fetch_album_profile(&album, &proxy).await?.tracks)
}

#[tauri::command]
pub async fn open_music_album(
    album: MusicAlbumSummary,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let (seq, al_seq, proxy) = {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        if !st.music_artist.open {
            st.artist_seq += 1;
            st.music_artist.open = true;
            st.music_artist.loading = false;
            st.music_artist.summary = Some(MusicArtistSummary {
                id: album.artist.clone(),
                name: if album.artist.is_empty() {
                    album.title.clone()
                } else {
                    album.artist.clone()
                },
                subtitle: "Исполнитель".into(),
                monthly_listeners_text: String::new(),
                subscriber_count_text: String::new(),
                avatar_url: album.thumbnail_url.clone(),
                banner_url: album.thumbnail_url.clone(),
                spotify_url: None,
                source: "ytmusic".into(),
            });
            st.music_artist.profile = None;
        }
        st.album_seq += 1;
        let al_seq = st.album_seq;
        st.music_artist.album_loading = true;
        st.music_artist.album_error = None;
        st.music_artist.selected_album = Some(MusicAlbumProfile {
            summary: album.clone(),
            tracks: Vec::new(),
        });
        st.bump();
        (st.artist_seq, al_seq, st.config.proxy.clone())
    };
    let backend = state.inner().clone();
    tokio::spawn(async move {
        let res = fetch_album_profile(&album, &proxy).await;
        let mut st = backend.inner.lock().await;
        if st.artist_seq != seq || st.album_seq != al_seq || !st.music_artist.open {
            return;
        }
        st.music_artist.album_loading = false;
        match res {
            Ok(p) => st.music_artist.selected_album = Some(p),
            Err(e) => st.music_artist.album_error = Some(e),
        }
        st.bump();
    });
    Ok(())
}

#[tauri::command]
pub async fn close_music_album(state: State<'_, SharedBackend>) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.album_seq += 1;
    st.music_artist.selected_album = None;
    st.music_artist.album_loading = false;
    st.music_artist.album_error = None;
    if st.music_artist.profile.is_none() && !st.music_artist.loading {
        st.artist_seq += 1;
        st.music_artist = MusicArtistViewState::default();
    }
    st.bump();
    Ok(())
}

#[tauri::command]
pub async fn probe_music_sources(
    track: SearchResultEntry,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let (pid, proxy, cb, cf, token) = {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        let next_id = st.music_probe.probe_id + 1;
        st.music_probe = MusicSourceProbeState {
            open: true,
            probe_id: next_id,
            loading: true,
            anchor: Some(track.clone()),
            candidates: Vec::new(),
            spotify_metadata: None,
        };
        st.bump();
        (
            next_id,
            st.config.proxy.clone(),
            st.config.cookies_browser.clone(),
            st.config.cookies_file.clone(),
            st.config.po_token.clone(),
        )
    };
    let backend = state.inner().clone();
    tokio::spawn(async move {
        let (mut candidates, sp_meta) =
            probe_track_sources(&track, &proxy, &cb, cf.as_deref()).await;
        let mut platforms = HashSet::new();
        let top = candidates.first().map_or(0, |t| t.match_score);
        let short: Vec<_> = candidates
            .iter()
            .filter(|c| {
                c.match_score >= 65.max(top.saturating_sub(8))
                    && watchable(&c.entry.url)
                    && (track.duration_seconds == 0
                        || c.entry.duration_seconds == 0
                        || track.duration_seconds.abs_diff(c.entry.duration_seconds) <= 10)
                    && platforms.insert(c.platform.clone())
            })
            .take(2)
            .map(|c| c.entry.url.clone())
            .collect();
        let mut rates = HashMap::new();
        if short.len() == 2 {
            let probes = short.iter().map(|url| {
                tokio::time::timeout(
                    std::time::Duration::from_secs(9),
                    fetch_metadata_with_po_token(url, &proxy, &cb, cf.as_deref(), token.as_deref()),
                )
            });
            for (url, outcome) in short
                .iter()
                .zip(futures_util::future::join_all(probes).await)
            {
                if let Ok(Ok(meta)) = outcome {
                    if meta.formats_probed && !meta.available_music_qualities.is_empty() {
                        rates.insert(url.clone(), meta.source_kbps);
                    }
                }
            }
        }
        for item in &mut candidates {
            item.quality_badge = match rates.get(&item.entry.url) {
                Some(0) => "Аудио доступно".into(),
                Some(v) => format!("{v} кбит/с"),
                None => format!("Совпадение {}%", item.match_score),
            };
        }
        candidates.sort_by_key(|item| std::cmp::Reverse(rates.get(&item.entry.url).copied()));
        let mut st = backend.inner.lock().await;
        if st.music_probe.probe_id != pid || !st.music_probe.open {
            return;
        }
        st.music_probe.loading = false;
        st.music_probe.candidates = candidates;
        st.music_probe.spotify_metadata = sp_meta;
        st.bump();
    });
    Ok(())
}

#[tauri::command]
pub async fn close_music_probe(state: State<'_, SharedBackend>) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.music_probe.open = false;
    st.bump();
    Ok(())
}

#[tauri::command]
pub async fn confirm_probed_music_download(
    entry: SearchResultEntry,
    format: Option<String>,
    use_spotify_meta: bool,
    spotify_meta: Option<SearchResultEntry>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        let q_fmt = format
            .filter(|f| is_audio_quality(f))
            .unwrap_or_else(|| st.config.default_music_format.clone());
        let overrides = if use_spotify_meta {
            spotify_meta.as_ref().map(|sp| MetadataOverrides {
                title: Some(sp.title.clone()),
                artist: if sp.artist.is_empty() {
                    None
                } else {
                    Some(sp.artist.clone())
                },
                album: if sp.album.is_empty() {
                    None
                } else {
                    Some(sp.album.clone())
                },
                cover_url: sp.thumbnail_url.clone().or_else(|| entry.thumbnail_url.clone()),
                ..Default::default()
            })
        } else {
            None
        };
        let title_lbl = overrides
            .as_ref()
            .and_then(|o| o.title.clone())
            .unwrap_or_else(|| entry.title.clone());
        let added = st.enqueue_single_music_item(entry, &q_fmt, overrides);
        st.music_probe.open = false;
        if added {
            st.notify(format!("Трек «{title_lbl}» добавлен в очередь"), "info");
        } else {
            st.notify(format!("Трек «{title_lbl}» уже скачан (пропущен)"), "info");
        }
        st.bump();
    }
    state.queue_kick.notify_one();
    let st = state.inner.lock().await;
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn enqueue_music_track(
    track: SearchResultEntry,
    format: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        let q_fmt = format
            .filter(|f| is_audio_quality(f))
            .unwrap_or_else(|| st.config.default_music_format.clone());
        let title = track.title.clone();
        if st.enqueue_single_music_item(track, &q_fmt, None) {
            st.notify(format!("Трек «{title}» добавлен в очередь"), "info");
        } else {
            st.notify(format!("Трек «{title}» уже есть в истории (пропущен)"), "info");
        }
        st.bump();
    }
    state.queue_kick.notify_one();
    let st = state.inner.lock().await;
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn enqueue_music_batch(
    tracks: Vec<SearchResultEntry>,
    format: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    if tracks.is_empty() {
        return Err("Не выбрано ни одного трека.".into());
    }
    {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        let q_fmt = format
            .filter(|f| is_audio_quality(f))
            .unwrap_or_else(|| st.config.default_music_format.clone());
        let mut added = 0usize;
        let mut skipped = 0usize;
        for track in tracks {
            if st.enqueue_single_music_item(track, &q_fmt, None) {
                added += 1;
            } else {
                skipped += 1;
            }
        }
        if added == 0 && skipped > 0 {
            st.notify(format!("Все {skipped} треков уже скачаны (пропущены)"), "info");
        } else if skipped > 0 {
            st.notify(format!("Добавлено: {added}, пропущено дубликатов: {skipped}"), "info");
        } else {
            st.notify(format!("Добавлено треков в очередь: {added}"), "success");
        }
        st.bump();
    }
    state.queue_kick.notify_one();
    let st = state.inner.lock().await;
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn refresh_libraries(state: State<'_, SharedBackend>) -> Result<RuntimeSnapshot, String> {
    let (v_dir, m_dir, m_scan_seq, v_scan_seq) = {
        let mut st = state.inner.lock().await;
        let m_seq = st.next_music_scan_seq();
        let v_seq = st.next_video_scan_seq();
        (resolve_video_dir(&st.config).0, resolve_music_dir(&st.config).0, m_seq, v_seq)
    };
    let srv_m = state.media_server.clone();
    let srv_v = state.media_server.clone();
    let (mus_res, vid_res) = tokio::join!(
        tokio::task::spawn_blocking(move || scan_music_library(&m_dir, &srv_m)),
        tokio::task::spawn_blocking(move || scan_video_library(&v_dir, &srv_v)),
    );
    let mut st = state.inner.lock().await;
    if let Ok(m) = mus_res {
        st.apply_music_library_scan(m_scan_seq, m);
    }
    if let Ok(v) = vid_res {
        st.apply_video_library_scan(v_scan_seq, v);
    }
    if st.music_scan_seq == m_scan_seq && st.video_scan_seq == v_scan_seq {
        let keep: HashSet<PathBuf> = st
            .music_library
            .iter()
            .chain(st.video_library.iter())
            .map(|t| PathBuf::from(&t.path))
            .collect();
        state.media_server.retain_paths(&keep);
    }
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn toggle_music_favorite(
    path: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    if let Some(pos) = st.config.music_favorites.iter().position(|p| p == &path) {
        st.config.music_favorites.remove(pos);
    } else {
        st.config.music_favorites.push(path);
    }
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn create_playlist(
    name: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let cleaned = name.trim();
    if cleaned.is_empty() {
        return Err("Введите название плейлиста.".into());
    }
    let mut st = state.inner.lock().await;
    st.config.music_playlists.push(MusicPlaylist {
        id: format!("pl_{}", &uuid::Uuid::new_v4().to_string()[..8]),
        name: cleaned.to_string(),
        track_paths: Vec::new(),
        online_tracks: Vec::new(),
    });
    save_config(&st.config, Some(&st.config_path))?;
    st.notify(format!("Плейлист «{cleaned}» создан"), "success");
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn rename_playlist(
    playlist_id: String,
    name: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let cleaned = name.trim();
    if cleaned.is_empty() {
        return Err("Введите новое название плейлиста.".into());
    }
    let mut st = state.inner.lock().await;
    let Some(pl) = st.config.music_playlists.iter_mut().find(|p| p.id == playlist_id) else {
        return Err("Плейлист не найден.".into());
    };
    pl.name = cleaned.to_string();
    save_config(&st.config, Some(&st.config_path))?;
    st.notify(format!("Плейлист переименован в «{cleaned}»"), "success");
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn reorder_playlist_track(
    playlist_id: String,
    from_idx: usize,
    to_idx: usize,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    if let Some(pl) = st.config.music_playlists.iter_mut().find(|p| p.id == playlist_id) {
        if from_idx < pl.track_paths.len() && to_idx < pl.track_paths.len() && from_idx != to_idx {
            let item = pl.track_paths.remove(from_idx);
            pl.track_paths.insert(to_idx, item);
        }
    }
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn toggle_online_favorite(
    track: OnlineTrackBookmark,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    if let Some(pos) = st.config.online_favorites.iter().position(|t| t.url == track.url) {
        st.config.online_favorites.remove(pos);
    } else {
        st.config.online_favorites.push(track);
    }
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn toggle_online_track_in_playlist(
    playlist_id: String,
    track: OnlineTrackBookmark,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    if let Some(pl) = st.config.music_playlists.iter_mut().find(|p| p.id == playlist_id) {
        if let Some(pos) = pl.online_tracks.iter().position(|t| t.url == track.url) {
            pl.online_tracks.remove(pos);
        } else {
            pl.online_tracks.push(track);
        }
    }
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn delete_playlist(
    playlist_id: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    st.config.music_playlists.retain(|p| p.id != playlist_id);
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn toggle_track_in_playlist(
    playlist_id: String,
    track_path: String,
    expected_identity: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    crate::lyrics::check_identity(std::path::Path::new(&track_path), expected_identity.as_deref())?;
    if let Some(pl) = st
        .config
        .music_playlists
        .iter_mut()
        .find(|p| p.id == playlist_id)
    {
        if let Some(pos) = pl.track_paths.iter().position(|t| t == &track_path) {
            pl.track_paths.remove(pos);
        } else {
            pl.track_paths.push(track_path);
        }
    }
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn edit_track_tags(
    path: String,
    title: String,
    artist: String,
    album: String,
    year: Option<u32>,
    genre: Option<String>,
    track_number: Option<u32>,
    cover_url: Option<String>,
    cover_local_path: Option<String>,
    expected_identity: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let _operation = LIBRARY_EDIT.lock().await;
    crate::lyrics::check_identity(std::path::Path::new(&path), expected_identity.as_deref())?;
    let (proxy, canon_pb, m_dir) = {
        let st = state.inner.lock().await;
        let (verified, _) = resolve_contained_library_path(&path, &st.config)?;
        (
            st.config.proxy.clone(),
            verified,
            resolve_music_dir(&st.config).0,
        )
    };
    let overrides = MetadataOverrides {
        title: Some(title),
        artist: Some(artist),
        album: Some(album),
        cover_url,
        cover_local_path,
        genre: Some(genre.unwrap_or_default()),
        year,
        track_number,
        clear_empty_optional: true,
    };
    apply_audio_tags_and_cover(&canon_pb, &overrides, &proxy).await?;
    let srv_single = state.media_server.clone();
    let pb_single = canon_pb.clone();
    let updated_single = tokio::task::spawn_blocking(move || scan_single_music_track(&pb_single, &srv_single))
        .await
        .ok()
        .flatten();
    if let Some(tr) = updated_single {
        let mut st = state.inner.lock().await;
        if let Some(slot) = st.music_library.iter_mut().find(|x| x.path == path || PathBuf::from(&x.path) == canon_pb) {
            let kept_path = slot.path.clone();
            let mut updated_tr = tr;
            updated_tr.path = kept_path;
            *slot = updated_tr;
        } else {
            let scan_seq = st.next_music_scan_seq();
            drop(st);
            let srv_scan = state.media_server.clone();
            let scanned = tokio::task::spawn_blocking(move || scan_music_library(&m_dir, &srv_scan))
                .await
                .unwrap_or_default();
            let mut st2 = state.inner.lock().await;
            st2.apply_music_library_scan(scan_seq, scanned);
            st2.notify("Теги и обложка трека обновлены", "success");
            st2.bump();
            return Ok(st2.snapshot());
        }
        st.notify("Теги и обложка трека обновлены", "success");
        st.bump();
        return Ok(st.snapshot());
    }
    let scan_seq = {
        let mut st = state.inner.lock().await;
        st.next_music_scan_seq()
    };
    let srv_scan = state.media_server.clone();
    let scanned = tokio::task::spawn_blocking(move || scan_music_library(&m_dir, &srv_scan))
        .await
        .unwrap_or_default();
    let mut st = state.inner.lock().await;
    st.apply_music_library_scan(scan_seq, scanned);
    st.notify("Теги и обложка трека обновлены", "success");
    st.bump();
    Ok(st.snapshot())
}

/// Atomically verifies `expected_identity` on the open file handle before marking it for deletion
/// (preventing TOCTOU deletion of track B when B replaced A at the same path).
pub fn delete_verified_library_file(
    canon_pb: &std::path::Path,
    expected_identity: Option<&str>,
) -> Result<(bool, Option<PathBuf>), String> {
    let expected = expected_identity
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| "Файл изменился или перемещён. Обновите медиатеку.".to_string())?;
    if !canon_pb.is_file() {
        return Err("Файл изменился или перемещён. Обновите медиатеку.".into());
    }
    let is_video_file = matches!(
        canon_pb
            .extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase()
            .as_str(),
        "mp4" | "mkv" | "webm" | "mov"
    );
    // Pin sidecar `.lrc` ownership BEFORE deleting the audio file.
    let pinned_lrc = if is_video_file {
        None
    } else {
        crate::lyrics::pinned_lrc_for_move(canon_pb)
    };
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        use windows_sys::Win32::Foundation::{CloseHandle, ERROR_FILE_NOT_FOUND, INVALID_HANDLE_VALUE};
        use windows_sys::Win32::Storage::FileSystem::{
            CreateFileW, FileDispositionInfo, GetFileInformationByHandle, SetFileInformationByHandle,
            BY_HANDLE_FILE_INFORMATION, DELETE, FILE_ATTRIBUTE_NORMAL, FILE_DISPOSITION_INFO,
            FILE_READ_ATTRIBUTES, FILE_SHARE_READ, OPEN_EXISTING,
        };
        let wide: Vec<u16> = canon_pb.as_os_str().encode_wide().chain(Some(0)).collect();
        let handle = unsafe {
            CreateFileW(
                wide.as_ptr(),
                DELETE | FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ,
                std::ptr::null(),
                OPEN_EXISTING,
                FILE_ATTRIBUTE_NORMAL,
                std::ptr::null_mut(),
            )
        };
        if handle == INVALID_HANDLE_VALUE {
            let err = std::io::Error::last_os_error();
            if err.raw_os_error() == Some(ERROR_FILE_NOT_FOUND as i32) {
                return Err("Файл изменился или перемещён. Обновите медиатеку.".into());
            }
            return Err(format!("Не удалось удалить файл: {err}"));
        }
        let mut info = BY_HANDLE_FILE_INFORMATION::default();
        let ok_info = unsafe { GetFileInformationByHandle(handle, &mut info) };
        if ok_info == 0 {
            let err = std::io::Error::last_os_error();
            unsafe { CloseHandle(handle) };
            return Err(format!("Не удалось проверить файл перед удалением: {err}"));
        }
        let live_id = format!(
            "{:x}:{:08x}{:08x}:{:08x}{:08x}",
            info.dwVolumeSerialNumber,
            info.nFileIndexHigh,
            info.nFileIndexLow,
            info.ftCreationTime.dwHighDateTime,
            info.ftCreationTime.dwLowDateTime
        );
        if live_id != expected {
            unsafe { CloseHandle(handle) };
            return Err("Файл изменился или перемещён. Обновите медиатеку.".into());
        }
        let disp = FILE_DISPOSITION_INFO { DeleteFile: true };
        let ok_del = unsafe {
            SetFileInformationByHandle(
                handle,
                FileDispositionInfo,
                (&disp as *const FILE_DISPOSITION_INFO).cast(),
                std::mem::size_of::<FILE_DISPOSITION_INFO>() as u32,
            )
        };
        let del_err = if ok_del == 0 {
            Some(std::io::Error::last_os_error())
        } else {
            None
        };
        unsafe { CloseHandle(handle) };
        if let Some(err) = del_err {
            return Err(format!("Не удалось удалить файл: {err}"));
        }
    }
    #[cfg(not(windows))]
    {
        crate::lyrics::check_identity(canon_pb, Some(expected))?;
        std::fs::remove_file(canon_pb).map_err(|e| format!("Не удалось удалить файл: {e}"))?;
    }
    Ok((is_video_file, pinned_lrc))
}

#[tauri::command]
pub async fn delete_library_file(
    path: String,
    expected_identity: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let _operation = LIBRARY_EDIT.lock().await;
    let (canon_pb, _in_video_dir, v_dir, m_dir) = {
        let st = state.inner.lock().await;
        let (canon, in_v) = resolve_contained_library_path(&path, &st.config)?;
        (canon, in_v, resolve_video_dir(&st.config).0, resolve_music_dir(&st.config).0)
    };
    let canon_str = canon_pb.to_string_lossy().to_string();
    let parent = canon_pb.parent().map(|p| p.to_path_buf());
    let stem = canon_pb.file_stem().and_then(|s| s.to_str()).map(|s| s.to_string());
    let (is_video_file, pinned_lrc) =
        delete_verified_library_file(&canon_pb, expected_identity.as_deref())?;
    state.media_server.remove_path(&canon_pb);
    state.media_server.remove_path(std::path::Path::new(&path));
    if is_video_file {
        if let (Some(parent_dir), Some(stem_str)) = (parent, stem) {
            if let Ok(rd) = std::fs::read_dir(parent_dir) {
                for ent in rd.filter_map(Result::ok) {
                    let ep = ent.path();
                    let is_sub = ep
                        .extension()
                        .and_then(|e| e.to_str())
                        .map(|e| e.eq_ignore_ascii_case("srt") || e.eq_ignore_ascii_case("vtt"))
                        .unwrap_or(false);
                    if is_sub {
                        let ename = ep.file_name().and_then(|s| s.to_str()).unwrap_or("");
                        if ename.strip_prefix(&stem_str).map(|rest| rest.starts_with('.')).unwrap_or(false) {
                            let _ = std::fs::remove_file(&ep);
                        }
                    }
                }
            }
        }
    } else if let Some(lrc_sidecar) = pinned_lrc {
        if lrc_sidecar.is_file() {
            let _ = std::fs::remove_file(&lrc_sidecar);
        }
    }
    let (m_scan_seq, v_scan_seq) = {
        let mut st = state.inner.lock().await;
        (st.next_music_scan_seq(), st.next_video_scan_seq())
    };
    let srv_m = state.media_server.clone();
    let srv_v = state.media_server.clone();
    let (mus_res, vid_res) = tokio::join!(
        tokio::task::spawn_blocking(move || scan_music_library(&m_dir, &srv_m)),
        tokio::task::spawn_blocking(move || scan_video_library(&v_dir, &srv_v)),
    );
    let paths_equal = |candidate: &str| -> bool {
        #[cfg(target_os = "windows")]
        {
            candidate.eq_ignore_ascii_case(&path) || candidate.eq_ignore_ascii_case(&canon_str)
        }
        #[cfg(not(target_os = "windows"))]
        {
            candidate == path || candidate == canon_str
        }
    };
    let mut st = state.inner.lock().await;
    st.config.music_favorites.retain(|p| !paths_equal(p));
    for pl in &mut st.config.music_playlists {
        pl.track_paths.retain(|p| !paths_equal(p));
    }
    let _ = save_config(&st.config, Some(&st.config_path));
    if let Ok(m) = mus_res {
        st.apply_music_library_scan(m_scan_seq, m);
    }
    if let Ok(v) = vid_res {
        st.apply_video_library_scan(v_scan_seq, v);
    }
    st.notify("Файл удалён", "info");
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn save_eq_state(
    preset: String,
    bands: Vec<f32>,
    volume: f32,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.config.eq_preset = preset;
    st.config.eq_bands = bands;
    st.config.music_volume = volume.clamp(0.0, 1.0);
    st.config = st.config.normalized();
    if let Ok(mut pg) = state.proxy_shared.write() {
        *pg = st.config.proxy.clone();
    }
    save_config(&st.config, Some(&st.config_path))?;
    Ok(())
}

impl SharedBackend {
    pub async fn run_release_check(&self, quiet: bool) -> Result<ReleaseUpdateInfo, String> {
        let proxy = {
            let mut st = self.inner.lock().await;
            st.updates.checking = true;
            st.updates.auto_triggered = quiet;
            if !quiet {
                st.updates.error = None;
            }
            st.bump();
            st.config.proxy.clone()
        };

        let res = check_latest_github_release(
            env!("CARGO_PKG_VERSION"),
            DEFAULT_DESKTOP_REPO_SLUG,
            &proxy,
        )
        .await;

        let cached_check = match &res {
            Ok(info) if info.is_newer_than_current => {
                let staged = staged_exe_path(&updates_staging_dir(), &info.tag_name);
                let expected_size = Some(info.asset_size_bytes);
                let expected_digest = info.asset_digest.clone();
                let staged_bg = staged.clone();
                let ok_and_size = tokio::task::spawn_blocking(move || {
                    if trusted_cached_update(
                        &staged_bg,
                        expected_size,
                        MIN_VALID_EXE_BYTES,
                        expected_digest.as_deref(),
                    ) {
                        Some(std::fs::metadata(&staged_bg).map(|m| m.len()).unwrap_or(0))
                    } else {
                        None
                    }
                })
                .await
                .unwrap_or(None);
                Some((staged, ok_and_size))
            }
            _ => None,
        };

        let mut st = self.inner.lock().await;
        st.updates.checking = false;
        match res {
            Ok(info) => {
                st.updates.error = None;
                let keep_existing_transfer = st.updates.downloading
                    || st.updates.applying
                    || (info.is_newer_than_current
                        && st.updates.ready_version.as_deref() == Some(info.tag_name.as_str()));
                if !keep_existing_transfer {
                    if info.is_newer_than_current {
                        if let Some((staged, Some(size))) = cached_check {
                            st.updates.ready_version = Some(info.tag_name.clone());
                            st.updates.staged_path = Some(staged.to_string_lossy().to_string());
                            st.updates.download_percent = 100.0;
                            st.updates.downloaded_bytes = size;
                            st.updates.total_bytes = size;
                            if quiet {
                                st.updates.restart_prompt_open = true;
                                st.notify(
                                    format!("Обновление {} готово к установке", info.tag_name),
                                    "success",
                                );
                            }
                        } else {
                            st.updates.ready_version = None;
                            st.updates.staged_path = None;
                            st.updates.download_percent = 0.0;
                            st.updates.downloaded_bytes = 0;
                            st.updates.total_bytes = info.asset_size_bytes;
                            st.updates.restart_prompt_open = false;
                        }
                    } else {
                        st.updates.ready_version = None;
                        st.updates.staged_path = None;
                        st.updates.download_percent = 0.0;
                        st.updates.restart_prompt_open = false;
                    }
                }
                st.updates.info = Some(info.clone());
                st.bump();
                Ok(info)
            }
            Err(e) => {
                if !quiet {
                    st.updates.error = Some(e.clone());
                }
                st.bump();
                Err(e)
            }
        }
    }

    pub async fn download_update_internal(&self, quiet_auto: bool) {
        let (existing_info, proxy) = {
            let mut st = self.inner.lock().await;
            if st.updates.downloading || st.updates.applying {
                return;
            }
            st.updates.downloading = true;
            st.updates.auto_triggered = quiet_auto;
            st.updates.error = None;
            st.updates.download_percent = 0.0;
            st.updates.downloaded_bytes = 0;
            st.updates.total_bytes = st
                .updates
                .info
                .as_ref()
                .map(|i| i.asset_size_bytes)
                .unwrap_or(0);
            st.bump();
            (st.updates.info.clone(), st.config.proxy.clone())
        };

        let info = match existing_info {
            Some(i) => i,
            None => match check_latest_github_release(
                env!("CARGO_PKG_VERSION"),
                DEFAULT_DESKTOP_REPO_SLUG,
                &proxy,
            )
            .await
            {
                Ok(i) => {
                    let mut st = self.inner.lock().await;
                    st.updates.info = Some(i.clone());
                    st.bump();
                    i
                }
                Err(e) => {
                    let mut st = self.inner.lock().await;
                    st.updates.downloading = false;
                    if !quiet_auto {
                        st.updates.error = Some(e.clone());
                        st.notify(e, "error");
                    } else {
                        st.bump();
                    }
                    return;
                }
            },
        };

        if !info.is_newer_than_current {
            let mut st = self.inner.lock().await;
            st.updates.downloading = false;
            st.updates.download_percent = 0.0;
            if !quiet_auto {
                st.notify("Установлена актуальная версия.", "info");
            } else {
                st.bump();
            }
            return;
        }

        let Some(asset_url) = info.asset_url.clone() else {
            let mut st = self.inner.lock().await;
            st.updates.downloading = false;
            if !quiet_auto {
                let msg = "В релизе на GitHub не найден файл YT.Downloader.exe.".to_string();
                st.updates.error = Some(msg.clone());
                st.notify(msg, "warning");
            } else {
                st.bump();
            }
            return;
        };

        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<(u64, u64)>();
        let prog_backend = self.clone();
        let prog_task = tokio::spawn(async move {
            while let Some((dl, total)) = rx.recv().await {
                let mut st = prog_backend.inner.lock().await;
                if !st.updates.downloading {
                    continue;
                }
                st.updates.downloaded_bytes = dl;
                if total > 0 {
                    st.updates.total_bytes = total;
                    st.updates.download_percent = ((dl as f64 / total as f64) * 100.0).clamp(0.0, 100.0) as f32;
                }
                st.bump();
            }
        });

        let res = download_release_exe(
            &asset_url,
            &info.tag_name,
            Some(info.asset_size_bytes),
            &proxy,
            info.asset_digest.as_deref(),
            move |dl, total| {
                let _ = tx.send((dl, total));
            },
        )
        .await;

        let _ = prog_task.await;

        let mut st = self.inner.lock().await;
        st.updates.downloading = false;
        match res {
            Ok(staged_path) => {
                let final_len = std::fs::metadata(&staged_path).map(|m| m.len()).unwrap_or(st.updates.downloaded_bytes);
                st.updates.downloaded_bytes = final_len;
                st.updates.total_bytes = final_len;
                st.updates.download_percent = 100.0;
                st.updates.ready_version = Some(info.tag_name.clone());
                st.updates.staged_path = Some(staged_path.to_string_lossy().to_string());
                st.updates.restart_prompt_open = true;
                st.updates.error = None;
                st.add_log(
                    format!("Обновление {} скачано и готово к установке", info.tag_name),
                    "success",
                );
                st.notify(
                    format!("Обновление {} скачано — готово к перезапуску", info.tag_name),
                    "success",
                );
            }
            Err(e) => {
                st.updates.download_percent = 0.0;
                st.updates.error = Some(e.clone());
                st.add_log(format!("Ошибка загрузки обновления {}: {e}", info.tag_name), "warn");
                if !quiet_auto {
                    st.notify(e, "error");
                }
            }
        }
    }

    pub async fn check_and_auto_download(&self, immediate: bool) {
        if !immediate {
            tokio::time::sleep(std::time::Duration::from_millis(2500)).await;
        }
        let should_run = {
            let st = self.inner.lock().await;
            st.config.auto_update
                && !st.updates.checking
                && !st.updates.downloading
                && !st.updates.applying
        };
        if !should_run {
            return;
        }
        if let Ok(info) = self.run_release_check(true).await {
            if info.is_newer_than_current && info.asset_url.is_some() {
                let already_ready = {
                    let st = self.inner.lock().await;
                    st.updates.ready_version.is_some()
                };
                if !already_ready {
                    {
                        let mut st = self.inner.lock().await;
                        st.add_log(
                            format!("Найдена новая версия {} — автозагрузка...", info.tag_name),
                            "info",
                        );
                    }
                    self.download_update_internal(true).await;
                }
            }
        }
    }

    pub fn spawn_auto_update_checker(&self) {
        tokio::task::spawn_blocking(|| {
            cleanup_update_dir(&updates_staging_dir(), None, env!("CARGO_PKG_VERSION"));
        });
        let this = self.clone();
        tokio::spawn(async move {
            this.check_and_auto_download(false).await;
            loop {
                tokio::time::sleep(std::time::Duration::from_secs(6 * 3600)).await;
                this.check_and_auto_download(true).await;
            }
        });
    }
}

#[tauri::command]
pub async fn check_github_updates(state: State<'_, SharedBackend>) -> Result<(), String> {
    {
        let st = state.inner.lock().await;
        if st.updates.checking || st.updates.downloading || st.updates.applying {
            return Ok(());
        }
    }
    let backend = state.inner().clone();
    tokio::spawn(async move {
        let _ = backend.run_release_check(false).await;
    });
    Ok(())
}

#[tauri::command]
pub async fn download_github_update(state: State<'_, SharedBackend>) -> Result<(), String> {
    {
        let st = state.inner.lock().await;
        if st.updates.downloading || st.updates.applying {
            return Ok(());
        }
    }
    let backend = state.inner().clone();
    tokio::spawn(async move {
        backend.download_update_internal(false).await;
    });
    Ok(())
}

#[tauri::command]
pub async fn dismiss_update_prompt(state: State<'_, SharedBackend>) -> Result<(), String> {
    let mut st = state.inner.lock().await;
    st.updates.restart_prompt_open = false;
    st.bump();
    Ok(())
}

pub(crate) fn validate_staged_update_for_apply(
    staged: &std::path::Path,
    expected_size: Option<u64>,
    digest: Option<&str>,
    min_bytes: u64,
) -> Result<(), String> {
    if let Err(e) = validate_pe_executable(staged, min_bytes, expected_size) {
        let _ = std::fs::remove_file(staged);
        return Err(e);
    }
    if let Err(e) = verify_update_digest(staged, digest) {
        let _ = std::fs::remove_file(staged);
        return Err(e);
    }
    Ok(())
}

#[tauri::command]
pub async fn apply_downloaded_update(state: State<'_, SharedBackend>) -> Result<(), String> {
    let (staged_path, app_handle, expected, digest) = {
        let mut st = state.inner.lock().await;
        if st.updates.applying {
            return Ok(());
        }
        let staged = st
            .updates
            .staged_path
            .as_deref()
            .map(PathBuf::from)
            .ok_or_else(|| "Файл обновления ещё не скачан.".to_string())?;
        let handle = st
            .app_handle
            .clone()
            .ok_or_else(|| "Окно приложения ещё не готово к перезапуску.".to_string())?;
        let expected = st.updates.info.as_ref().map(|i| i.asset_size_bytes);
        let digest = st.updates.info.as_ref().and_then(|i| i.asset_digest.clone());
        st.updates.applying = true;
        st.updates.restart_prompt_open = false;
        st.updates.error = None;
        st.bump();
        (staged, handle, expected, digest)
    };

    let staged_chk = staged_path.clone();
    let digest_chk = digest.clone();
    let validate_res = tokio::task::spawn_blocking(move || {
        validate_staged_update_for_apply(
            &staged_chk,
            expected,
            digest_chk.as_deref(),
            MIN_VALID_EXE_BYTES,
        )
    })
    .await
    .map_err(|e| format!("Ошибка проверки обновления: {e}"))
    .and_then(|r| r);

    if let Err(e) = validate_res {
        let mut st = state.inner.lock().await;
        st.updates.applying = false;
        st.updates.ready_version = None;
        st.updates.staged_path = None;
        st.updates.download_percent = 0.0;
        st.updates.restart_prompt_open = false;
        st.updates.error = Some(e.clone());
        st.notify(e.clone(), "error");
        st.bump();
        return Err(e);
    }

    let target_exe = match std::env::current_exe()
        .map_err(|e| format!("Не удалось определить путь к текущему .exe: {e}"))
    {
        Ok(p) => p,
        Err(e) => {
            let mut st = state.inner.lock().await;
            st.updates.applying = false;
            st.updates.error = Some(e.clone());
            st.notify(e.clone(), "error");
            st.bump();
            return Err(e);
        }
    };
    let staging_dir = updates_staging_dir();

    if let Err(e) = spawn_self_update_helper_in_dir(
        &staging_dir,
        &target_exe,
        &staged_path,
        std::process::id(),
    ) {
        let mut st = state.inner.lock().await;
        st.updates.applying = false;
        st.updates.error = Some(e.clone());
        st.notify(e.clone(), "error");
        st.bump();
        return Err(e);
    }

    let backend_exit = state.inner().clone();
    tokio::spawn(async move {
        backend_exit.shutdown_gracefully().await;
        tokio::time::sleep(std::time::Duration::from_millis(80)).await;
        app_handle.exit(0);
    });
    Ok(())
}

#[tauri::command]
pub async fn update_ytdlp_now(state: State<'_, SharedBackend>) -> Result<(), String> {
    start_engine_update(state.inner(), false).await
}

fn epoch_now() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

async fn start_engine_update(state: &SharedBackend, automatic: bool) -> Result<(), String> {
    let proxy = {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        if st.updates.updating_ytdlp {
            return Ok(());
        }
        if st.active_workers > 0 || st.queue.iter().any(|q| q.status == "pending") {
            return Err("Дождитесь завершения загрузок".into());
        }
        if automatic && !st.config.auto_engine {
            return Ok(());
        }
        st.config.engine_checked = epoch_now();
        let _ = save_config(&st.config, Some(&st.config_path));
        st.updates.updating_ytdlp = true;
        st.updates.ytdlp_message = None;
        st.bump();
        st.config.proxy.clone()
    };
    let backend = state.clone();
    tokio::spawn(async move {
        let res = update_ytdlp_binary(&proxy).await;
        let mut st = backend.inner.lock().await;
        st.updates.updating_ytdlp = false;
        backend.queue_kick.notify_one();
        match res {
            Ok(msg) => {
                st.updates.ytdlp_message = Some(msg.clone());
                if !automatic {
                    st.notify(msg, "success");
                }
            }
            Err(e) => {
                st.updates.ytdlp_message = Some(e.clone());
                if !automatic {
                    st.notify(e, "error");
                }
            }
        }
        st.bump();
    });
    Ok(())
}

#[tauri::command]
pub async fn retry_history_download(
    history_id: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    {
        let mut st = state.inner.lock().await;
        let Some(entry) = st
            .download_history
            .iter()
            .find(|h| h.id == history_id)
            .cloned()
        else {
            return Err("Запись в истории не найдена.".into());
        };
        let validated_url = validate_download_url(&entry.url)?;
        let is_aud = is_audio_quality(&entry.quality) || entry.section == "music";
        let out_dir = if is_aud {
            resolve_music_dir(&st.config).0
        } else {
            resolve_item_output_dir(&resolve_video_dir(&st.config).0, &entry.quality)
        };
        let audio = if is_aud {
            AUDIO_ORIGINAL.to_string()
        } else if entry.audio.trim().is_empty() {
            st.config.video_audio.clone()
        } else {
            entry.audio.clone()
        };
        let dl_subs = !is_aud && st.config.download_subtitles;
        let sb = st.config.sponsorblock_enabled
            && (!is_aud || audio_sponsorblock_enabled(&st.config.sponsorblock_categories));
        let auto_lrc = is_aud && st.config.auto_fetch_lyrics;
        let item = QueueItem {
            resume_id: String::new(),
            album_group: String::new(),
            item_id: 0,
            url: validated_url,
            section: if is_aud { "music".into() } else { "video".into() },
            source_label: "История".into(),
            quality: entry.quality.clone(),
            audio,
            output_dir: out_dir.to_string_lossy().to_string(),
            format_suffix: None,
            title: Some(entry.title.clone()),
            artist: if entry.artist.is_empty() { None } else { Some(entry.artist.clone()) },
            thumbnail_url: None,
            duration_str: String::new(),
            status: "pending".into(),
            percent: Some(0.0),
            stage_label: "Повтор из истории".into(),
            filename: None,
            error: None,
            download_subtitles: dl_subs,
            sponsorblock: sb,
            auto_fetch_lyrics: auto_lrc,
            metadata_overrides: if is_aud {
                Some(MetadataOverrides {
                    title: Some(entry.title.clone()),
                    artist: if entry.artist.is_empty() { None } else { Some(entry.artist.clone()) },
                    album: if entry.album.is_empty() { None } else { Some(entry.album.clone()) },
                    cover_url: None,
                    ..Default::default()
                })
            } else {
                None
            },
            smart_folders: is_aud && st.config.smart_folders,
            sponsorblock_categories: st.config.sponsorblock_categories.clone(),
            embed_chapters: st.config.embed_chapters,
            split_chapters: st.config.split_chapters,
            po_token: st.config.po_token.clone(),
        };
        st.try_enqueue_item(item, true);
        st.notify(format!("Повторная загрузка: {}", entry.title), "info");
        st.bump();
    }
    state.queue_kick.notify_one();
    let st = state.inner.lock().await;
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn remove_history_entry(
    history_id: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    st.download_history.retain(|h| h.id != history_id);
    save_history(&st.download_history, Some(&st.history_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn clear_download_history(
    section: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    let target_filter = section.as_deref().map(str::trim).filter(|s| !s.is_empty());
    st.download_history
        .retain(|h| !section_matches(&h.section, target_filter));
    save_history(&st.download_history, Some(&st.history_path))?;
    let msg = match target_filter {
        Some(s) if s.eq_ignore_ascii_case("music") => "История музыки очищена",
        Some(_) => "История видео очищена",
        None => "История загрузок очищена",
    };
    st.notify(msg, "info");
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub fn confirm_update_startup() -> Result<(), String> {
    let Some(token) = std::env::args().find_map(|s| s.strip_prefix("--update-confirm=").map(str::to_owned))
        else { return Ok(()) };
    if token.len() != 32 || !token.bytes().all(|c| c.is_ascii_hexdigit()) { return Err("Invalid update marker".into()); }
    let mut name = std::env::current_exe().map_err(|e| e.to_string())?.into_os_string();
    name.push(format!(".ready.{token}"));
    let target = PathBuf::from(&name);
    let mut tmp_name = name;
    tmp_name.push(".tmp");
    let tmp = PathBuf::from(tmp_name);
    let pid_text = std::process::id().to_string();
    std::fs::write(&tmp, &pid_text).map_err(|e| e.to_string())?;
    if std::fs::rename(&tmp, &target).is_err() {
        let _ = std::fs::remove_file(&tmp);
        std::fs::write(&target, &pid_text).map_err(|e| e.to_string())?;
    }
    Ok(())
}

#[tauri::command]
pub async fn fetch_track_lyrics(
    title: String,
    artist: String,
    album: String,
    duration_seconds: u64,
    file_path: Option<String>,
    save_to_file: bool,
    force_refresh: bool,
    expected_identity: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<LyricsResponse, String> {
    let (proxy, m_dir, verified_pb) = {
        let st = state.inner.lock().await;
        let pb = match file_path.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            Some(raw) if save_to_file => Some(resolve_contained_library_path(raw, &st.config)?.0),
            Some(raw) => Some(PathBuf::from(raw)),
            None => None,
        };
        (st.config.proxy.clone(), resolve_music_dir(&st.config).0, pb)
    };
    if let Some(path) = verified_pb.as_deref() {
        crate::lyrics::check_identity(path, expected_identity.as_deref())?;
    }
    let res = resolve_lyrics_for_track(
        &title,
        &artist,
        &album,
        duration_seconds,
        verified_pb.as_deref(),
        save_to_file,
        force_refresh,
        &proxy,
    )
    .await?;

    if res.saved_to_file {
        let scan_seq = {
            let mut st = state.inner.lock().await;
            st.next_music_scan_seq()
        };
        let srv_scan = state.media_server.clone();
        let scanned = tokio::task::spawn_blocking(move || scan_music_library(&m_dir, &srv_scan))
            .await
            .unwrap_or_default();
        let mut st = state.inner.lock().await;
        st.apply_music_library_scan(scan_seq, scanned);
        st.bump();
    }
    Ok(res)
}

#[tauri::command]
pub async fn save_track_lyrics(
    file_path: String,
    raw_lrc: String,
    expected_size: Option<u64>,
    expected_modified: Option<u64>,
    expected_identity: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let (pb, m_dir) = {
        let st = state.inner.lock().await;
        let (canon, _) = resolve_contained_library_path(&file_path, &st.config)?;
        (canon, resolve_music_dir(&st.config).0)
    };
    if !pb.is_file() {
        return Err("Аудиофайл для сохранения .lrc не найден.".into());
    }
    let meta = std::fs::metadata(&pb).map_err(|e| e.to_string())?;
    let modified = meta.modified().ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_secs());
    if expected_size.is_some_and(|n| n != meta.len()) ||
        expected_modified.is_some_and(|t| t > 0 && Some(t) != modified) {
        return Err("Аудиофайл изменился. Скопируйте черновик и заново откройте трек.".into());
    }
    let saved = save_local_lrc(&pb, &raw_lrc, expected_identity.as_deref().ok_or("Нет идентификатора трека")?)?;
    let scan_seq = {
        let mut st = state.inner.lock().await;
        st.next_music_scan_seq()
    };
    let srv_scan = state.media_server.clone();
    let scanned = tokio::task::spawn_blocking(move || scan_music_library(&m_dir, &srv_scan))
        .await
        .unwrap_or_default();
    let mut st = state.inner.lock().await;
    st.apply_music_library_scan(scan_seq, scanned);
    st.notify(
        format!(
            "Текст сохранён: {}",
            saved.file_name().and_then(|s| s.to_str()).unwrap_or(".lrc")
        ),
        "success",
    );
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn update_now_playing_smtc(
    title: String,
    artist: String,
    album: String,
    cover_url: Option<String>,
    is_playing: bool,
    has_media: bool,
    position_ms: u64,
    duration_ms: u64,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    if let Ok(guard) = state.media_bridge.read() {
        if let Some(ref bridge) = *guard {
            bridge.update_now_playing(
                title,
                artist,
                album,
                cover_url,
                is_playing,
                has_media,
                position_ms,
                duration_ms,
            );
        }
    }
    Ok(())
}

#[tauri::command]
pub async fn export_profile_backup(state: State<'_, SharedBackend>) -> Result<Option<String>, String> {
    let backup = {
        let st = state.inner.lock().await;
        build_profile_backup(&st.config, &st.download_history)
    };
    let json_text = serde_json::to_string_pretty(&backup).map_err(|e| e.to_string())?;
    let picked = tokio::task::spawn_blocking(move || {
        rfd::FileDialog::new()
            .set_title("Экспорт профиля YT Downloader")
            .set_file_name("yt-downloader-profile.json")
            .add_filter("JSON backup", &["json"])
            .save_file()
    })
    .await
    .map_err(|e| e.to_string())?;
    let Some(dest) = picked else {
        return Ok(None);
    };
    tokio::fs::write(&dest, format!("{json_text}\n"))
        .await
        .map_err(|e| format!("Не удалось записать файл профиля: {e}"))?;
    let mut st = state.inner.lock().await;
    st.notify("Профиль (подписки, плейлисты, история) экспортирован", "success");
    st.bump();
    Ok(Some(dest.to_string_lossy().to_string()))
}

#[tauri::command]
pub async fn import_profile_backup(state: State<'_, SharedBackend>) -> Result<RuntimeSnapshot, String> {
    let picked = tokio::task::spawn_blocking(move || {
        rfd::FileDialog::new()
            .set_title("Импорт профиля YT Downloader")
            .add_filter("JSON backup", &["json"])
            .pick_file()
    })
    .await
    .map_err(|e| e.to_string())?;
    let Some(src) = picked else {
        let st = state.inner.lock().await;
        return Ok(st.snapshot());
    };
    let raw = tokio::fs::read_to_string(&src)
        .await
        .map_err(|e| format!("Не удалось прочитать файл профиля: {e}"))?;
    let backup: ProfileBackup = serde_json::from_str(&raw)
        .map_err(|e| format!("Неверный формат файла профиля JSON: {e}"))?;

    let mut st = state.inner.lock().await;
    let m_lib = st.music_library.clone();
    let mut cfg = st.config.clone();
    let mut hist = st.download_history.clone();
    let (subs_added, pls_added, hist_added) = apply_profile_backup(&mut cfg, &mut hist, &m_lib, backup);
    st.config = cfg;
    st.download_history = hist;
    save_config(&st.config, Some(&st.config_path))?;
    save_history(&st.download_history, Some(&st.history_path))?;
    state
        .minimize_to_tray_flag
        .store(st.config.minimize_to_tray, Ordering::Relaxed);
    state
        .media_keys_flag
        .store(st.config.media_keys_enabled, Ordering::Relaxed);
    st.notify(
        format!("Импортировано: подписок +{subs_added}, плейлистов +{pls_added}, истории +{hist_added}"),
        "success",
    );
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn start_lan_sync(state: State<'_, SharedBackend>) -> Result<RuntimeSnapshot, String> {
    start_lan_sync_selective(Some(false), None, state).await
}

#[tauri::command]
pub async fn start_lan_sync_selective(
    include_videos: Option<bool>,
    playlist_id: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let inc_vid = include_videos.unwrap_or(false);
    let (m_dir, v_dir, m_scan_seq, v_scan_seq, gen_before_scan) = {
        let mut st = state.inner.lock().await;
        let m_seq = st.next_music_scan_seq();
        let v_seq = if inc_vid {
            Some(st.next_video_scan_seq())
        } else {
            None
        };
        (
            resolve_music_dir(&st.config).0,
            resolve_video_dir(&st.config).0,
            m_seq,
            v_seq,
            st.lan_sync.current_generation(),
        )
    };
    let srv_m = state.media_server.clone();
    let srv_v = state.media_server.clone();
    let (mus_res, vid_res) = tokio::join!(
        tokio::task::spawn_blocking(move || scan_music_library(&m_dir, &srv_m)),
        async move {
            if inc_vid {
                Some(tokio::task::spawn_blocking(move || scan_video_library(&v_dir, &srv_v)).await)
            } else {
                None
            }
        }
    );
    let (mgr, tracks, playlists, favorites, profile) = {
        let mut st = state.inner.lock().await;
        if let Ok(m) = mus_res {
            st.apply_music_library_scan(m_scan_seq, m);
        }
        if let (Some(v_seq), Some(Ok(v))) = (v_scan_seq, vid_res) {
            st.apply_video_library_scan(v_seq, v);
        }
        let mut chosen: Vec<MediaLibraryTrack> = if let Some(pid) = playlist_id.as_deref().filter(|s| !s.trim().is_empty()) {
            let paths: HashSet<String> = st
                .config
                .music_playlists
                .iter()
                .find(|p| p.id == pid)
                .map(|p| p.track_paths.iter().cloned().collect())
                .unwrap_or_default();
            st.music_library
                .iter()
                .filter(|t| paths.contains(&t.path))
                .cloned()
                .collect()
        } else {
            st.music_library.clone()
        };
        if inc_vid {
            chosen.extend(st.video_library.clone());
        }
        let profile = build_profile_backup(&st.config, &st.download_history);
        (
            st.lan_sync.clone(),
            chosen,
            st.config.music_playlists.clone(),
            st.config.music_favorites.clone(),
            profile,
        )
    };
    if mgr.current_generation() != gen_before_scan {
        let st = state.inner.lock().await;
        return Ok(st.snapshot());
    }
    let snap = mgr.start(&tracks, &playlists, &favorites, profile).await?;
    let mut st = state.inner.lock().await;
    st.add_log(format!("Wi-Fi передача запущена: {} (PIN {}, файлов: {})", snap.http_url, snap.token, snap.track_count), "info");
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn stop_lan_sync(state: State<'_, SharedBackend>) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    st.lan_sync.stop();
    st.bump();
    Ok(st.snapshot())
}

/// Computes `(seed_id, seed_query)` for Potok radio.
/// When `seedless` or an explicit non-"all" mood is requested, `seed_id` is cleared so
/// the mood/top-stats/favorites query actually drives track discovery instead of sticking to the active track.
fn prepare_potok_seed(
    video_id: &str,
    title: Option<&str>,
    artist: Option<&str>,
    mood: Option<&str>,
    seedless: Option<bool>,
    fav_seeds: &[OnlineTrackBookmark],
    stats_seeds: &[PlayStatEntry],
    lib_seeds: &[(String, String, u64)],
) -> (String, String) {
    let mood_clean = mood.unwrap_or("").trim().to_ascii_lowercase();
    let has_explicit_mood = !mood_clean.is_empty() && mood_clean != "all";
    let seedless_flag = seedless.unwrap_or(false);
    let is_seedless = seedless_flag || has_explicit_mood;
    let mut seed_id = if is_seedless {
        String::new()
    } else {
        extract_youtube_video_id(video_id).unwrap_or_default()
    };
    let active_cleaned = clean_potok_seed_query(artist.unwrap_or(""), title.unwrap_or(""));
    let seed_query = if seed_id.is_empty() || is_seedless {
        if has_explicit_mood {
            match mood_clean.as_str() {
                "energy" => "phonk electronic workout hits".to_string(),
                "chill" => "chill lofi beats indie".to_string(),
                "night" => "synthwave dark ambient night drive".to_string(),
                _ => mood_clean,
            }
        } else {
            if !seedless_flag && !active_cleaned.is_empty() {
                active_cleaned.clone()
            } else if let Some(top_stat) = stats_seeds
                .iter()
                .filter(|s| {
                    let q = clean_potok_seed_query(&s.artist, &s.title);
                    !q.is_empty() && (active_cleaned.is_empty() || q != active_cleaned)
                })
                .max_by_key(|s| s.play_count)
                .or_else(|| stats_seeds.iter().max_by_key(|s| s.play_count))
            {
                clean_potok_seed_query(&top_stat.artist, &top_stat.title)
            } else if let Some(fav) = fav_seeds
                .iter()
                .find(|f| {
                    let fid = extract_youtube_video_id(&f.url).unwrap_or_default();
                    fid.is_empty() || fid != video_id
                })
                .or_else(|| fav_seeds.first())
            {
                seed_id = extract_youtube_video_id(&fav.url).unwrap_or_default();
                clean_potok_seed_query(&fav.artist, &fav.title)
            } else if let Some((a, t, _)) = lib_seeds
                .iter()
                .find(|(a, t, _)| {
                    let q = clean_potok_seed_query(a, t);
                    !q.is_empty() && (active_cleaned.is_empty() || q != active_cleaned)
                })
                .or_else(|| lib_seeds.first())
            {
                clean_potok_seed_query(a, t)
            } else {
                "popular electronic indie hits".to_string()
            }
        }
    } else {
        active_cleaned
    };
    (seed_id, seed_query)
}

#[tauri::command]
pub async fn fetch_radio_tracks(
    video_id: String,
    title: Option<String>,
    artist: Option<String>,
    duration_seconds: Option<u64>,
    mood: Option<String>,
    seedless: Option<bool>,
    exclude_ids: Option<Vec<String>>,
    state: State<'_, SharedBackend>,
) -> Result<Vec<SearchResultEntry>, String> {
    let (proxy, cookies_browser, cookies_file, fav_seeds, lib_seeds, stats_seeds) = {
        let st = state.inner.lock().await;
        (
            st.config.proxy.clone(),
            st.config.cookies_browser.clone(),
            st.config.cookies_file.clone(),
            st.config.online_favorites.clone(),
            st.music_library.iter().take(12).map(|t| (t.artist.clone(), t.title.clone(), t.duration_seconds)).collect::<Vec<_>>(),
            st.config.play_stats.clone(),
        )
    };
    let mood_clean = mood.as_deref().unwrap_or("").trim().to_ascii_lowercase();
    let has_explicit_mood = !mood_clean.is_empty() && mood_clean != "all";
    let (mut seed_id, mut seed_query) = prepare_potok_seed(
        &video_id,
        title.as_deref(),
        artist.as_deref(),
        mood.as_deref(),
        seedless,
        &fav_seeds,
        &stats_seeds,
        &lib_seeds,
    );

    let mood_queries: &[&str] = match mood_clean.as_str() {
        "energy" => &[
            "phonk electronic workout hits",
            "bass house edm hype mix",
            "drum and bass energetic tracks",
            "trap rock workout anthem",
        ],
        "chill" => &[
            "chill lofi beats indie",
            "downtempo ambient chillhop",
            "indie bedroom pop relaxing",
            "acoustic chill evening songs",
        ],
        "night" => &[
            "synthwave dark ambient night drive",
            "retrowave midnight electronic",
            "dream pop moody late night",
            "darkwave atmospheric synth",
        ],
        _ => &[],
    };
    let excl_len = exclude_ids.as_deref().map(|v| v.len()).unwrap_or(0);
    if has_explicit_mood && !mood_queries.is_empty() && excl_len > 0 {
        seed_query = mood_queries[(excl_len / 10) % mood_queries.len()].to_string();
    }
    let excluded_seed_set: HashSet<String> = exclude_ids
        .as_deref()
        .unwrap_or(&[])
        .iter()
        .map(|s| s.trim().to_lowercase())
        .filter(|s| !s.is_empty())
        .collect();

    if seed_id.is_empty() && !seed_query.trim().is_empty() {
        if let Ok(found) =
            search_ytmusic(&seed_query, &proxy, &cookies_browser, cookies_file.as_deref()).await
        {
            let fresh_found: Vec<SearchResultEntry> = found
                .iter()
                .filter(|c| {
                    let vid = extract_youtube_video_id(&c.id)
                        .or_else(|| extract_youtube_video_id(&c.url))
                        .unwrap_or_else(|| c.id.clone())
                        .to_lowercase();
                    !excluded_seed_set.contains(&vid)
                })
                .cloned()
                .collect();
            let pool = if !fresh_found.is_empty() {
                &fresh_found
            } else {
                &found
            };
            let (cand_artist, cand_title, cand_dur) = if has_explicit_mood || seedless.unwrap_or(false) {
                ("", seed_query.as_str(), 0)
            } else {
                (
                    artist.as_deref().unwrap_or(""),
                    title.as_deref().unwrap_or(&seed_query),
                    duration_seconds.unwrap_or(0),
                )
            };
            if let Some(best) = pick_best_potok_seed_candidate(
                pool,
                cand_artist,
                cand_title,
                cand_dur,
            ) {
                seed_id = extract_youtube_video_id(&best.id)
                    .or_else(|| extract_youtube_video_id(&best.url))
                    .unwrap_or_else(|| best.id.clone());
            }
        }
    }
    if seed_id.is_empty() {
        seed_query.clear();
        return Err("Не удалось подобрать похожие треки для Потока (Beta).".into());
    }
    let _ = seed_query;
    let raw_list = fetch_ytmusic_radio_with_cookies(&seed_id, &proxy, cookies_file.as_deref()).await?;
    Ok(filter_radio_candidates(raw_list, exclude_ids.as_deref()))
}

fn filter_radio_candidates(
    raw_list: Vec<SearchResultEntry>,
    exclude_ids: Option<&[String]>,
) -> Vec<SearchResultEntry> {
    let excluded: HashSet<String> = exclude_ids
        .unwrap_or(&[])
        .iter()
        .map(|s| s.trim().to_lowercase())
        .filter(|s| !s.is_empty())
        .collect();
    let mut artist_counts: HashMap<String, usize> = HashMap::new();
    let mut filtered = Vec::new();
    for tr in raw_list {
        let vid_low = tr.id.to_lowercase();
        let key_low = clean_potok_seed_query(&tr.artist, &tr.title).to_lowercase();
        let pair_low = format!("{}::{}", tr.artist.trim().to_lowercase(), tr.title.trim().to_lowercase());
        if excluded.contains(&vid_low)
            || (!key_low.is_empty() && excluded.contains(&key_low))
            || (!pair_low.trim_matches(':').is_empty() && excluded.contains(&pair_low))
        {
            continue;
        }
        let a_low = tr.artist.trim().to_lowercase();
        if !a_low.is_empty() {
            let cnt = artist_counts.entry(a_low).or_insert(0);
            if *cnt >= 2 {
                continue;
            }
            *cnt += 1;
        }
        filtered.push(tr);
    }
    filtered
}

static LIBRARY_EDIT: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

#[tauri::command]
pub async fn reorganize_music_library_cmd(
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let _operation = LIBRARY_EDIT.lock().await;
    let (m_dir, scan_seq) = {
        let mut st = state.inner.lock().await;
        let seq = st.next_music_scan_seq();
        (resolve_music_dir(&st.config).0, seq)
    };
    let srv_scan = state.media_server.clone();
    let (moved, total, moved_map, moved_records, errors, scanned) = tokio::task::spawn_blocking(move || -> Result<_, String> {
        let (moved, total, moved_map, moved_records, errors) = reorganize_music_library_detailed(&m_dir);
        let scanned = scan_music_library(&m_dir, &srv_scan);
        Ok((moved, total, moved_map, moved_records, errors, scanned))
    })
    .await
    .map_err(|e| e.to_string())??;

    let live_new_paths: HashSet<String> = moved_map
        .values()
        .map(|p| crate::library::norm_path_key(p))
        .collect();
    for old_path in moved_map.keys() {
        if !live_new_paths.contains(&crate::library::norm_path_key(old_path)) {
            state.media_server.remove_path(std::path::Path::new(old_path));
        }
    }

    let mut st = state.inner.lock().await;
    let mut playlists = st.config.music_playlists.clone();
    let mut favorites = st.config.music_favorites.clone();
    let mut history = st.download_history.clone();
    let mut play_stats = st.config.play_stats.clone();
    apply_moved_path_map(
        &moved_map,
        &mut playlists,
        &mut favorites,
        &mut history,
        &mut play_stats,
    );
    st.config.music_playlists = playlists;
    st.config.music_favorites = favorites;
    st.config.play_stats = play_stats;
    st.download_history = history;
    if !moved_map.is_empty() {
        let moved_norm: HashMap<String, &String> = moved_map
            .iter()
            .map(|(k, v)| (crate::library::norm_path_key(k), v))
            .collect();
        for target in st.last_moved_paths.values_mut() {
            if let Some(next_path) = moved_map
                .get(target.as_str())
                .or_else(|| moved_norm.get(&crate::library::norm_path_key(target)).copied())
            {
                *target = next_path.clone();
            }
        }
        for (old_p, new_p) in &moved_map {
            st.last_moved_paths.insert(old_p.clone(), new_p.clone());
        }
        if st.last_moved_paths.len() > 2000 {
            st.last_moved_paths = moved_map.clone();
        }
    }
    if !moved_records.is_empty() {
        for rec in moved_records {
            let old_key = crate::library::norm_path_key(&rec.old_path);
            for prev in &mut st.last_moved_records {
                if crate::library::norm_path_key(&prev.new_path) == old_key
                    && prev.new_identity == rec.old_identity
                {
                    prev.new_path = rec.new_path.clone();
                    prev.new_identity = rec.new_identity.clone();
                }
            }
            st.last_moved_records.retain(|prev| {
                !(crate::library::norm_path_key(&prev.old_path) == old_key
                    && prev.old_identity == rec.old_identity)
            });
            st.last_moved_records.push(rec);
        }
        if st.last_moved_records.len() > 2000 {
            let excess = st.last_moved_records.len() - 2000;
            st.last_moved_records.drain(0..excess);
        }
    }
    save_config(&st.config, Some(&st.config_path))?;
    save_history(&st.download_history, Some(&st.history_path))?;
    st.apply_music_library_scan(scan_seq, scanned);
    if !errors.is_empty() {
        let joined = errors.join("; ");
        st.add_log(format!("Ошибка сортировки медиатеки: {joined}"), "error");
        st.notify(joined.clone(), "error");
        st.bump();
        return Err(joined);
    }
    st.notify(
        format!("Умная сортировка: перемещено {moved} из {total} треков"),
        if moved > 0 { "success" } else { "info" },
    );
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn probe_phone_lan_sync(
    target: String,
    pin: Option<String>,
) -> Result<LanSyncManifest, String> {
    let (_, _, manifest) = fetch_phone_lan_manifest(&target, pin.as_deref()).await?;
    Ok(manifest)
}

#[tauri::command]
pub async fn pull_phone_lan_sync(
    target: String,
    pin: Option<String>,
    import_profile: bool,
    selected_indices: Option<Vec<usize>>,
    pull_playlists: Option<bool>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let (base_url, token, manifest) = fetch_phone_lan_manifest(&target, pin.as_deref()).await?;
    let (m_dir, v_dir, smart_folders, existing_filenames, existing_video_filenames) = {
        let st = state.inner.lock().await;
        let m_dir = resolve_music_dir(&st.config).0;
        let v_dir = resolve_video_dir(&st.config).0;
        let mut names = HashSet::new();
        for t in &st.music_library {
            let fname_low = t.filename.to_lowercase();
            names.insert(fname_low.clone());
            let art_low = t.artist.trim().to_lowercase();
            if !art_low.is_empty() && art_low != "локальная медиатека" {
                names.insert(format!("{art_low}::{fname_low}"));
            }
        }
        let mut v_names = HashSet::new();
        for t in &st.video_library {
            let fname_low = t.filename.to_lowercase();
            v_names.insert(fname_low.clone());
            let art_low = t.artist.trim().to_lowercase();
            let is_quality_dir = matches!(
                art_low.as_str(),
                "360p" | "480p" | "640x480" | "720p" | "1080p" | "1440p" | "2160p" | "max"
            );
            if !art_low.is_empty() && art_low != "локальная медиатека" && !is_quality_dir {
                v_names.insert(format!("{art_low}::{fname_low}"));
            }
        }
        (m_dir, v_dir, st.config.smart_folders, names, v_names)
    };
    let sel_set: Option<HashSet<usize>> = selected_indices.map(|v| v.into_iter().collect());

    let pull = pull_tracks_from_phone_lan_selective(
        &base_url,
        &token,
        &manifest,
        &m_dir,
        &v_dir,
        smart_folders,
        &existing_filenames,
        &existing_video_filenames,
        sel_set.as_ref(),
    )
    .await?;

    let (m_scan_seq, v_scan_seq) = {
        let mut st = state.inner.lock().await;
        let m_seq = st.next_music_scan_seq();
        let v_seq = if pull.downloaded_videos > 0
            || manifest.tracks.iter().any(|t| t.is_video)
        {
            Some(st.next_video_scan_seq())
        } else {
            None
        };
        (m_seq, v_seq)
    };
    let srv_m = state.media_server.clone();
    let srv_v = state.media_server.clone();
    let m_dir_scan = m_dir.clone();
    let v_dir_scan = v_dir.clone();
    let (scanned_music, scanned_video) = tokio::join!(
        tokio::task::spawn_blocking(move || scan_music_library(&m_dir_scan, &srv_m)),
        async move {
            if v_scan_seq.is_some() {
                Some(tokio::task::spawn_blocking(move || scan_video_library(&v_dir_scan, &srv_v)).await)
            } else {
                None
            }
        }
    );

    let mut st = state.inner.lock().await;
    if let Ok(m) = scanned_music {
        st.apply_music_library_scan(m_scan_seq, m);
    }
    if let (Some(v_seq), Some(Ok(v))) = (v_scan_seq, scanned_video) {
        st.apply_video_library_scan(v_seq, v);
    }
    let mut subs_added = 0usize;
    let mut pls_added = 0usize;
    let mut hist_added = 0usize;
    let want_playlists = pull_playlists.unwrap_or(true);
    if import_profile {
        let lib_snapshot = st.music_library.clone();
        let mut cfg_clone = st.config.clone();
        let mut hist_clone = st.download_history.clone();
        let mut prof = manifest.profile.clone();
        // Remap incoming phone history paths to local Desktop library paths so anti-duplicate works.
        if !prof.download_history.is_empty() {
            let local_by_name: HashMap<String, String> = st
                .music_library
                .iter()
                .chain(st.video_library.iter())
                .map(|t| (t.filename.to_lowercase(), t.path.clone()))
                .collect();
            for h in &mut prof.download_history {
                let leaf = std::path::Path::new(&h.file_path.replace('\\', "/"))
                    .file_name()
                    .and_then(|s| s.to_str())
                    .unwrap_or("")
                    .to_lowercase();
                if let Some(mapped) = local_by_name.get(&leaf) {
                    h.file_path = mapped.clone();
                } else {
                    h.file_path.clear();
                }
            }
        }
        if !want_playlists {
            prof.playlists.clear();
            prof.favorite_filenames.clear();
            prof.favorite_paths.clear();
        }
        let (sa, pa, ha) = apply_profile_backup(
            &mut cfg_clone,
            &mut hist_clone,
            &lib_snapshot,
            prof,
        );
        cfg_clone.video_formats = st.config.video_formats.clone();
        cfg_clone.video_audio = st.config.video_audio.clone();
        cfg_clone.smart_folders = st.config.smart_folders;
        cfg_clone.theme = st.config.theme.clone();
        cfg_clone.minimize_to_tray = st.config.minimize_to_tray;
        cfg_clone.media_keys_enabled = st.config.media_keys_enabled;
        cfg_clone.max_concurrent = st.config.max_concurrent;
        cfg_clone.clipboard_watch = st.config.clipboard_watch;
        st.config = cfg_clone;
        state
            .minimize_to_tray_flag
            .store(st.config.minimize_to_tray, Ordering::Relaxed);
        state
            .media_keys_flag
            .store(st.config.media_keys_enabled, Ordering::Relaxed);
        st.download_history = hist_clone;
        subs_added = sa;
        pls_added = pa;
        hist_added = ha;
    }
    if want_playlists {
        let lib_snapshot = st.music_library.clone();
        let resolve_by_name = |fname: &str| -> Option<String> {
            let safe_stem = sanitize_folder_segment(
                std::path::Path::new(fname).file_stem().and_then(|s| s.to_str()).unwrap_or(fname),
                "track",
            );
            let fn_ext = std::path::Path::new(fname).extension().and_then(|s| s.to_str()).unwrap_or("");
            let sanitized_fnm = if fn_ext.is_empty() {
                safe_stem
            } else {
                format!("{safe_stem}.{fn_ext}")
            };
            lib_snapshot
                .iter()
                .find(|t| t.filename.eq_ignore_ascii_case(fname))
                .or_else(|| lib_snapshot.iter().find(|t| t.filename.eq_ignore_ascii_case(&sanitized_fnm)))
                .map(|t| t.path.clone())
        };
        for fav in &manifest.favorite_filenames {
            if let Some(p) = resolve_by_name(fav) {
                if !st.config.music_favorites.contains(&p) {
                    st.config.music_favorites.push(p);
                }
            }
        }
        for mpl in &manifest.playlists {
            let paths: Vec<String> = mpl.track_filenames.iter().filter_map(|f| resolve_by_name(f)).collect();
            if let Some(ex) = st.config.music_playlists.iter_mut().find(|p| p.name.eq_ignore_ascii_case(&mpl.name)) {
                for p in paths {
                    if !ex.track_paths.contains(&p) {
                        ex.track_paths.push(p);
                    }
                }
            } else {
                st.config.music_playlists.push(MusicPlaylist {
                    id: format!("pl_{}", &uuid::Uuid::new_v4().to_string()[..8]),
                    name: mpl.name.clone(),
                    track_paths: paths,
                    online_tracks: Vec::new(),
                });
                pls_added += 1;
            }
        }
    }

    let now_epoch = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    st.config.saved_lan_peers.retain(|p| p.target != base_url);
    st.config.saved_lan_peers.insert(
        0,
        SavedLanPeer {
            name: pull.host_name.clone(),
            target: base_url,
            pin: token,
            last_sync_epoch: now_epoch,
        },
    );
    st.config.saved_lan_peers.truncate(8);

    let _ = save_config(&st.config, Some(&st.config_path));
    let _ = save_history(&st.download_history, Some(&st.history_path));
    st.add_log(
        format!(
            "Синхронизация с {}: скачано треков {}, обложек {}, .lrc {}, подписок +{}, плейлистов +{}",
            pull.host_name, pull.downloaded_tracks, pull.covers_imported, pull.lyrics_downloaded, subs_added, pls_added
        ),
        "success",
    );
    st.notify(
        format!(
            "С телефона {}: треков +{}, обложек +{}, текстов +{}, плейлистов +{} (история +{})",
            pull.host_name, pull.downloaded_tracks, pull.covers_imported, pull.lyrics_downloaded, pls_added, hist_added
        ),
        "success",
    );
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn set_compact_mini_mode(
    compact: bool,
    window: tauri::WebviewWindow,
    state: State<'_, SharedBackend>,
) -> Result<bool, String> {
    if compact {
        let was_max = window.is_maximized().unwrap_or(false);
        let cur_size = window.inner_size().ok();
        let cur_pos = window.outer_position().ok();
        let scale = window.scale_factor().unwrap_or(1.0).max(0.5);
        {
            let mut g = state.compact_restore_bounds.lock().await;
            let (w, h) = cur_size
                .map(|s| ((s.width as f64) / scale, (s.height as f64) / scale))
                .unwrap_or((1240.0, 840.0));
            let (x, y) = cur_pos.map(|p| (p.x, p.y)).unwrap_or((100, 100));
            *g = Some((w.max(960.0), h.max(640.0), x, y, was_max));
        }
        let _ = window.unmaximize();
        window
            .set_min_size(Some(tauri::LogicalSize::new(380.0, 180.0)))
            .map_err(|e| format!("Ошибка min_size: {e}"))?;
        window
            .set_size(tauri::LogicalSize::new(430.0, 218.0))
            .map_err(|e| format!("Ошибка resize: {e}"))?;
        let _ = window.set_always_on_top(true);
    } else {
        let _ = window.set_always_on_top(false);
        let prev = state.compact_restore_bounds.lock().await.take();
        window
            .set_min_size(Some(tauri::LogicalSize::new(960.0, 640.0)))
            .map_err(|e| format!("Ошибка min_size: {e}"))?;
        if let Some((w, h, x, y, was_max)) = prev {
            let _ = window.set_size(tauri::LogicalSize::new(w, h));
            let _ = window.set_position(tauri::PhysicalPosition::new(x, y));
            if was_max {
                let _ = window.maximize();
            }
        } else {
            let _ = window.set_size(tauri::LogicalSize::new(1240.0, 840.0));
        }
    }
    Ok(compact)
}

#[tauri::command]
pub async fn pick_image_file() -> Result<Option<String>, String> {
    let picked = tokio::task::spawn_blocking(|| {
        rfd::FileDialog::new()
            .add_filter("Обложка (JPG/PNG/WEBP)", &["jpg", "jpeg", "png", "webp"])
            .pick_file()
            .map(|p| p.to_string_lossy().to_string())
    })
    .await
    .map_err(|e| e.to_string())?;
    Ok(picked)
}

#[tauri::command]
pub async fn pick_m3u_file() -> Result<Option<String>, String> {
    let picked = tokio::task::spawn_blocking(|| {
        rfd::FileDialog::new()
            .add_filter("Плейлист M3U/M3U8", &["m3u", "m3u8"])
            .pick_file()
            .map(|p| p.to_string_lossy().to_string())
    })
    .await
    .map_err(|e| e.to_string())?;
    Ok(picked)
}

#[tauri::command]
pub async fn export_m3u_playlist_cmd(
    playlist_id: String,
    state: State<'_, SharedBackend>,
) -> Result<Option<String>, String> {
    let (pl, lib) = {
        let st = state.inner.lock().await;
        let found = st
            .config
            .music_playlists
            .iter()
            .find(|p| p.id == playlist_id)
            .cloned()
            .ok_or_else(|| "Плейлист не найден.".to_string())?;
        (found, st.music_library.clone())
    };
    let content = export_m3u8_content(&pl, &lib);
    let def_name = format!("{}.m3u8", crate::library::sanitize_folder_segment(&pl.name, "playlist"));
    let picked = tokio::task::spawn_blocking(move || {
        rfd::FileDialog::new()
            .set_file_name(&def_name)
            .add_filter("M3U8 Playlist", &["m3u8", "m3u"])
            .save_file()
    })
    .await
    .map_err(|e| e.to_string())?;
    let Some(dest) = picked else {
        return Ok(None);
    };
    std::fs::write(&dest, content).map_err(|e| format!("Ошибка записи M3U8: {e}"))?;
    let mut st = state.inner.lock().await;
    st.notify(format!("Плейлист «{}» экспортирован в M3U8", pl.name), "success");
    st.bump();
    Ok(Some(dest.to_string_lossy().to_string()))
}

#[tauri::command]
pub async fn import_m3u_playlist_cmd(
    file_path: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let chosen = match file_path {
        Some(p) if !p.trim().is_empty() => Some(PathBuf::from(p)),
        _ => tokio::task::spawn_blocking(|| {
            rfd::FileDialog::new()
                .add_filter("M3U/M3U8 Playlist", &["m3u", "m3u8"])
                .pick_file()
        })
        .await
        .map_err(|e| e.to_string())?,
    };
    let Some(path) = chosen else {
        let st = state.inner.lock().await;
        return Ok(st.snapshot());
    };
    let raw = tokio::fs::read_to_string(&path)
        .await
        .map_err(|e| format!("Ошибка чтения M3U: {e}"))?;
    let fallback_name = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("Импорт M3U")
        .to_string();
    let mut st = state.inner.lock().await;
    let pl = parse_m3u_playlist_with_base(&raw, &fallback_name, &st.music_library, path.parent());
    let added_cnt = pl.track_paths.len() + pl.online_tracks.len();
    let pl_name = pl.name.clone();
    st.config.music_playlists.push(pl);
    save_config(&st.config, Some(&st.config_path))?;
    st.notify(format!("Плейлист «{pl_name}» импортирован (треков: {added_cnt})"), "success");
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn record_play_stat(
    key: String,
    title: String,
    artist: String,
    added_seconds: u64,
    increment_play: bool,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let clean_key = key.trim();
    if clean_key.is_empty() {
        return Ok(());
    }
    let now_epoch = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let mut st = state.inner.lock().await;
    let today = now_epoch / 86_400;
    st.config.listening_days.retain(|d,_| (today.saturating_sub(364)..=today).contains(d));
    let counts = st.config.listening_days.entry(today).or_default();
    counts[0] = counts[0].saturating_add(u64::from(increment_play));
    counts[1] = counts[1].saturating_add(added_seconds);
    if let Some(stat) = st.config.play_stats.iter_mut().find(|s| s.key == clean_key) {
        if increment_play {
            stat.play_count += 1;
        }
        stat.total_seconds += added_seconds;
        stat.last_played_epoch = now_epoch;
        if !title.trim().is_empty() {
            stat.title = title.trim().to_string();
        }
        if !artist.trim().is_empty() {
            stat.artist = artist.trim().to_string();
        }
    } else {
        st.config.play_stats.push(PlayStatEntry {
            key: clean_key.to_string(),
            title: title.trim().to_string(),
            artist: artist.trim().to_string(),
            play_count: if increment_play { 1 } else { 0 },
            total_seconds: added_seconds,
            last_played_epoch: now_epoch,
        });
    }
    st.config.play_stats.sort_by(|a, b| b.last_played_epoch.cmp(&a.last_played_epoch));
    st.config.play_stats.truncate(400);
    let _ = save_config(&st.config, Some(&st.config_path));
    st.bump();
    Ok(())
}

#[tauri::command]
pub async fn clear_play_stats(state: State<'_, SharedBackend>) -> Result<RuntimeSnapshot, String> {
    let mut st = state.inner.lock().await;
    st.config.play_stats.clear();
    st.config.listening_days.clear();
    save_config(&st.config, Some(&st.config_path))?;
    st.notify("Статистика прослушиваний очищена", "info");
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn save_video_position(
    key: String,
    seconds: u64,
    state: State<'_, SharedBackend>,
) -> Result<(), String> {
    let clean = key.trim();
    if clean.is_empty() {
        return Ok(());
    }
    let mut st = state.inner.lock().await;
    if seconds == 0 {
        st.config.video_positions.remove(clean);
    } else {
        st.config.video_positions.insert(clean.to_string(), seconds);
        if st.config.video_positions.len() > 300 {
            let first_key = st.config.video_positions.keys().next().cloned();
            if let Some(k) = first_key {
                st.config.video_positions.remove(&k);
            }
        }
    }
    let _ = save_config(&st.config, Some(&st.config_path));
    Ok(())
}

#[tauri::command]
pub async fn save_custom_eq_preset(
    name: String,
    bands: Vec<f32>,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let cleaned = name.trim();
    if cleaned.is_empty() {
        return Err("Введите имя пресета EQ.".into());
    }
    let mut norm_bands = bands;
    norm_bands.resize(10, 0.0);
    for b in &mut norm_bands {
        *b = if b.is_finite() { b.clamp(-12.0, 12.0) } else { 0.0 };
    }
    let mut st = state.inner.lock().await;
    if let Some(ex) = st.config.custom_eq_presets.iter_mut().find(|p| p.name.eq_ignore_ascii_case(cleaned)) {
        ex.bands = norm_bands.clone();
    } else {
        st.config.custom_eq_presets.push(CustomEqPreset {
            name: cleaned.to_string(),
            bands: norm_bands.clone(),
        });
    }
    st.config.eq_preset = format!("user:{cleaned}");
    st.config.eq_bands = norm_bands;
    st.config = st.config.normalized();
    save_config(&st.config, Some(&st.config_path))?;
    st.notify(format!("Пресет EQ «{cleaned}» сохранён"), "success");
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn delete_custom_eq_preset(
    name: String,
    state: State<'_, SharedBackend>,
) -> Result<RuntimeSnapshot, String> {
    let trimmed = name.trim();
    let mut st = state.inner.lock().await;
    st.config.custom_eq_presets.retain(|p| !p.name.eq_ignore_ascii_case(trimmed));
    if let Some(active_user) = st.config.eq_preset.strip_prefix("user:") {
        if active_user.eq_ignore_ascii_case(trimmed) {
            st.config.eq_preset = "normal".to_string();
            st.config.eq_bands = vec![0.0; 10];
        }
    }
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(st.snapshot())
}

#[tauri::command]
pub async fn test_network_proxy(
    proxy: Option<String>,
    state: State<'_, SharedBackend>,
) -> Result<String, String> {
    let eff = match proxy {
        Some(p) if !p.trim().is_empty() => normalize_proxy_setting(Some(&p)),
        _ => state.inner.lock().await.config.proxy.clone(),
    };
    test_network_proxy_connection(&eff).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::youtube::resolve_online_streams;

    #[tokio::test]
    #[ignore = "requires live internet access"]
    async fn live_online_music_playback_proxy_smoke() {
        let srv = LocalMediaServer::start(|| "auto".to_string())
            .await
            .expect("LocalMediaServer failed to bind");

        let sc_tracks = search_soundcloud("ДИНАСТИЯ VILLIAN", "auto")
            .await
            .expect("SoundCloud search failed");
        let sc_pick = sc_tracks
            .first()
            .expect("No playable SoundCloud track found");
        let sc_bundle = resolve_soundcloud_stream(
            &sc_pick.url,
            &sc_pick.id,
            sc_pick.stream_hint.as_deref(),
            "auto",
            "none",
            None,
        )
        .await
        .expect("Failed to resolve SoundCloud playback stream");
        let proxied_sc = srv.register_remote(sc_bundle.stream_url, sc_bundle.headers);
        let client = crate::presets::build_http_client("direct", 12).unwrap();
        let resp = client.get(&proxied_sc).send().await.expect("Proxy GET failed");
        assert!(
            resp.status().is_success(),
            "Expected 2xx from local SC proxy, got {}",
            resp.status()
        );
        let body = resp.bytes().await.unwrap();
        assert!(!body.is_empty(), "SC proxy returned empty payload");

        let ytm_tracks = search_ytmusic("Never Gonna Give You Up", "auto", "none", None)
            .await
            .expect("YT Music search failed");
        let ytm_pick = ytm_tracks.first().expect("No YT Music track found");
        let ytm_bundle = resolve_online_streams(&ytm_pick.url, true, "auto", "none", None)
            .await
            .expect("Failed to resolve YT Music playback stream");
        let proxied_ytm = srv.register_remote(ytm_bundle.stream_url, ytm_bundle.headers);
        assert!(proxied_ytm.starts_with("http://127.0.0.1:"));
        println!(
            "[LIVE MUSIC PLAY] SC_bytes={} YTM_proxied={}",
            body.len(),
            proxied_ytm
        );
    }

    #[test]
    fn resolve_confirm_download_urls_rejects_empty_playlist_selection() {
        let prompt_urls = vec!["https://youtube.com/playlist?list=PL123".to_string()];
        let err = resolve_confirm_download_urls(Some(vec![]), &prompt_urls)
            .expect_err("empty selection must return error");
        assert!(err.contains("Выберите хотя бы один"), "unexpected err: {err}");

        let ok_non_empty = resolve_confirm_download_urls(
            Some(vec!["https://youtube.com/watch?v=dQw4w9WgXcQ".into()]),
            &prompt_urls,
        )
        .expect("non-empty selection should succeed");
        assert_eq!(ok_non_empty.len(), 1);
    }

    #[test]
    fn normalize_library_path_strips_windows_verbatim_prefixes() {
        let p1 = PathBuf::from(r"\\?\C:\Users\Test\Music\track.mp3");
        assert_eq!(normalize_library_path(p1), PathBuf::from(r"C:\Users\Test\Music\track.mp3"));
        let p2 = PathBuf::from(r"\\?\UNC\server\share\track.mp3");
        assert_eq!(normalize_library_path(p2), PathBuf::from(r"\\server\share\track.mp3"));
    }

    #[test]
    fn prepare_potok_seed_clears_seed_id_on_mood_or_seedless() {
        let (sid_mood, q_mood) = prepare_potok_seed(
            "dQw4w9WgXcQ",
            Some("Never Gonna Give You Up"),
            Some("Rick Astley"),
            Some("energy"),
            Some(false),
            &[],
            &[],
            &[],
        );
        assert!(sid_mood.is_empty(), "mood request must clear seed_id");
        assert_eq!(q_mood, "phonk electronic workout hits");

        let (sid_seedless, _) = prepare_potok_seed(
            "dQw4w9WgXcQ",
            None,
            None,
            Some("all"),
            Some(true),
            &[],
            &[],
            &[],
        );
        assert!(sid_seedless.is_empty(), "seedless=true must clear seed_id");
    }

    #[tokio::test]
    async fn apply_worker_finished_state_decrements_workers_and_resets_cancelling_all() {
        let backend = SharedBackend::new().await.expect("SharedBackend::new");
        let mut st = backend.inner.lock().await;
        st.active_workers = 1;
        st.cancelling_all = true;
        st.queue.push(QueueItem {
            resume_id: String::new(),
            album_group: String::new(),
            item_id: 42,
            url: "https://example.com/v".into(),
            title: Some("Sample".into()),
            section: "music".into(),
            quality: "mp3_320".into(),
            status: "downloading".into(),
            stage_label: "Загрузка".into(),
            percent: Some(50.0),
            ..Default::default()
        });
        apply_worker_finished_state(&mut st, 42, false, true, None, None);
        assert_eq!(st.active_workers, 0);
        assert!(!st.cancelling_all);
        let snap = st.snapshot();
        let item = snap.queue.iter().find(|q| q.item_id == 42).unwrap();
        assert_eq!(item.status, "cancelled");
        assert_eq!(item.stage_label, "Отменено");
    }

    #[test]
    fn filter_radio_candidates_excludes_artist_title_pairs() {
        let mk = |id: &str, artist: &str, title: &str| SearchResultEntry {
            id: id.into(),
            url: format!("https://music.youtube.com/watch?v={id}"),
            title: title.into(),
            artist: artist.into(),
            album: String::new(),
            duration_seconds: 180,
            duration_label: String::new(),
            thumbnail_url: None,
            view_count_text: String::new(),
            published_ago: String::new(),
            is_music: true,
            source: "ytmusic".into(),
            stream_hint: None,
        };
        let raw = vec![
            mk("v1", "Artist A", "Midnight Song"),
            mk("v2", "Artist B", "Fresh Track"),
        ];
        let exclude = vec!["artist a::midnight song".to_string()];
        let out = filter_radio_candidates(raw, Some(&exclude));
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].id, "v2");
    }

    #[tokio::test]
    async fn try_enqueue_item_allows_distinct_qualities_and_skips_repeat_same_variant() {
        let dir = std::env::temp_dir().join(format!("ytdl_state_dup_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let f720 = dir.join("clip_720.mp4");
        let f1080 = dir.join("clip_1080.mp4");
        std::fs::write(&f720, b"720p").unwrap();
        std::fs::write(&f1080, b"1080p").unwrap();

        let backend = SharedBackend::new().await.expect("SharedBackend::new");
        let mut st = backend.inner.lock().await;
        st.download_history.clear();
        st.queue.clear();
        st.config.skip_duplicates = true;

        let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
        record_completed_download(&mut st.download_history, url, "Clip", "Author", "", "video", "720p", "original", &f720);

        let mk_item = |quality: &str| QueueItem {
            resume_id: String::new(),
            album_group: String::new(),
            item_id: 0,
            url: url.into(),
            section: "video".into(),
            quality: quality.into(),
            audio: "original".into(),
            status: "pending".into(),
            title: Some("Clip".into()),
            ..Default::default()
        };

        // 720p repeat is blocked when 720p file exists
        assert!(!st.try_enqueue_item(mk_item("720p"), false));
        // 1080p is NOT blocked by 720p
        assert!(st.try_enqueue_item(mk_item("1080p"), false));
        // While 1080p is pending, a second 1080p enqueue is blocked by active queue
        assert!(!st.try_enqueue_item(mk_item("1080p"), false));

        // Finish 1080p -> both history records remain, repeat 1080p is blocked, missing file allows redownload
        let iid = st.queue.last().unwrap().item_id;
        apply_worker_finished_state(&mut st, iid, true, false, Some(f1080.clone()), None);
        assert_eq!(st.download_history.len(), 2);
        assert!(!st.try_enqueue_item(mk_item("1080p"), false));

        std::fs::remove_file(&f1080).unwrap();
        assert!(st.try_enqueue_item(mk_item("1080p"), false));

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn section_matches_scopes_music_and_video_independently() {
        assert!(section_matches("music", None));
        assert!(section_matches("video", None));
        assert!(section_matches("music", Some("music")));
        assert!(!section_matches("video", Some("music")));
        assert!(section_matches("video", Some("video")));
        assert!(!section_matches("music", Some("video")));
    }

    #[tokio::test]
    async fn independent_music_and_video_scan_seqs_do_not_drop_each_other() {
        let backend = SharedBackend::new().await.expect("SharedBackend::new");
        let mut st = backend.inner.lock().await;
        st.music_library.clear();
        st.video_library.clear();

        let m_seq = st.next_music_scan_seq();
        let v_seq = st.next_video_scan_seq();

        let music_track = MediaLibraryTrack {
            file_identity: None,
            id: "m1".into(),
            path: "C:\\Music\\m1.mp3".into(),
            filename: "m1.mp3".into(),
            title: "Song".into(),
            artist: "Artist".into(),
            album: "LP".into(),
            format: "MP3".into(),
            duration_seconds: 120,
            duration_label: "2:00".into(),
            size_bytes: 1000,
            modified_epoch: 1,
            stream_url: String::new(),
            cover_url: None,
            is_video: false,
            subtitle_paths: Vec::new(),
            has_lrc: false,
            lrc_path: None,
            genre: String::new(),
            year: String::new(),
            track_number: None,
        };
        let video_track = MediaLibraryTrack {
            file_identity: None,
            id: "v1".into(),
            path: "C:\\Videos\\v1.mp4".into(),
            filename: "v1.mp4".into(),
            title: "Clip".into(),
            artist: "Creator".into(),
            album: String::new(),
            format: "MP4".into(),
            duration_seconds: 60,
            duration_label: "1:00".into(),
            size_bytes: 2000,
            modified_epoch: 1,
            stream_url: String::new(),
            cover_url: None,
            is_video: true,
            subtitle_paths: Vec::new(),
            has_lrc: false,
            lrc_path: None,
            genre: String::new(),
            year: String::new(),
            track_number: None,
        };

        st.apply_video_library_scan(v_seq, vec![video_track]);
        st.apply_music_library_scan(m_seq, vec![music_track]);

        assert_eq!(st.music_library.len(), 1);
        assert_eq!(st.video_library.len(), 1);
        assert_eq!(st.music_library[0].id, "m1");
        assert_eq!(st.video_library[0].id, "v1");
    }

    #[test]
    fn validate_staged_update_for_apply_rejects_and_deletes_corrupted_cache() {
        use sha2::{Digest, Sha256};
        let tmp = std::env::temp_dir().join(format!("ytdl_apply_chk_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&tmp).unwrap();
        let staged = tmp.join("YT.Downloader-v1.3.4.exe");

        let mut good = vec![b'A'; 2048];
        good[0] = b'M';
        good[1] = b'Z';
        let good_hex: String = Sha256::digest(&good).iter().map(|b| format!("{b:02x}")).collect();
        let good_digest = format!("sha256:{good_hex}");

        // Valid staged file passes
        std::fs::write(&staged, &good).unwrap();
        assert!(validate_staged_update_for_apply(&staged, Some(good.len() as u64), Some(&good_digest), 1024).is_ok());
        assert!(staged.exists());

        // Corrupted SHA-256 fails and deletes cached file
        let mut bad = good.clone();
        bad[10] ^= 0xFF;
        std::fs::write(&staged, &bad).unwrap();
        let err = validate_staged_update_for_apply(&staged, Some(good.len() as u64), Some(&good_digest), 1024)
            .expect_err("corrupted cache must block apply");
        assert!(err.contains("SHA-256"), "unexpected error: {err}");
        assert!(!staged.exists(), "corrupted cache must be deleted");

        // Wrong size fails and deletes cached file
        std::fs::write(&staged, &good[..1500]).unwrap();
        assert!(validate_staged_update_for_apply(&staged, Some(good.len() as u64), Some(&good_digest), 1024).is_err());
        assert!(!staged.exists());

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[test]
    fn resolve_confirm_download_urls_keeps_trailing_urls_after_playlist() {
        let prompt = vec![
            "https://www.youtube.com/playlist?list=PL123456".to_string(),
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ".to_string(),
        ];
        let sel = Some(vec!["https://www.youtube.com/watch?v=jNQXAC9IVRw".to_string()]);
        let out = resolve_confirm_download_urls(sel, &prompt).unwrap();
        assert_eq!(out.len(), 2);
        assert!(out.iter().any(|u| u.contains("jNQXAC9IVRw")));
        assert!(out.iter().any(|u| u.contains("dQw4w9WgXcQ")));
    }
}

fn watchable(url: &str) -> bool {
    let Ok(u) = url::Url::parse(url) else {
        return false;
    };
    let Some(host) = u.host_str() else {
        return false;
    };
    u.scheme() == "https"
        && u.username().is_empty()
        && u.password().is_none()
        && ["youtube.com", "youtu.be", "soundcloud.com", "spotify.com"]
            .iter()
            .any(|d| host == *d || host.ends_with(&format!(".{d}")))
        && !u.query_pairs().any(|(k, _)| {
            matches!(
                k.to_ascii_lowercase().as_str(),
                "token" | "key" | "secret_token" | "sig" | "signature" | "auth" | "access_token"
            )
        })
}

fn list_key(row: &PlaylistEntry) -> String {
    if row.entry_id.is_empty() {
        extract_canonical_media_key(&row.url, None, None)
    } else {
        row.entry_id.clone()
    }
}

#[tauri::command]
pub async fn music_automation(
    action: String,
    value: String,
    state: State<'_, SharedBackend>,
) -> Result<String, String> {
    if action == "sync" {
        return sync_watched(state.inner()).await;
    }
    let mut st = state.inner.lock().await;
    match action.as_str() {
        "remove" => st.config.watched_music.retain(|p| p.id != value),
        "add" => {
            let p = &st.prompt;
            if !p.is_playlist
                || p.urls.first() != Some(&value)
                || p.playlist_entries.is_empty()
                || !watchable(&value)
            {
                return Err("Откройте список треков публичного плейлиста".into());
            }
            if st.config.watched_music.iter().any(|l| l.url == value) {
                return Ok("Подписка уже включена".into());
            }
            let list = crate::config::WatchedMusic {
                id: uuid::Uuid::new_v4().to_string(),
                url: value.clone(),
                title: p
                    .metadata
                    .as_ref()
                    .map(|m| m.title.clone())
                    .filter(|s| !s.is_empty())
                    .unwrap_or(value),
                seen: p.playlist_entries.iter().map(list_key).collect(),
            };
            st.config.watched_music.push(list);
            st.notify("Автозагрузка только новых треков включена", "info");
        }
        _ => return Err("Неизвестная команда".into()),
    }
    save_config(&st.config, Some(&st.config_path))?;
    st.bump();
    Ok(String::new())
}

async fn sync_watched(state: &SharedBackend) -> Result<String, String> {
    let (lists, proxy, cb, cf, token) = {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        if st.checking_music {
            return Err("Проверка уже запущена".into());
        }
        st.checking_music = true;
        let c = &st.config;
        (
            c.watched_music.clone(),
            c.proxy.clone(),
            c.cookies_browser.clone(),
            c.cookies_file.clone(),
            c.po_token.clone(),
        )
    };
    let mut failed = 0usize;
    let mut added = 0usize;
    for list in lists {
        if state.exit_requested_flag.load(Ordering::SeqCst) {
            break;
        }
        if !watchable(&list.url) {
            failed += 1;
            continue;
        }
        let spotify = classify_url(&list.url) == MediaUrlKind::Spotify;
        let rows = if spotify {
            fetch_spotify_collection(&list.url, &proxy).await.map(|c| {
                c.tracks
                    .into_iter()
                    .map(|t| PlaylistEntry {
                        entry_id: t.id,
                        url: t.url,
                        title: t.title,
                        channel: t.artist,
                        duration_str: t.duration_label,
                    })
                    .collect()
            })
        } else {
            fetch_playlist_entries_with_po_token(
                &list.url,
                &proxy,
                &cb,
                cf.as_deref(),
                token.as_deref(),
            )
            .await
        };
        let Ok(rows) = rows else {
            failed += 1;
            continue;
        };
        let mut st = state.inner.lock().await;
        let Some(idx) = st.config.watched_music.iter().position(|v| v.id == list.id) else {
            continue;
        };
        let mut seen = list.seen;
        let fmt = st.config.default_music_format.clone();
        for row in rows {
            let key = list_key(&row);
            if key.is_empty() || seen.contains(&key) || validate_download_url(&row.url).is_err() {
                continue;
            }
            // An uncompleted task already has a Retry action in the queue.
            if st
                .queue
                .iter()
                .any(|q| q.url == row.url && q.section == "music" && q.status == "error")
            {
                continue;
            }
            let source = if spotify {
                "spotify"
            } else if row.url.contains("soundcloud.com") {
                "soundcloud"
            } else {
                "ytmusic"
            };
            let item = SearchResultEntry {
                id: row.entry_id,
                url: row.url,
                title: row.title,
                artist: row.channel,
                album: String::new(),
                duration_seconds: 0,
                duration_label: row.duration_str,
                thumbnail_url: None,
                view_count_text: String::new(),
                published_ago: String::new(),
                is_music: true,
                source: source.into(),
                stream_hint: None,
            };
            if st.enqueue_single_music_item(item, &fmt, None) {
                added += 1
            }
            seen.insert(key);
        }
        st.bump();
        if !st.queue_dirty {
            st.config.watched_music[idx].seen = seen;
            if save_config(&st.config, Some(&st.config_path)).is_err() {
                failed += 1
            }
        } else {
            failed += 1
        }
        drop(st);
        state.queue_kick.notify_one();
    }
    let mut st = state.inner.lock().await;
    st.checking_music = false;
    if added > 0 || failed > 0 {
        st.notify(
            format!("Плейлисты · добавлено {added} · ошибок {failed}"),
            if failed > 0 { "warn" } else { "success" },
        );
    } else {
        st.add_log("Плейлисты проверены, новых треков нет", "info");
    }
    st.bump();
    Ok(format!(
        "Проверка завершена · добавлено {added} · ошибок {failed}"
    ))
}

#[tauri::command]
pub async fn studio_task(
    operation: String,
    path: String,
    other: String,
    start_ms: u64,
    end_ms: u64,
    state: State<'_, SharedBackend>,
) -> Result<serde_json::Value, String> {
    if operation == "show" {
        let mut st = state.inner.lock().await;
        st.config.merged_tracks.clear();
        save_config(&st.config, Some(&st.config_path))?;
        st.bump();
        return Ok(serde_json::Value::Null);
    }
    let video = matches!(operation.as_str(), "extract" | "clip" | "chapters");
    let (src, track, out, proxy, secondary) = {
        let mut st = state.inner.lock().await;
        st.require_runtime_ready()?;
        let library = if video {
            &st.video_library
        } else {
            &st.music_library
        };
        let track = library
            .iter()
            .find(|t| t.path == path)
            .ok_or("Выберите файл медиатеки")?
            .clone();
        let src = resolve_contained_library_path(&path, &st.config)?.0;
        let out = if operation == "clip" {
            resolve_video_dir(&st.config).0
        } else {
            resolve_music_dir(&st.config).0
        };
        let secondary = if operation == "merge" {
            let item = st
                .music_library
                .iter()
                .find(|m| m.path == other && other != path)
                .ok_or("Копия не найдена")?;
            Some((
                resolve_contained_library_path(&other, &st.config)?.0,
                item.clone(),
            ))
        } else {
            None
        };
        (src, track, out, st.config.proxy.clone(), secondary)
    };
    match operation.as_str() {
        "chapters" => crate::studio::inspect(&src).await,
        "extract" | "clip" => {
            let file =
                crate::studio::export(&src, &out, operation == "extract", start_ms, end_ms).await?;
            Ok(serde_json::json!({"name":file.file_name().unwrap_or_default().to_string_lossy()}))
        }
        "hash" => Ok(serde_json::Value::String(
            crate::studio::fingerprint(&src).await?,
        )),
        "tags" => {
            let seed = SearchResultEntry {
                id: String::new(),
                url: String::new(),
                title: track.title.clone(),
                artist: track.artist.clone(),
                album: track.album.clone(),
                duration_seconds: track.duration_seconds,
                duration_label: track.duration_label,
                thumbnail_url: None,
                view_count_text: String::new(),
                published_ago: String::new(),
                is_music: true,
                source: "local".into(),
                stream_hint: None,
            };
            let (matches, catalog) = probe_track_sources(&seed, &proxy, "none", None).await;
            let candidate = catalog
                .or_else(|| {
                    matches
                        .into_iter()
                        .find(|m| m.match_score >= 65)
                        .map(|m| m.entry)
                })
                .filter(|m| {
                    seed.duration_seconds == 0
                        || m.duration_seconds == 0
                        || m.duration_seconds.abs_diff(seed.duration_seconds) <= 10
                })
                .ok_or("Уверенное совпадение не найдено")?;
            Ok(
                serde_json::json!({"title":candidate.title,"artist":candidate.artist,"album":candidate.album,"cover":candidate.thumbnail_url}),
            )
        }
        "merge" => {
            let (dup, copy) = secondary.ok_or("Копия не найдена")?;
            if crate::studio::fingerprint(&src).await? != crate::studio::fingerprint(&dup).await? {
                return Err("Аудиодорожки различаются".into());
            }
            let path_norm = crate::library::norm_path_key(&path);
            let other_norm = crate::library::norm_path_key(&other);
            let mut st = state.inner.lock().await;
            if st.config.merged_tracks.keys().any(|k| crate::library::norm_path_key(k) == path_norm)
                || !st.music_library.iter().any(|t| crate::library::norm_path_key(&t.path) == path_norm)
            {
                return Err("Основная запись изменилась".into());
            }
            let redirect = |paths: &mut Vec<String>| {
                let mut changed = false;
                for p in paths.iter_mut() {
                    if crate::library::norm_path_key(p) == other_norm {
                        *p = path.clone();
                        changed = true
                    }
                }
                if changed {
                    let mut seen = false;
                    paths.retain(|p| crate::library::norm_path_key(p) != path_norm || !std::mem::replace(&mut seen, true));
                }
            };
            let mut config = st.config.clone();
            redirect(&mut config.music_favorites);
            for pl in &mut config.music_playlists {
                redirect(&mut pl.track_paths)
            }
            for (main, _, _) in config.merged_tracks.values_mut() {
                if crate::library::norm_path_key(main) == other_norm {
                    *main = path.clone()
                }
            }
            config
                .merged_tracks
                .insert(other, (path, copy.size_bytes, copy.modified_epoch));
            save_config(&config, Some(&st.config_path))?;
            st.config = config;
            st.bump();
            Ok(serde_json::Value::Null)
        }
        _ => Err("Неизвестная операция".into()),
    }
}

#[cfg(test)]
mod automation_tests {
    use super::*;
    #[test]
    fn album_retry_excludes_done_cancelled_and_other_albums() {
        let job = |id: u64, name: &str, status: &str| QueueItem {
            item_id: id,
            url: format!("https://music.youtube.com/watch?v={id:011}"),
            quality: "audio_source".into(),
            section: "music".into(),
            album_group: name.into(),
            status: status.into(),
            ..Default::default()
        };
        let mut jobs = [
            job(1, "a", "error"),
            job(2, "a", "done"),
            job(3, "a", "cancelled"),
            job(4, "b", "error"),
            job(5, "a", "error"),
            job(6, "a", "pending"),
        ];
        jobs[4].url = jobs[5].url.clone();
        assert_eq!(
            retry_failed_jobs(&mut jobs, "music", None, Some("a"), None),
            1
        );
        assert_eq!(
            jobs.iter().map(|q| q.status.as_str()).collect::<Vec<_>>(),
            vec!["pending", "done", "cancelled", "error", "error", "pending"]
        );
        assert_eq!(
            retry_failed_jobs(&mut jobs, "music", None, Some("a"), None),
            0
        );
        assert_eq!(
            retry_failed_jobs(&mut jobs, "music", Some(4), None, None),
            1
        );
    }
    #[test]
    fn subscription_uses_public_url_and_persistent_ids() {
        assert!(watchable("https://music.youtube.com/playlist?list=abc"));
        for u in [
            "http://youtube.com/playlist",
            "https://youtube.com.evil.example/playlist",
            "https://soundcloud.com/artist?secret_token=private",
            "https://user@example.com/",
        ] {
            assert!(!watchable(u));
        }
        let item = |id: &str| PlaylistEntry {
            entry_id: id.into(),
            url: format!("https://youtu.be/{id}"),
            title: String::new(),
            duration_str: String::new(),
            channel: String::new(),
        };
        let mut list = crate::config::WatchedMusic {
            id: "1".into(),
            url: "https://music.youtube.com/playlist?list=abc".into(),
            title: "Test".into(),
            seen: [list_key(&item("old"))].into_iter().collect(),
        };
        let mut ids = Vec::new();
        for row in [item("new"), item("old"), item("new")] {
            if list.seen.insert(list_key(&row)) {
                ids.push(row.entry_id);
            }
        }
        assert_eq!(ids, vec!["new"]);
        let restored: crate::config::WatchedMusic =
            serde_json::from_slice(&serde_json::to_vec(&list).unwrap()).unwrap();
        assert_eq!(restored, list);
    }

    #[test]
    fn audio_sponsorblock_enabled_supports_all_and_music_offtopic() {
        assert!(audio_sponsorblock_enabled("all"));
        assert!(audio_sponsorblock_enabled("music_offtopic"));
        assert!(audio_sponsorblock_enabled("sponsor,music_offtopic"));
        assert!(!audio_sponsorblock_enabled("sponsor"));
        assert!(!audio_sponsorblock_enabled("intro,outro"));
        assert!(!audio_sponsorblock_enabled(""));
    }

    #[test]
    fn delete_verified_library_file_rejects_replaced_file_and_preserves_replacement_and_lrc() {
        let dir = tempfile::tempdir().unwrap();
        let a = dir.path().join("song.mp3");
        let lrc = dir.path().join("song.lrc");
        std::fs::write(&a, b"AAAA").unwrap();
        std::fs::write(&lrc, b"LRC_A").unwrap();
        let mtime = std::fs::metadata(&a).unwrap().modified().unwrap();
        let id_a = crate::lyrics::file_identity(&a).expect("identity A");

        // Replace A with B at the exact same path, size, and mtime.
        std::fs::rename(&a, dir.path().join("moved_a.mp3")).unwrap();
        std::fs::write(&a, b"BBBB").unwrap();
        std::fs::File::options().write(true).open(&a).unwrap().set_modified(mtime).unwrap();
        std::fs::write(&lrc, b"LRC_B").unwrap();
        let id_b = crate::lyrics::file_identity(&a).expect("identity B");
        assert_ne!(id_a, id_b);

        assert!(delete_verified_library_file(&a, Some(&id_a)).is_err());
        assert_eq!(std::fs::read(&a).unwrap(), b"BBBB");
        assert_eq!(std::fs::read(&lrc).unwrap(), b"LRC_B");

        assert!(delete_verified_library_file(&a, None).is_err());
        assert_eq!(std::fs::read(&a).unwrap(), b"BBBB");

        let (_is_vid, pinned) = delete_verified_library_file(&a, Some(&id_b)).expect("matching id deletes B");
        assert!(!a.exists());
        assert_eq!(pinned.as_deref(), Some(lrc.as_path()));
    }

    #[tokio::test]
    async fn blocked_dependent_operations_fail_when_runtime_bundle_unhealthy() {
        let backend = SharedBackend::new().await.expect("SharedBackend::new");
        let mut st = backend.inner.lock().await;
        st.dependencies = DependencyStatus {
            yt_dlp_path: None,
            ffmpeg_path: None,
            ffprobe_path: None,
            js_runtime: None,
            ok: false,
            bundle_error: Some("Комплект инструментов повреждён".into()),
        };
        let err = st.require_runtime_ready().expect_err("must block dependent operations");
        assert!(err.contains("повреждён"));
        assert_eq!(st.toast.as_ref().map(|t| t.severity.as_str()), Some("error"));
    }
}
