use lofty::picture::PictureType;
use lofty::prelude::*;
use lofty::probe::Probe;
use qrcode::render::svg;
use qrcode::QrCode;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::net::{IpAddr, Ipv4Addr, ToSocketAddrs, UdpSocket};
use std::path::PathBuf;
use std::sync::{Arc, RwLock};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::watch;

use crate::config::{MusicPlaylist, ProfileBackup};
use crate::library::{sanitize_folder_segment, smart_music_target_dir, MediaLibraryTrack};
use crate::lyrics::lrc_sidecar_path;
use crate::proxy_server::parse_http_range;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LanTrackManifestItem {
    pub index: usize,
    pub id: String,
    pub filename: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub format: String,
    pub duration_seconds: u64,
    pub size_bytes: u64,
    pub has_lrc: bool,
    pub has_cover: bool,
    pub download_path: String,
    pub lrc_path: Option<String>,
    pub cover_path: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LanPlaylistManifestItem {
    pub id: String,
    pub name: String,
    pub track_filenames: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LanSyncManifest {
    pub app: String,
    pub version: String,
    pub host_name: String,
    pub tracks: Vec<LanTrackManifestItem>,
    pub playlists: Vec<LanPlaylistManifestItem>,
    pub favorite_filenames: Vec<String>,
    pub profile: ProfileBackup,
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct LanSyncStateSnapshot {
    pub active: bool,
    pub primary_ip: String,
    pub port: u16,
    pub token: String,
    pub sync_url: String,
    pub http_url: String,
    pub alt_urls: Vec<String>,
    pub qr_svg: String,
    pub host_name: String,
    pub track_count: usize,
    pub playlist_count: usize,
    pub subscription_count: usize,
    pub transferred_tracks: usize,
    pub last_client: Option<String>,
}

#[derive(Clone)]
struct LanSessionData {
    host_name: String,
    primary_ip: String,
    port: u16,
    token: String,
    sync_url: String,
    http_url: String,
    alt_urls: Vec<String>,
    qr_svg: String,
    track_files: Vec<PathBuf>,
    manifest: LanSyncManifest,
    transferred_tracks: usize,
    last_client: Option<String>,
}

#[derive(Clone)]
pub struct LanSyncManager {
    session: Arc<RwLock<Option<LanSessionData>>>,
    shutdown_tx: Arc<RwLock<Option<watch::Sender<bool>>>>,
}

impl LanSyncManager {
    pub fn new() -> Self {
        Self {
            session: Arc::new(RwLock::new(None)),
            shutdown_tx: Arc::new(RwLock::new(None)),
        }
    }

    pub fn snapshot(&self) -> LanSyncStateSnapshot {
        let guard = self.session.read().ok();
        match guard.as_deref().and_then(|o| o.as_ref()) {
            Some(s) => LanSyncStateSnapshot {
                active: true,
                primary_ip: s.primary_ip.clone(),
                port: s.port,
                token: s.token.clone(),
                sync_url: s.sync_url.clone(),
                http_url: s.http_url.clone(),
                alt_urls: s.alt_urls.clone(),
                qr_svg: s.qr_svg.clone(),
                host_name: s.host_name.clone(),
                track_count: s.manifest.tracks.len(),
                playlist_count: s.manifest.playlists.len(),
                subscription_count: s.manifest.profile.subscribed_channels.len(),
                transferred_tracks: s.transferred_tracks,
                last_client: s.last_client.clone(),
            },
            None => LanSyncStateSnapshot::default(),
        }
    }

    pub async fn start(
        &self,
        tracks: &[MediaLibraryTrack],
        playlists: &[MusicPlaylist],
        favorites: &[String],
        profile: ProfileBackup,
    ) -> Result<LanSyncStateSnapshot, String> {
        self.stop();

        let listener = TcpListener::bind("0.0.0.0:0")
            .await
            .map_err(|e| format!("Не удалось открыть LAN-порт: {e}"))?;
        let port = listener
            .local_addr()
            .map_err(|e| format!("Не удалось получить порт: {e}"))?
            .port();

        let ips = detect_lan_ipv4_candidates();
        let primary_ip = ips
            .first()
            .cloned()
            .unwrap_or_else(|| "127.0.0.1".to_string());
        let host_name = detect_host_name();
        let token = generate_pin_token();

        let sync_url = format!(
            "ytdl-sync://{primary_ip}:{port}?token={token}&name={}",
            urlencoding::encode(&host_name)
        );
        let http_url = format!("http://{primary_ip}:{port}");
        let alt_urls: Vec<String> = ips
            .iter()
            .skip(1)
            .map(|ip| format!("http://{ip}:{port}"))
            .collect();

        let qr_svg = render_qr_svg(&sync_url)?;

        let mut track_files = Vec::with_capacity(tracks.len());
        let mut manifest_tracks = Vec::with_capacity(tracks.len());
        for (idx, tr) in tracks.iter().enumerate() {
            let pb = PathBuf::from(&tr.path);
            let lrc_exists = lrc_sidecar_path(&pb).is_file();
            let has_cover = tr.cover_url.is_some();
            track_files.push(pb);
            manifest_tracks.push(LanTrackManifestItem {
                index: idx,
                id: tr.id.clone(),
                filename: tr.filename.clone(),
                title: tr.title.clone(),
                artist: tr.artist.clone(),
                album: tr.album.clone(),
                format: tr.format.clone(),
                duration_seconds: tr.duration_seconds,
                size_bytes: tr.size_bytes,
                has_lrc: lrc_exists,
                has_cover,
                download_path: format!("/api/track/{idx}"),
                lrc_path: if lrc_exists { Some(format!("/api/lrc/{idx}")) } else { None },
                cover_path: if has_cover { Some(format!("/api/cover/{idx}")) } else { None },
            });
        }

        let path_to_filename = |raw: &str| -> String {
            PathBuf::from(raw)
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or(raw)
                .to_string()
        };

        let manifest_playlists: Vec<LanPlaylistManifestItem> = playlists
            .iter()
            .map(|pl| LanPlaylistManifestItem {
                id: pl.id.clone(),
                name: pl.name.clone(),
                track_filenames: pl.track_paths.iter().map(|p| path_to_filename(p)).collect(),
            })
            .collect();

        let fav_filenames: Vec<String> = favorites.iter().map(|p| path_to_filename(p)).collect();

        let manifest = LanSyncManifest {
            app: "YT Downloader".into(),
            version: env!("CARGO_PKG_VERSION").into(),
            host_name: host_name.clone(),
            tracks: manifest_tracks,
            playlists: manifest_playlists,
            favorite_filenames: fav_filenames,
            profile,
        };

        let data = LanSessionData {
            host_name,
            primary_ip,
            port,
            token,
            sync_url,
            http_url,
            alt_urls,
            qr_svg,
            track_files,
            manifest,
            transferred_tracks: 0,
            last_client: None,
        };

        if let Ok(mut g) = self.session.write() {
            *g = Some(data);
        }

        let (tx, mut rx) = watch::channel(false);
        if let Ok(mut sg) = self.shutdown_tx.write() {
            *sg = Some(tx);
        }

        let mgr = self.clone();
        tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = rx.changed() => {
                        if *rx.borrow() {
                            break;
                        }
                    }
                    accepted = listener.accept() => {
                        match accepted {
                            Ok((stream, addr)) => {
                                let mgr2 = mgr.clone();
                                tokio::spawn(async move {
                                    let _ = handle_lan_connection(mgr2, stream, addr.ip().to_string()).await;
                                });
                            }
                            Err(_) => break,
                        }
                    }
                }
            }
        });

        Ok(self.snapshot())
    }

    pub fn stop(&self) {
        if let Ok(mut sg) = self.shutdown_tx.write() {
            if let Some(tx) = sg.take() {
                let _ = tx.send(true);
            }
        }
        if let Ok(mut g) = self.session.write() {
            *g = None;
        }
    }
}

pub fn render_qr_svg(data: &str) -> Result<String, String> {
    let code = QrCode::new(data.as_bytes()).map_err(|e| format!("Ошибка генерации QR: {e}"))?;
    Ok(code
        .render::<svg::Color>()
        .min_dimensions(220, 220)
        .dark_color(svg::Color("#000000"))
        .light_color(svg::Color("#ffffff"))
        .build())
}

fn generate_pin_token() -> String {
    let bytes = uuid::Uuid::new_v4().into_bytes();
    let num = u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]) % 900_000 + 100_000;
    format!("{num:06}")
}

fn detect_host_name() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "YT-Downloader-PC".into())
}

fn is_private_lan_ipv4(ip: Ipv4Addr) -> bool {
    let octets = ip.octets();
    !ip.is_loopback()
        && !ip.is_link_local()
        && (octets[0] == 192 && octets[1] == 168
            || octets[0] == 10
            || (octets[0] == 172 && (16..=31).contains(&octets[1])))
}

pub fn detect_lan_ipv4_candidates() -> Vec<String> {
    let mut seen = HashSet::new();
    let mut private_ips = Vec::new();
    let mut other_ips = Vec::new();

    let mut push_ip = |ip: Ipv4Addr| {
        if ip.is_loopback() || ip.is_unspecified() {
            return;
        }
        let s = ip.to_string();
        if !seen.insert(s.clone()) {
            return;
        }
        if is_private_lan_ipv4(ip) {
            private_ips.push(s);
        } else {
            other_ips.push(s);
        }
    };

    // Prefer private LAN router probes before external routes (avoids picking VPN/TUN interfaces first)
    for target in ["192.168.1.1:80", "192.168.0.1:80", "192.168.31.1:80", "10.0.0.1:80", "8.8.8.8:80"] {
        if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
            if sock.connect(target).is_ok() {
                if let Ok(local) = sock.local_addr() {
                    if let IpAddr::V4(v4) = local.ip() {
                        push_ip(v4);
                    }
                }
            }
        }
    }

    if let Ok(host) = std::env::var("COMPUTERNAME").or_else(|_| std::env::var("HOSTNAME")) {
        if let Ok(addrs) = format!("{host}:0").to_socket_addrs() {
            for addr in addrs {
                if let IpAddr::V4(v4) = addr.ip() {
                    push_ip(v4);
                }
            }
        }
    }

    // Prioritize 192.168.* first for home Wi-Fi ergonomics
    private_ips.sort_by_key(|ip| {
        if ip.starts_with("192.168.") {
            0
        } else if ip.starts_with("10.") {
            1
        } else {
            2
        }
    });
    private_ips.extend(other_ips);
    private_ips
}

fn extract_query_param(target: &str, key: &str) -> Option<String> {
    let q = target.split_once('?')?.1;
    for pair in q.split('&') {
        let (k, v) = pair.split_once('=').unwrap_or((pair, ""));
        if k == key {
            return Some(urlencoding::decode(v).unwrap_or_else(|_| v.into()).to_string());
        }
    }
    None
}

async fn write_json_or_bytes(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    body: &[u8],
) -> Result<(), std::io::Error> {
    let hdr = format!(
        "HTTP/1.1 {status}\r\n\
         Content-Type: {content_type}\r\n\
         Content-Length: {}\r\n\
         Access-Control-Allow-Origin: *\r\n\
         Connection: close\r\n\r\n",
        body.len()
    );
    stream.write_all(hdr.as_bytes()).await?;
    if !body.is_empty() {
        stream.write_all(body).await?;
    }
    Ok(())
}

async fn handle_lan_connection(
    mgr: LanSyncManager,
    mut stream: TcpStream,
    peer_ip: String,
) -> Result<(), ()> {
    let mut buf = vec![0u8; 8192];
    let n = stream.read(&mut buf).await.map_err(|_| ())?;
    if n == 0 {
        return Ok(());
    }
    let req_text = String::from_utf8_lossy(&buf[..n]);
    let mut lines = req_text.lines();
    let first = lines.next().unwrap_or("");
    let parts: Vec<&str> = first.split_whitespace().collect();
    if parts.len() < 2 {
        return Ok(());
    }
    let method = parts[0];
    let raw_target = parts[1];
    let path = raw_target.split('?').next().unwrap_or(raw_target);

    let mut header_token = None;
    let mut range_hdr = None;
    for line in lines {
        if line.is_empty() {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            let kl = k.trim().to_ascii_lowercase();
            let val = v.trim();
            if kl == "x-sync-token" {
                header_token = Some(val.to_string());
            } else if kl == "authorization" {
                if let Some(bearer) = val.strip_prefix("Bearer ") {
                    header_token = Some(bearer.trim().to_string());
                }
            } else if kl == "range" {
                range_hdr = Some(val.to_string());
            }
        }
    }

    if method == "OPTIONS" {
        let _ = write_json_or_bytes(&mut stream, "204 No Content", "text/plain", b"").await;
        return Ok(());
    }
    if method != "GET" && method != "HEAD" {
        let _ = write_json_or_bytes(&mut stream, "405 Method Not Allowed", "text/plain", b"Method Not Allowed").await;
        return Ok(());
    }

    let provided_token = extract_query_param(raw_target, "token").or(header_token);
    let session_opt = mgr.session.read().ok().and_then(|g| g.clone());
    let Some(sess) = session_opt else {
        let _ = write_json_or_bytes(&mut stream, "503 Service Unavailable", "text/plain", b"Sync stopped").await;
        return Ok(());
    };

    if provided_token.as_deref() != Some(sess.token.as_str()) {
        let _ = write_json_or_bytes(&mut stream, "401 Unauthorized", "application/json", br#"{"error":"invalid token"}"#).await;
        return Ok(());
    }

    if path == "/api/ping" {
        let payload = serde_json::json!({
            "app": sess.manifest.app,
            "version": sess.manifest.version,
            "host_name": sess.host_name,
            "track_count": sess.manifest.tracks.len(),
            "playlist_count": sess.manifest.playlists.len(),
            "subscription_count": sess.manifest.profile.subscribed_channels.len(),
        });
        let body = serde_json::to_vec(&payload).unwrap_or_default();
        let _ = write_json_or_bytes(&mut stream, "200 OK", "application/json; charset=utf-8", &body).await;
        return Ok(());
    }

    if path == "/api/manifest" {
        if let Ok(mut g) = mgr.session.write() {
            if let Some(ref mut s) = *g {
                s.last_client = Some(peer_ip.clone());
            }
        }
        let body = serde_json::to_vec(&sess.manifest).unwrap_or_default();
        let _ = write_json_or_bytes(&mut stream, "200 OK", "application/json; charset=utf-8", &body).await;
        return Ok(());
    }

    if let Some(idx_str) = path.strip_prefix("/api/track/") {
        let Ok(idx) = idx_str.parse::<usize>() else {
            let _ = write_json_or_bytes(&mut stream, "400 Bad Request", "text/plain", b"Bad index").await;
            return Ok(());
        };
        let Some(track_path) = sess.track_files.get(idx) else {
            let _ = write_json_or_bytes(&mut stream, "404 Not Found", "text/plain", b"Not found").await;
            return Ok(());
        };
        let Ok(mut file) = File::open(track_path) else {
            let _ = write_json_or_bytes(&mut stream, "404 Not Found", "text/plain", b"Missing file").await;
            return Ok(());
        };
        let total = file.metadata().map(|m| m.len()).unwrap_or(0);
        let (status, start, end) = if total == 0 {
            ("200 OK", 0, 0)
        } else {
            parse_http_range(range_hdr.as_deref(), total)
        };
        let chunk_len = if total == 0 { 0 } else { end - start + 1 };
        let fname = track_path.file_name().and_then(|s| s.to_str()).unwrap_or("track.bin");
        let content_range_hdr = if status == "206 Partial Content" {
            format!("Content-Range: bytes {start}-{end}/{total}\r\n")
        } else {
            String::new()
        };
        let hdr = format!(
            "HTTP/1.1 {status}\r\n\
             Content-Type: application/octet-stream\r\n\
             Content-Length: {chunk_len}\r\n\
             {content_range_hdr}\
             Content-Disposition: attachment; filename=\"{}\"\r\n\
             Accept-Ranges: bytes\r\n\
             Connection: close\r\n\r\n",
            fname.replace('"', "")
        );
        if stream.write_all(hdr.as_bytes()).await.is_err() {
            return Ok(());
        }
        if method == "GET" && chunk_len > 0 {
            let _ = file.seek(SeekFrom::Start(start));
            let mut remaining = chunk_len;
            let mut buf = vec![0u8; 65_536];
            while remaining > 0 {
                let want = (remaining as usize).min(buf.len());
                let Ok(read_n) = file.read(&mut buf[..want]) else {
                    break;
                };
                if read_n == 0 {
                    break;
                }
                if stream.write_all(&buf[..read_n]).await.is_err() {
                    return Ok(());
                }
                remaining -= read_n as u64;
            }
            if let Ok(mut g) = mgr.session.write() {
                if let Some(ref mut s) = *g {
                    s.transferred_tracks += 1;
                    s.last_client = Some(peer_ip);
                }
            }
        }
        return Ok(());
    }

    if let Some(idx_str) = path.strip_prefix("/api/lrc/") {
        if let Ok(idx) = idx_str.parse::<usize>() {
            if let Some(track_path) = sess.track_files.get(idx) {
                let lrc = lrc_sidecar_path(track_path);
                if let Ok(bytes) = std::fs::read(&lrc) {
                    let _ = write_json_or_bytes(&mut stream, "200 OK", "text/plain; charset=utf-8", &bytes).await;
                    return Ok(());
                }
            }
        }
        let _ = write_json_or_bytes(&mut stream, "404 Not Found", "text/plain", b"No lyrics").await;
        return Ok(());
    }

    if let Some(idx_str) = path.strip_prefix("/api/cover/") {
        if let Ok(idx) = idx_str.parse::<usize>() {
            if let Some(track_path) = sess.track_files.get(idx) {
                if let Ok(probe) = Probe::open(track_path) {
                    if let Ok(tagged) = probe.read() {
                        if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
                            if let Some(pic) = tag.get_picture_type(PictureType::CoverFront).or_else(|| tag.pictures().first()) {
                                let mime = pic.mime_type().map(|m| m.as_str()).unwrap_or("image/jpeg");
                                let _ = write_json_or_bytes(&mut stream, "200 OK", mime, pic.data()).await;
                                return Ok(());
                            }
                        }
                    }
                }
            }
        }
        let _ = write_json_or_bytes(&mut stream, "404 Not Found", "text/plain", b"No cover").await;
        return Ok(());
    }

    let _ = write_json_or_bytes(&mut stream, "404 Not Found", "text/plain", b"Not Found").await;
    Ok(())
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PhonePullResult {
    pub host_name: String,
    pub total_remote_tracks: usize,
    pub downloaded_tracks: usize,
    pub skipped_existing: usize,
    pub lyrics_downloaded: usize,
    pub imported_paths: Vec<String>,
}

pub fn parse_lan_sync_target(target: &str, pin_override: Option<&str>) -> Result<(String, String), String> {
    let trimmed = target.trim();
    if trimmed.is_empty() {
        return Err("Введите адрес, код подключения или ссылку ytdl-sync:// с телефона.".into());
    }
    let normalized = if trimmed.starts_with("ytdl-sync://") {
        trimmed.replacen("ytdl-sync://", "http://", 1)
    } else if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        trimmed.to_string()
    } else {
        format!("http://{trimmed}")
    };
    let parsed = url::Url::parse(&normalized)
        .map_err(|e| format!("Некорректный адрес синхронизации: {e}"))?;
    let host = parsed
        .host_str()
        .filter(|h| !h.is_empty())
        .ok_or_else(|| "В адресе отсутствует IP или хост.".to_string())?;
    let port = parsed.port().unwrap_or(8765);
    let mut token = String::new();
    for (k, v) in parsed.query_pairs() {
        if k == "token" && !v.trim().is_empty() {
            token = v.trim().to_string();
            break;
        }
    }
    if let Some(pin) = pin_override.map(str::trim).filter(|s| !s.is_empty()) {
        token = pin.to_string();
    }
    if token.is_empty() {
        return Err("Укажите 6-значный PIN-код подключения.".into());
    }
    let scheme = if parsed.scheme() == "https" { "https" } else { "http" };
    Ok((format!("{scheme}://{host}:{port}"), token))
}

fn build_lan_http_client(timeout_secs: u64) -> Result<reqwest::Client, String> {
    reqwest::Client::builder()
        .no_proxy()
        .connect_timeout(std::time::Duration::from_secs(6))
        .timeout(std::time::Duration::from_secs(timeout_secs))
        .build()
        .map_err(|e| format!("HTTP клиент LAN: {e}"))
}

pub async fn fetch_phone_lan_manifest(
    target: &str,
    pin_override: Option<&str>,
) -> Result<(String, String, LanSyncManifest), String> {
    let (base_url, token) = parse_lan_sync_target(target, pin_override)?;
    let client = build_lan_http_client(12)?;
    let url = format!("{base_url}/api/manifest?token={}", urlencoding::encode(&token));
    let resp = client
        .get(&url)
        .send()
        .await
        .map_err(|e| format!("Не удалось подключиться к {base_url}: {e}"))?;
    if resp.status().as_u16() == 401 {
        return Err("Неверный PIN-код (HTTP 401).".into());
    }
    if !resp.status().is_success() {
        return Err(format!("Телефон вернул HTTP {}", resp.status().as_u16()));
    }
    let manifest = resp
        .json::<LanSyncManifest>()
        .await
        .map_err(|e| format!("Ошибка чтения манифеста телефона: {e}"))?;
    Ok((base_url, token, manifest))
}

pub async fn pull_tracks_from_phone_lan(
    base_url: &str,
    token: &str,
    manifest: &LanSyncManifest,
    music_dir: &std::path::Path,
    smart_folders: bool,
    existing_filenames: &HashSet<String>,
) -> Result<PhonePullResult, String> {
    std::fs::create_dir_all(music_dir).map_err(|e| format!("Ошибка создания папки музыки: {e}"))?;
    let client = build_lan_http_client(120)?;
    let mut downloaded_tracks = 0usize;
    let mut skipped_existing = 0usize;
    let mut lyrics_downloaded = 0usize;
    let mut imported_paths = Vec::new();
    let mut seen_names: HashSet<String> = existing_filenames
        .iter()
        .map(|s| s.to_ascii_lowercase())
        .collect();

    for item in &manifest.tracks {
        let raw_name = std::path::Path::new(&item.filename)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("track.mp3");
        let safe_name = sanitize_folder_segment(
            std::path::Path::new(raw_name).file_stem().and_then(|s| s.to_str()).unwrap_or("track"),
            "track",
        );
        let ext = std::path::Path::new(raw_name)
            .extension()
            .and_then(|s| s.to_str())
            .filter(|s| !s.is_empty())
            .unwrap_or("mp3");
        let final_filename = format!("{safe_name}.{ext}");

        let target_folder = if smart_folders {
            smart_music_target_dir(music_dir, &item.artist, &item.album)
        } else {
            music_dir.to_path_buf()
        };
        std::fs::create_dir_all(&target_folder).map_err(|e| format!("Ошибка папки назначения: {e}"))?;
        let dest = target_folder.join(&final_filename);

        if seen_names.contains(&final_filename.to_ascii_lowercase()) || dest.is_file() {
            skipped_existing += 1;
            if item.has_lrc && dest.is_file() {
                let lrc_dest = lrc_sidecar_path(&dest);
                if !lrc_dest.is_file() {
                    let lrc_url = format!("{base_url}/api/lrc/{}?token={}", item.index, urlencoding::encode(token));
                    if let Ok(r) = client.get(&lrc_url).send().await {
                        if r.status().is_success() {
                            if let Ok(txt) = r.text().await {
                                if !txt.trim().is_empty() && std::fs::write(&lrc_dest, txt).is_ok() {
                                    lyrics_downloaded += 1;
                                }
                            }
                        }
                    }
                }
            }
            continue;
        }

        let dl_url = format!("{base_url}/api/track/{}?token={}", item.index, urlencoding::encode(token));
        let resp = client
            .get(&dl_url)
            .send()
            .await
            .map_err(|e| format!("Ошибка загрузки трека {}: {e}", item.title))?;
        if !resp.status().is_success() {
            continue;
        }
        let bytes = resp
            .bytes()
            .await
            .map_err(|e| format!("Ошибка чтения потока трека {}: {e}", item.title))?;
        std::fs::write(&dest, &bytes).map_err(|e| format!("Не удалось записать файл {}: {e}", dest.display()))?;
        seen_names.insert(final_filename.to_ascii_lowercase());
        downloaded_tracks += 1;
        imported_paths.push(dest.to_string_lossy().to_string());

        if item.has_lrc {
            let lrc_url = format!("{base_url}/api/lrc/{}?token={}", item.index, urlencoding::encode(token));
            if let Ok(r) = client.get(&lrc_url).send().await {
                if r.status().is_success() {
                    if let Ok(txt) = r.text().await {
                        if !txt.trim().is_empty() && std::fs::write(lrc_sidecar_path(&dest), txt).is_ok() {
                            lyrics_downloaded += 1;
                        }
                    }
                }
            }
        }
    }

    Ok(PhonePullResult {
        host_name: manifest.host_name.clone(),
        total_remote_tracks: manifest.tracks.len(),
        downloaded_tracks,
        skipped_existing,
        lyrics_downloaded,
        imported_paths,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn renders_valid_qr_svg_and_detects_ips() {
        let svg = render_qr_svg("ytdl-sync://192.168.1.10:8765?token=123456").unwrap();
        assert!(svg.contains("<svg"));
        assert!(svg.contains("</svg>"));
        let _ips = detect_lan_ipv4_candidates();
    }

    #[tokio::test]
    async fn lan_sync_enforces_token_and_transfers_track_and_lrc() {
        let dir = std::env::temp_dir().join(format!("ytdl_lansync_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let mp3 = dir.join("Night Drive.mp3");
        let lrc = dir.join("Night Drive.lrc");
        std::fs::write(&mp3, b"FAKE_MP3_PAYLOAD_1234567890").unwrap();
        std::fs::write(&lrc, b"[00:01.00]Test lyric line\n").unwrap();

        let track = MediaLibraryTrack {
            id: "lib_1".into(),
            path: mp3.to_string_lossy().to_string(),
            filename: "Night Drive.mp3".into(),
            title: "Night Drive".into(),
            artist: "Synth".into(),
            album: "Neon".into(),
            format: "MP3".into(),
            duration_seconds: 120,
            duration_label: "2:00".into(),
            size_bytes: 27,
            modified_epoch: 100,
            stream_url: String::new(),
            cover_url: None,
            is_video: false,
            subtitle_paths: vec![],
            has_lrc: true,
            lrc_path: Some(lrc.to_string_lossy().to_string()),
        };

        let mgr = LanSyncManager::new();
        let snap = mgr
            .start(&[track], &[], &[], ProfileBackup::default())
            .await
            .unwrap();
        assert!(snap.active);
        assert_eq!(snap.token.len(), 6);

        let client = reqwest::Client::new();
        let bad = client
            .get(format!("http://127.0.0.1:{}/api/manifest?token=000000", snap.port))
            .send()
            .await
            .unwrap();
        assert_eq!(bad.status().as_u16(), 401);

        let ok = client
            .get(format!("http://127.0.0.1:{}/api/manifest?token={}", snap.port, snap.token))
            .send()
            .await
            .unwrap()
            .json::<LanSyncManifest>()
            .await
            .unwrap();
        assert_eq!(ok.tracks.len(), 1);
        assert!(ok.tracks[0].has_lrc);

        let bytes = client
            .get(format!("http://127.0.0.1:{}/api/track/0?token={}", snap.port, snap.token))
            .send()
            .await
            .unwrap()
            .bytes()
            .await
            .unwrap();
        assert_eq!(&bytes[..], b"FAKE_MP3_PAYLOAD_1234567890");

        let lrc_bytes = client
            .get(format!("http://127.0.0.1:{}/api/lrc/0?token={}", snap.port, snap.token))
            .send()
            .await
            .unwrap()
            .text()
            .await
            .unwrap();
        assert!(lrc_bytes.contains("Test lyric line"));

        mgr.stop();
        assert!(!mgr.snapshot().active);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn phone_pull_downloads_missing_tracks_and_lrc_into_music_dir() {
        let src_dir = std::env::temp_dir().join(format!("ytdl_lansrc_{}", uuid::Uuid::new_v4()));
        let dst_dir = std::env::temp_dir().join(format!("ytdl_landst_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&src_dir).unwrap();
        std::fs::create_dir_all(&dst_dir).unwrap();

        let mp3 = src_dir.join("Phone Track.mp3");
        let lrc = src_dir.join("Phone Track.lrc");
        std::fs::write(&mp3, b"PHONE_MP3_DATA_999").unwrap();
        std::fs::write(&lrc, b"[00:02.50]Phone lyric\n").unwrap();

        let track = MediaLibraryTrack {
            id: "ph_1".into(),
            path: mp3.to_string_lossy().to_string(),
            filename: "Phone Track.mp3".into(),
            title: "Phone Track".into(),
            artist: "Mobile Artist".into(),
            album: "On The Go".into(),
            format: "MP3".into(),
            duration_seconds: 90,
            duration_label: "1:30".into(),
            size_bytes: 18,
            modified_epoch: 200,
            stream_url: String::new(),
            cover_url: None,
            is_video: false,
            subtitle_paths: vec![],
            has_lrc: true,
            lrc_path: Some(lrc.to_string_lossy().to_string()),
        };

        let mgr = LanSyncManager::new();
        let snap = mgr.start(&[track], &[], &[], ProfileBackup::default()).await.unwrap();
        let url_input = format!("ytdl-sync://127.0.0.1:{}?token={}", snap.port, snap.token);
        let (base_url, token, manifest) = fetch_phone_lan_manifest(&url_input, None).await.unwrap();
        assert_eq!(manifest.tracks.len(), 1);

        let existing = HashSet::new();
        let pull = pull_tracks_from_phone_lan(&base_url, &token, &manifest, &dst_dir, true, &existing)
            .await
            .unwrap();
        assert_eq!(pull.downloaded_tracks, 1);
        assert_eq!(pull.lyrics_downloaded, 1);
        let expected_mp3 = dst_dir.join("Mobile Artist").join("On The Go").join("Phone Track.mp3");
        let expected_lrc = dst_dir.join("Mobile Artist").join("On The Go").join("Phone Track.lrc");
        assert_eq!(std::fs::read(&expected_mp3).unwrap(), b"PHONE_MP3_DATA_999");
        assert_eq!(std::fs::read_to_string(&expected_lrc).unwrap(), "[00:02.50]Phone lyric\n");

        mgr.stop();
        let _ = std::fs::remove_dir_all(&src_dir);
        let _ = std::fs::remove_dir_all(&dst_dir);
    }
}
