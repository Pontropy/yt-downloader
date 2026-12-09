use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};

use crate::presets::{
    normalize_audio_mode, normalize_cookies_browser, normalize_cookies_file,
    normalize_proxy_setting, AUDIO_ORIGINAL, DEFAULT_MAX_CONCURRENT, MUSIC_QUALITIES,
    QUALITY_MAX, VIDEO_QUALITIES,
};

pub const DEFAULT_THEME: &str = "nothing-os";
pub const DEFAULT_VIDEO_SUBFOLDER: &str = "YouTube";
pub const DEFAULT_MUSIC_SUBFOLDER: &str = "YouTube Music";

pub const DEFAULT_CUSTOM_PRESETS: &[&str] = &[
    "Музыка",
    "Подкасты",
    "Lo-Fi",
    "Игры",
    "Новинки",
];

pub fn default_config_path() -> PathBuf {
    let home = dirs::home_dir().unwrap_or_else(|| PathBuf::from("."));
    home.join(".config").join("yt-tui").join("config.json")
}

pub fn valid_themes() -> &'static [(&'static str, &'static str)] {
    &[
        ("nothing-os", "Nothing OS (по умолчанию)"),
        ("tokyo-night", "Tokyo Night"),
        ("crimson-black", "Красно-чёрная (Crimson Black)"),
        ("material-3", "Material Design 3 (Dark)"),
        ("material-3-light", "Material Design 3 (Light)"),
        ("catppuccin-mocha", "Catppuccin Mocha"),
        ("dracula", "Dracula"),
        ("nord", "Nord"),
        ("gruvbox", "Gruvbox"),
        ("matrix-cyber", "Matrix (чёрно-зелёная)"),
    ]
}

pub fn is_valid_theme(id: &str) -> bool {
    valid_themes().iter().any(|(k, _)| *k == id)
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct SubscribedChannel {
    pub channel_id: String,
    pub title: String,
    #[serde(default)]
    pub handle: String,
    #[serde(default)]
    pub subscriber_count_text: String,
    #[serde(default)]
    pub avatar_url: Option<String>,
    #[serde(default)]
    pub banner_url: Option<String>,
    #[serde(default)]
    pub is_verified: bool,
    #[serde(default)]
    pub last_seen_video_id: Option<String>,
    #[serde(default)]
    pub auto_download: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct MusicPlaylist {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub track_paths: Vec<String>,
}

fn default_video_formats() -> Vec<String> {
    vec![QUALITY_MAX.to_string()]
}
fn default_audio() -> String {
    AUDIO_ORIGINAL.to_string()
}
fn default_max_conc() -> usize {
    DEFAULT_MAX_CONCURRENT
}
fn default_true() -> bool {
    true
}
fn default_theme_str() -> String {
    DEFAULT_THEME.to_string()
}
fn default_proxy() -> String {
    "auto".to_string()
}
fn default_cookies_browser() -> String {
    "none".to_string()
}
fn default_custom_presets_vec() -> Vec<String> {
    DEFAULT_CUSTOM_PRESETS.iter().map(|s| (*s).to_string()).collect()
}
fn default_sub_interval() -> u32 {
    12
}
fn default_section() -> String {
    "video".to_string()
}
fn default_eq_preset() -> String {
    "normal".to_string()
}
fn default_eq_bands() -> Vec<f32> {
    vec![0.0; 10]
}
fn default_music_volume() -> f32 {
    0.9
}
fn default_music_quality() -> String {
    "audio_mp3".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AppConfig {
    #[serde(default = "default_video_formats")]
    pub video_formats: Vec<String>,
    #[serde(default = "default_audio")]
    pub video_audio: String,
    #[serde(default)]
    pub video_dir: Option<String>,
    #[serde(default)]
    pub music_formats: Vec<String>,
    #[serde(default = "default_audio")]
    pub music_audio: String,
    #[serde(default)]
    pub music_dir: Option<String>,
    #[serde(default = "default_max_conc")]
    pub max_concurrent: usize,
    #[serde(default = "default_true")]
    pub ask_before_download: bool,
    #[serde(default = "default_theme_str")]
    pub theme: String,
    #[serde(default = "default_proxy")]
    pub proxy: String,
    #[serde(default = "default_cookies_browser")]
    pub cookies_browser: String,
    #[serde(default)]
    pub cookies_file: Option<String>,
    #[serde(default)]
    pub download_subtitles: bool,
    #[serde(default = "default_true")]
    pub sponsorblock_enabled: bool,
    #[serde(default)]
    pub recent_searches: Vec<String>,
    #[serde(default = "default_custom_presets_vec")]
    pub custom_search_presets: Vec<String>,
    #[serde(default)]
    pub subscribed_channels: Vec<SubscribedChannel>,
    #[serde(default)]
    pub auto_check_subscriptions: bool,
    #[serde(default = "default_sub_interval")]
    pub auto_check_interval_hours: u32,
    #[serde(default)]
    pub auto_download_subscriptions: bool,
    // New v3.0 dual-section & Music Library fields
    #[serde(default = "default_section")]
    pub active_section: String,
    #[serde(default = "default_music_quality")]
    pub default_music_format: String,
    #[serde(default)]
    pub music_favorites: Vec<String>,
    #[serde(default)]
    pub music_playlists: Vec<MusicPlaylist>,
    #[serde(default = "default_eq_preset")]
    pub eq_preset: String,
    #[serde(default = "default_eq_bands")]
    pub eq_bands: Vec<f32>,
    #[serde(default = "default_music_volume")]
    pub music_volume: f32,
    #[serde(default = "default_true")]
    pub auto_update: bool,
    #[serde(default = "default_true")]
    pub skip_duplicates: bool,
    #[serde(default = "default_true")]
    pub auto_fetch_lyrics: bool,
    #[serde(default = "default_true")]
    pub minimize_to_tray: bool,
    #[serde(default = "default_true")]
    pub media_keys_enabled: bool,
    // v1.2.0 features: crossfade, infinite wave, smart folders, clipboard watch
    #[serde(default)]
    pub crossfade_seconds: u32,
    #[serde(default = "default_true")]
    pub auto_mix_wave: bool,
    #[serde(default)]
    pub smart_folders: bool,
    #[serde(default = "default_true")]
    pub clipboard_watch: bool,
}

impl Default for AppConfig {
    fn default() -> Self {
        Self {
            video_formats: default_video_formats(),
            video_audio: default_audio(),
            video_dir: None,
            music_formats: Vec::new(),
            music_audio: default_audio(),
            music_dir: None,
            max_concurrent: DEFAULT_MAX_CONCURRENT,
            ask_before_download: true,
            theme: DEFAULT_THEME.to_string(),
            proxy: "auto".to_string(),
            cookies_browser: "none".to_string(),
            cookies_file: None,
            download_subtitles: false,
            sponsorblock_enabled: true,
            recent_searches: Vec::new(),
            custom_search_presets: default_custom_presets_vec(),
            subscribed_channels: Vec::new(),
            auto_check_subscriptions: false,
            auto_check_interval_hours: 12,
            auto_download_subscriptions: false,
            active_section: "video".to_string(),
            default_music_format: "audio_mp3".to_string(),
            music_favorites: Vec::new(),
            music_playlists: Vec::new(),
            eq_preset: "normal".to_string(),
            eq_bands: vec![0.0; 10],
            music_volume: 0.9,
            auto_update: true,
            skip_duplicates: true,
            auto_fetch_lyrics: true,
            minimize_to_tray: true,
            media_keys_enabled: true,
            crossfade_seconds: 0,
            auto_mix_wave: true,
            smart_folders: false,
            clipboard_watch: true,
        }
    }
}

fn normalize_format_list(raw: &[String], allowed: &[&str]) -> Vec<String> {
    let mut out = Vec::new();
    for item in raw {
        if allowed.contains(&item.as_str()) && !out.contains(item) {
            out.push(item.clone());
        }
    }
    out
}

pub fn normalize_str_list(raw: &[String], limit: usize) -> Vec<String> {
    let mut out = Vec::new();
    for item in raw {
        let val = item.trim();
        if !val.is_empty() && !out.iter().any(|x| x == val) {
            out.push(val.to_string());
            if out.len() >= limit {
                break;
            }
        }
    }
    out
}

impl AppConfig {
    pub fn normalized(&self) -> Self {
        let mut v_formats = normalize_format_list(&self.video_formats, VIDEO_QUALITIES);
        let m_formats = normalize_format_list(&self.music_formats, MUSIC_QUALITIES);
        if v_formats.is_empty() && m_formats.is_empty() {
            v_formats.push(QUALITY_MAX.to_string());
        }
        let v_audio = normalize_audio_mode(Some(&self.video_audio))
            .unwrap_or_else(|| AUDIO_ORIGINAL.to_string());
        let m_audio = normalize_audio_mode(Some(&self.music_audio))
            .unwrap_or_else(|| AUDIO_ORIGINAL.to_string());
        let v_dir = self
            .video_dir
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let m_dir = self
            .music_dir
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let conc = self.max_concurrent.clamp(1, 4);
        let interval = if self.auto_check_interval_hours == 24 {
            24
        } else {
            12
        };
        let theme = if is_valid_theme(&self.theme) {
            self.theme.clone()
        } else {
            DEFAULT_THEME.to_string()
        };

        let mut seen_chans = HashSet::new();
        let mut subs = Vec::new();
        for ch in &self.subscribed_channels {
            let cid = ch.channel_id.trim();
            let title = ch.title.trim();
            if cid.is_empty() || title.is_empty() || !seen_chans.insert(cid.to_string()) {
                continue;
            }
            subs.push(SubscribedChannel {
                channel_id: cid.to_string(),
                title: title.to_string(),
                handle: ch.handle.trim().to_string(),
                subscriber_count_text: ch.subscriber_count_text.trim().to_string(),
                avatar_url: ch.avatar_url.as_deref().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string),
                banner_url: ch.banner_url.as_deref().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string),
                is_verified: ch.is_verified,
                last_seen_video_id: ch.last_seen_video_id.as_deref().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string),
                auto_download: ch.auto_download,
            });
        }

        let section = if self.active_section == "music" {
            "music".to_string()
        } else {
            "video".to_string()
        };
        let music_fmt = if MUSIC_QUALITIES.contains(&self.default_music_format.as_str()) {
            self.default_music_format.clone()
        } else {
            "audio_mp3".to_string()
        };
        let mut eq_bands = self.eq_bands.clone();
        eq_bands.resize(10, 0.0);
        for b in &mut eq_bands {
            *b = b.clamp(-12.0, 12.0);
        }

        Self {
            video_formats: v_formats,
            video_audio: v_audio,
            video_dir: v_dir,
            music_formats: m_formats,
            music_audio: m_audio,
            music_dir: m_dir,
            max_concurrent: conc,
            ask_before_download: true,
            theme,
            proxy: normalize_proxy_setting(Some(&self.proxy)),
            cookies_browser: normalize_cookies_browser(Some(&self.cookies_browser)),
            cookies_file: normalize_cookies_file(self.cookies_file.as_deref()),
            download_subtitles: self.download_subtitles,
            sponsorblock_enabled: self.sponsorblock_enabled,
            recent_searches: normalize_str_list(&self.recent_searches, 12),
            custom_search_presets: normalize_str_list(&self.custom_search_presets, 12),
            subscribed_channels: subs,
            auto_check_subscriptions: self.auto_check_subscriptions,
            auto_check_interval_hours: interval,
            auto_download_subscriptions: self.auto_download_subscriptions,
            active_section: section,
            default_music_format: music_fmt,
            music_favorites: normalize_str_list(&self.music_favorites, 2000),
            music_playlists: self.music_playlists.clone(),
            eq_preset: if self.eq_preset.trim().is_empty() {
                "normal".to_string()
            } else {
                self.eq_preset.trim().to_string()
            },
            eq_bands,
            music_volume: self.music_volume.clamp(0.0, 1.0),
            auto_update: self.auto_update,
            skip_duplicates: self.skip_duplicates,
            auto_fetch_lyrics: self.auto_fetch_lyrics,
            minimize_to_tray: self.minimize_to_tray,
            media_keys_enabled: self.media_keys_enabled,
            crossfade_seconds: self.crossfade_seconds.min(8),
            auto_mix_wave: self.auto_mix_wave,
            smart_folders: self.smart_folders,
            clipboard_watch: self.clipboard_watch,
        }
    }
}

pub fn load_config(path_override: Option<&Path>) -> (AppConfig, Option<String>) {
    let path = path_override
        .map(PathBuf::from)
        .unwrap_or_else(default_config_path);
    if !path.exists() {
        return (AppConfig::default(), None);
    }
    let raw_text = match fs::read_to_string(&path) {
        Ok(s) => s,
        Err(e) => {
            return (
                AppConfig::default(),
                Some(format!(
                    "Не удалось прочитать конфиг {} ({}); применены настройки по умолчанию.",
                    path.display(),
                    e
                )),
            )
        }
    };
    let val: serde_json::Value = match serde_json::from_str(&raw_text) {
        Ok(v) => v,
        Err(e) => {
            return (
                AppConfig::default(),
                Some(format!(
                    "Повреждённый JSON в {} ({}); применены настройки по умолчанию.",
                    path.display(),
                    e
                )),
            )
        }
    };
    if !val.is_object() {
        return (
            AppConfig::default(),
            Some(format!(
                "Файл конфигурации {} имеет неверный формат; применены настройки по умолчанию.",
                path.display()
            )),
        );
    }

    let mut cfg: AppConfig = match serde_json::from_value(val.clone()) {
        Ok(c) => c,
        Err(_) => AppConfig::default(),
    };

    // Legacy single-preset migration compatibility
    if val.get("video_formats").is_none() && val.get("music_formats").is_none() {
        if let Some(leg_q) = val.get("default_quality").and_then(|v| v.as_str()) {
            let leg_a = val
                .get("last_audio")
                .and_then(|v| v.as_str())
                .unwrap_or(AUDIO_ORIGINAL);
            let leg_dir = val
                .get("download_dir")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_string);
            if MUSIC_QUALITIES.contains(&leg_q) {
                cfg.video_formats.clear();
                cfg.music_formats = vec![leg_q.to_string()];
                cfg.music_dir = leg_dir;
            } else {
                cfg.video_formats = if VIDEO_QUALITIES.contains(&leg_q) {
                    vec![leg_q.to_string()]
                } else {
                    default_video_formats()
                };
                cfg.music_formats.clear();
                cfg.video_dir = leg_dir;
            }
            cfg.video_audio = leg_a.to_string();
            cfg.music_audio = leg_a.to_string();
        }
    }

    (cfg.normalized(), None)
}

pub fn save_config(cfg: &AppConfig, path_override: Option<&Path>) -> Result<PathBuf, String> {
    let path = path_override
        .map(PathBuf::from)
        .unwrap_or_else(default_config_path);
    let norm = cfg.normalized();
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Не удалось создать папку конфига: {e}"))?;
    }
    let json = serde_json::to_string_pretty(&norm).map_err(|e| e.to_string())?;
    fs::write(&path, format!("{json}\n")).map_err(|e| format!("Ошибка записи конфига: {e}"))?;
    Ok(path)
}

pub fn get_desktop_dir() -> PathBuf {
    dirs::desktop_dir()
        .or_else(|| dirs::home_dir().map(|h| h.join("Desktop")))
        .unwrap_or_else(|| PathBuf::from("."))
}

fn resolve_custom_or_default(custom: Option<&str>, subfolder: &str) -> (PathBuf, Option<String>) {
    if let Some(raw) = custom.map(str::trim).filter(|s| !s.is_empty()) {
        let p = PathBuf::from(raw);
        match fs::create_dir_all(&p) {
            Ok(_) => return (p, None),
            Err(e) => {
                let warn = format!("Не удалось открыть папку {} ({e}); используется папка по умолчанию.", p.display());
                let def = get_desktop_dir().join(subfolder);
                let _ = fs::create_dir_all(&def);
                return (def, Some(warn));
            }
        }
    }
    let def = get_desktop_dir().join(subfolder);
    if let Err(e) = fs::create_dir_all(&def) {
        let fb = std::env::current_dir().unwrap_or_else(|_| PathBuf::from("."));
        return (
            fb.clone(),
            Some(format!(
                "Не удалось создать папку {} ({e}); используется {}",
                def.display(),
                fb.display()
            )),
        );
    }
    (def, None)
}

pub fn resolve_video_dir(cfg: &AppConfig) -> (PathBuf, Option<String>) {
    resolve_custom_or_default(cfg.video_dir.as_deref(), DEFAULT_VIDEO_SUBFOLDER)
}

pub fn resolve_music_dir(cfg: &AppConfig) -> (PathBuf, Option<String>) {
    resolve_custom_or_default(cfg.music_dir.as_deref(), DEFAULT_MUSIC_SUBFOLDER)
}

pub fn resolve_item_output_dir(base_dir: &Path, quality: &str) -> PathBuf {
    let target = match crate::presets::format_output_subdir(quality) {
        Some(sub) => base_dir.join(sub),
        None => base_dir.to_path_buf(),
    };
    let _ = fs::create_dir_all(&target);
    target
}

pub fn open_folder_in_os(path: &Path) -> Result<(), String> {
    fs::create_dir_all(path).map_err(|e| format!("Ошибка создания папки: {e}"))?;
    #[cfg(target_os = "windows")]
    {
        std::process::Command::new("explorer.exe")
            .arg(path)
            .spawn()
            .map_err(|e| format!("Не удалось открыть Проводник: {e}"))?;
    }
    #[cfg(not(target_os = "windows"))]
    {
        let opener = if cfg!(target_os = "macos") { "open" } else { "xdg-open" };
        std::process::Command::new(opener)
            .arg(path)
            .spawn()
            .map_err(|e| format!("Не удалось открыть папку: {e}"))?;
    }
    Ok(())
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct PortablePlaylistBackup {
    #[serde(default)]
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub track_filenames: Vec<String>,
    #[serde(default)]
    pub track_paths: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProfileBackup {
    #[serde(default = "default_schema_v1")]
    pub schema_version: u32,
    #[serde(default)]
    pub exported_at: String,
    #[serde(default)]
    pub source_platform: String,
    #[serde(default = "default_theme_str")]
    pub theme: String,
    #[serde(default = "default_video_formats")]
    pub video_formats: Vec<String>,
    #[serde(default = "default_audio")]
    pub video_audio: String,
    #[serde(default = "default_music_quality")]
    pub default_music_format: String,
    #[serde(default = "default_max_conc")]
    pub max_concurrent: usize,
    #[serde(default)]
    pub download_subtitles: bool,
    #[serde(default = "default_true")]
    pub sponsorblock_enabled: bool,
    #[serde(default = "default_true")]
    pub skip_duplicates: bool,
    #[serde(default = "default_true")]
    pub auto_fetch_lyrics: bool,
    #[serde(default = "default_true")]
    pub minimize_to_tray: bool,
    #[serde(default = "default_true")]
    pub media_keys_enabled: bool,
    #[serde(default)]
    pub crossfade_seconds: u32,
    #[serde(default = "default_true")]
    pub auto_mix_wave: bool,
    #[serde(default)]
    pub smart_folders: bool,
    #[serde(default = "default_true")]
    pub clipboard_watch: bool,
    #[serde(default)]
    pub auto_check_subscriptions: bool,
    #[serde(default = "default_sub_interval")]
    pub auto_check_interval_hours: u32,
    #[serde(default)]
    pub auto_download_subscriptions: bool,
    #[serde(default = "default_custom_presets_vec")]
    pub custom_search_presets: Vec<String>,
    #[serde(default)]
    pub recent_searches: Vec<String>,
    #[serde(default)]
    pub subscribed_channels: Vec<SubscribedChannel>,
    #[serde(default)]
    pub playlists: Vec<PortablePlaylistBackup>,
    #[serde(default)]
    pub favorite_filenames: Vec<String>,
    #[serde(default)]
    pub favorite_paths: Vec<String>,
    #[serde(default = "default_eq_preset")]
    pub eq_preset: String,
    #[serde(default = "default_eq_bands")]
    pub eq_bands: Vec<f32>,
    #[serde(default)]
    pub download_history: Vec<crate::history::DownloadHistoryEntry>,
}

fn default_schema_v1() -> u32 {
    1
}

impl Default for ProfileBackup {
    fn default() -> Self {
        Self {
            schema_version: 1,
            exported_at: String::new(),
            source_platform: "desktop".into(),
            theme: DEFAULT_THEME.into(),
            video_formats: default_video_formats(),
            video_audio: default_audio(),
            default_music_format: default_music_quality(),
            max_concurrent: DEFAULT_MAX_CONCURRENT,
            download_subtitles: false,
            sponsorblock_enabled: true,
            skip_duplicates: true,
            auto_fetch_lyrics: true,
            minimize_to_tray: true,
            media_keys_enabled: true,
            crossfade_seconds: 0,
            auto_mix_wave: true,
            smart_folders: false,
            clipboard_watch: true,
            auto_check_subscriptions: false,
            auto_check_interval_hours: 12,
            auto_download_subscriptions: false,
            custom_search_presets: default_custom_presets_vec(),
            recent_searches: Vec::new(),
            subscribed_channels: Vec::new(),
            playlists: Vec::new(),
            favorite_filenames: Vec::new(),
            favorite_paths: Vec::new(),
            eq_preset: default_eq_preset(),
            eq_bands: default_eq_bands(),
            download_history: Vec::new(),
        }
    }
}

fn file_name_of(raw: &str) -> String {
    Path::new(raw)
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or(raw)
        .to_string()
}

pub fn build_profile_backup(
    cfg: &AppConfig,
    history: &[crate::history::DownloadHistoryEntry],
) -> ProfileBackup {
    let playlists = cfg
        .music_playlists
        .iter()
        .map(|pl| PortablePlaylistBackup {
            id: pl.id.clone(),
            name: pl.name.clone(),
            track_filenames: pl.track_paths.iter().map(|p| file_name_of(p)).collect(),
            track_paths: pl.track_paths.clone(),
        })
        .collect();
    ProfileBackup {
        schema_version: 1,
        exported_at: chrono::Local::now().to_rfc3339(),
        source_platform: "desktop".into(),
        theme: cfg.theme.clone(),
        video_formats: cfg.video_formats.clone(),
        video_audio: cfg.video_audio.clone(),
        default_music_format: cfg.default_music_format.clone(),
        max_concurrent: cfg.max_concurrent,
        download_subtitles: cfg.download_subtitles,
        sponsorblock_enabled: cfg.sponsorblock_enabled,
        skip_duplicates: cfg.skip_duplicates,
        auto_fetch_lyrics: cfg.auto_fetch_lyrics,
        minimize_to_tray: cfg.minimize_to_tray,
        media_keys_enabled: cfg.media_keys_enabled,
        crossfade_seconds: cfg.crossfade_seconds,
        auto_mix_wave: cfg.auto_mix_wave,
        smart_folders: cfg.smart_folders,
        clipboard_watch: cfg.clipboard_watch,
        auto_check_subscriptions: cfg.auto_check_subscriptions,
        auto_check_interval_hours: cfg.auto_check_interval_hours,
        auto_download_subscriptions: cfg.auto_download_subscriptions,
        custom_search_presets: cfg.custom_search_presets.clone(),
        recent_searches: cfg.recent_searches.clone(),
        subscribed_channels: cfg.subscribed_channels.clone(),
        playlists,
        favorite_filenames: cfg.music_favorites.iter().map(|p| file_name_of(p)).collect(),
        favorite_paths: cfg.music_favorites.clone(),
        eq_preset: cfg.eq_preset.clone(),
        eq_bands: cfg.eq_bands.clone(),
        download_history: history.to_vec(),
    }
}

/// Applies imported settings, subscriptions, playlists, and download history without
/// overwriting machine-specific paths (`video_dir`, `music_dir`, `cookies_file`).
pub fn apply_profile_backup(
    cfg: &mut AppConfig,
    history: &mut Vec<crate::history::DownloadHistoryEntry>,
    library_tracks: &[crate::library::MediaLibraryTrack],
    backup: ProfileBackup,
) -> (usize, usize, usize) {
    if is_valid_theme(&backup.theme) {
        cfg.theme = backup.theme;
    }
    if !backup.video_formats.is_empty() {
        cfg.video_formats = backup.video_formats;
    }
    cfg.video_audio = backup.video_audio;
    cfg.default_music_format = backup.default_music_format;
    cfg.max_concurrent = backup.max_concurrent.clamp(1, 4);
    cfg.download_subtitles = backup.download_subtitles;
    cfg.sponsorblock_enabled = backup.sponsorblock_enabled;
    cfg.skip_duplicates = backup.skip_duplicates;
    cfg.auto_fetch_lyrics = backup.auto_fetch_lyrics;
    cfg.minimize_to_tray = backup.minimize_to_tray;
    cfg.media_keys_enabled = backup.media_keys_enabled;
    cfg.crossfade_seconds = backup.crossfade_seconds.min(8);
    cfg.auto_mix_wave = backup.auto_mix_wave;
    cfg.smart_folders = backup.smart_folders;
    cfg.clipboard_watch = backup.clipboard_watch;
    cfg.auto_check_subscriptions = backup.auto_check_subscriptions;
    cfg.auto_check_interval_hours = backup.auto_check_interval_hours;
    cfg.auto_download_subscriptions = backup.auto_download_subscriptions;
    if !backup.custom_search_presets.is_empty() {
        let mut combined = cfg.custom_search_presets.clone();
        for tag in backup.custom_search_presets {
            if !combined.contains(&tag) {
                combined.push(tag);
            }
        }
        cfg.custom_search_presets = combined;
    }
    for q in backup.recent_searches {
        if !cfg.recent_searches.contains(&q) {
            cfg.recent_searches.push(q);
        }
    }
    if !backup.eq_preset.trim().is_empty() {
        cfg.eq_preset = backup.eq_preset;
    }
    if backup.eq_bands.len() == 10 {
        cfg.eq_bands = backup.eq_bands;
    }

    let mut subs_added = 0usize;
    for ch in backup.subscribed_channels {
        if !cfg.subscribed_channels.iter().any(|s| s.channel_id == ch.channel_id) {
            cfg.subscribed_channels.push(ch);
            subs_added += 1;
        }
    }

    let resolve_track = |path_hint: Option<&str>, fname_hint: Option<&str>| -> Option<String> {
        if let Some(p) = path_hint.filter(|s| !s.is_empty()) {
            if Path::new(p).is_file() {
                return Some(p.to_string());
            }
        }
        if let Some(fnm) = fname_hint.filter(|s| !s.is_empty()) {
            if let Some(found) = library_tracks
                .iter()
                .find(|t| t.filename.eq_ignore_ascii_case(fnm))
            {
                return Some(found.path.clone());
            }
        }
        path_hint.filter(|s| !s.is_empty()).map(str::to_string)
    };

    for (idx, p) in backup.favorite_paths.iter().enumerate() {
        if let Some(resolved) = resolve_track(Some(p), backup.favorite_filenames.get(idx).map(String::as_str)) {
            if !cfg.music_favorites.contains(&resolved) {
                cfg.music_favorites.push(resolved);
            }
        }
    }
    for fnm in &backup.favorite_filenames {
        if let Some(resolved) = resolve_track(None, Some(fnm)) {
            if !cfg.music_favorites.contains(&resolved) {
                cfg.music_favorites.push(resolved);
            }
        }
    }

    let mut playlists_merged = 0usize;
    for pl in backup.playlists {
        let mut resolved_tracks = Vec::new();
        let max_len = pl.track_paths.len().max(pl.track_filenames.len());
        for i in 0..max_len {
            let p_hint = pl.track_paths.get(i).map(String::as_str);
            let f_hint = pl.track_filenames.get(i).map(String::as_str);
            if let Some(r) = resolve_track(p_hint, f_hint) {
                if !resolved_tracks.contains(&r) {
                    resolved_tracks.push(r);
                }
            }
        }
        if let Some(existing) = cfg
            .music_playlists
            .iter_mut()
            .find(|e| e.name.eq_ignore_ascii_case(&pl.name))
        {
            for r in resolved_tracks {
                if !existing.track_paths.contains(&r) {
                    existing.track_paths.push(r);
                }
            }
        } else {
            let pid = if pl.id.trim().is_empty() {
                format!("pl_{}", &uuid::Uuid::new_v4().to_string()[..8])
            } else {
                pl.id
            };
            cfg.music_playlists.push(MusicPlaylist {
                id: pid,
                name: pl.name,
                track_paths: resolved_tracks,
            });
            playlists_merged += 1;
        }
    }

    let history_added = crate::history::merge_history_entries(history, &backup.download_history);
    *cfg = cfg.normalized();
    (subs_added, playlists_merged, history_added)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_presets_match_mobile_app() {
        let cfg = AppConfig::default();
        assert_eq!(
            cfg.custom_search_presets,
            vec!["Музыка", "Подкасты", "Lo-Fi", "Игры", "Новинки"]
        );
        assert_eq!(cfg.theme, "nothing-os");
        assert_eq!(cfg.active_section, "video");
        assert_eq!(cfg.video_formats, vec![QUALITY_MAX.to_string()]);
        assert_eq!(cfg.max_concurrent, 1);
        assert!(cfg.sponsorblock_enabled);
        assert!(cfg.auto_update);
        assert_eq!(cfg.default_music_format, "audio_mp3");
    }

    #[test]
    fn save_and_reload_roundtrip() {
        let dir = std::env::temp_dir().join(format!("ytdl_cfg_test_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("config.json");

        let mut cfg = AppConfig::default();
        cfg.active_section = "music".into();
        cfg.default_music_format = "audio_flac".into();
        cfg.download_subtitles = true;
        cfg.sponsorblock_enabled = true;
        cfg.music_playlists.push(MusicPlaylist {
            id: "pl_1".into(),
            name: "Night Phonk".into(),
            track_paths: vec!["a.mp3".into()],
        });

        save_config(&cfg, Some(&path)).unwrap();
        let (loaded, warn) = load_config(Some(&path));
        assert!(warn.is_none());
        assert_eq!(loaded.active_section, "music");
        assert_eq!(loaded.default_music_format, "audio_flac");
        assert!(loaded.download_subtitles);
        assert!(loaded.sponsorblock_enabled);
        assert_eq!(loaded.music_playlists.len(), 1);
        assert_eq!(loaded.music_playlists[0].name, "Night Phonk");

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn profile_backup_restores_subscriptions_and_matches_filenames() {
        let mut cfg = AppConfig::default();
        let mut hist = Vec::new();
        let lib = vec![crate::library::MediaLibraryTrack {
            id: "lib_1".into(),
            path: "C:\\Music\\Track One.mp3".into(),
            filename: "Track One.mp3".into(),
            title: "Track One".into(),
            artist: "Artist".into(),
            album: "".into(),
            format: "MP3".into(),
            duration_seconds: 180,
            duration_label: "3:00".into(),
            size_bytes: 1234,
            modified_epoch: 100,
            stream_url: String::new(),
            cover_url: None,
            is_video: false,
            subtitle_paths: vec![],
            has_lrc: false,
            lrc_path: None,
        }];
        let mut backup = ProfileBackup::default();
        backup.subscribed_channels.push(SubscribedChannel {
            channel_id: "UC123".into(),
            title: "Test Chan".into(),
            handle: "@test".into(),
            subscriber_count_text: "".into(),
            avatar_url: None,
            banner_url: None,
            is_verified: true,
            last_seen_video_id: None,
            auto_download: true,
        });
        backup.playlists.push(PortablePlaylistBackup {
            id: "pl_imp".into(),
            name: "Imported".into(),
            track_filenames: vec!["Track One.mp3".into()],
            track_paths: vec!["/storage/emulated/0/Music/Track One.mp3".into()],
        });

        let (subs_added, pl_added, _) = apply_profile_backup(&mut cfg, &mut hist, &lib, backup);
        assert_eq!(subs_added, 1);
        assert_eq!(pl_added, 1);
        assert_eq!(cfg.music_playlists[0].track_paths, vec!["C:\\Music\\Track One.mp3"]);
    }
}
