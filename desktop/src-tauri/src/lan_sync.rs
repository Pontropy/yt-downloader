use futures_util::StreamExt;
use lofty::config::WriteOptions;
use lofty::picture::{MimeType, Picture, PictureType};
use lofty::prelude::*;
use lofty::probe::Probe;
use lofty::tag::Tag;
use qrcode::render::svg;
use qrcode::QrCode;
use serde::{Deserialize, Deserializer, Serialize};
use std::collections::HashSet;
use std::io::SeekFrom;
use std::net::{IpAddr, Ipv4Addr, ToSocketAddrs, UdpSocket};
use std::path::PathBuf;
use std::sync::Arc;
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::watch;

use crate::config::{MusicPlaylist, ProfileBackup};
use crate::library::{
    extract_audio_cover_bytes, sanitize_folder_segment, smart_music_target_dir, MediaLibraryTrack,
};
use crate::lyrics::lrc_sidecar_path;
use crate::proxy_server::parse_http_range;

fn ser_opt_u32_as_string<S>(val: &Option<u32>, serializer: S) -> Result<S::Ok, S::Error>
where
    S: serde::Serializer,
{
    match val {
        Some(n) => serializer.serialize_str(&n.to_string()),
        None => serializer.serialize_str(""),
    }
}

fn de_opt_u32_flex<'de, D>(deserializer: D) -> Result<Option<u32>, D::Error>
where
    D: Deserializer<'de>,
{
    #[derive(Deserialize)]
    #[serde(untagged)]
    enum Flex {
        Num(u32),
        Str(String),
        Null,
    }
    match Option::<Flex>::deserialize(deserializer)? {
        Some(Flex::Num(n)) => Ok(Some(n)),
        Some(Flex::Str(s)) => {
            let trimmed = s.trim();
            if trimmed.is_empty() {
                Ok(None)
            } else {
                Ok(trimmed.split('/').next().and_then(|p| p.trim().parse::<u32>().ok()))
            }
        }
        _ => Ok(None),
    }
}

fn is_safe_lan_rel_path(raw: &str) -> bool {
    raw.starts_with('/')
        && !raw.starts_with("//")
        && !raw.contains(['?', '#', '@', '\\', '\r', '\n'])
}

fn allowlisted_media_ext(raw_ext: &str) -> &'static str {
    match raw_ext.trim().to_ascii_lowercase().as_str() {
        "mp3" => "mp3",
        "flac" => "flac",
        "m4a" => "m4a",
        "opus" => "opus",
        "ogg" => "ogg",
        "wav" => "wav",
        "aac" => "aac",
        "mp4" => "mp4",
        "mkv" => "mkv",
        "webm" => "webm",
        "mov" => "mov",
        _ => "mp3",
    }
}

fn sanitize_content_disposition_name(raw: &str) -> String {
    let clean: String = raw
        .chars()
        .map(|c| match c {
            '"' | '\\' | '/' | '\r' | '\n' | '\0' => '_',
            c if c.is_control() => '_',
            _ => c,
        })
        .collect();
    if clean.trim().is_empty() {
        "track.bin".to_string()
    } else {
        clean
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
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
    #[serde(default)]
    pub genre: String,
    #[serde(default)]
    pub year: String,
    #[serde(default, serialize_with = "ser_opt_u32_as_string", deserialize_with = "de_opt_u32_flex")]
    pub track_number: Option<u32>,
    #[serde(default)]
    pub is_video: bool,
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

#[derive(Default)]
struct LanManagerState {
    generation: u64,
    session: Option<LanSessionData>,
    shutdown_tx: Option<watch::Sender<bool>>,
}

#[derive(Clone)]
pub struct LanSyncManager {
    state: Arc<std::sync::Mutex<LanManagerState>>,
    op_lock: Arc<tokio::sync::Mutex<()>>,
}

impl LanSyncManager {
    pub fn new() -> Self {
        Self {
            state: Arc::new(std::sync::Mutex::new(LanManagerState::default())),
            op_lock: Arc::new(tokio::sync::Mutex::new(())),
        }
    }

    pub fn current_generation(&self) -> u64 {
        self.state.lock().map(|st| st.generation).unwrap_or(0)
    }

    pub fn snapshot(&self) -> LanSyncStateSnapshot {
        let guard = self.state.lock().ok();
        match guard.as_deref().and_then(|st| st.session.as_ref()) {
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
        let _op = self.op_lock.lock().await;
        self.stop();
        let start_gen = self.state.lock().map(|st| st.generation).unwrap_or(0);

        let listener = TcpListener::bind("0.0.0.0:0")
            .await
            .map_err(|e| format!("Не удалось открыть LAN-порт: {e}"))?;
        if self.state.lock().map(|st| st.generation != start_gen).unwrap_or(true) {
            return Err("LAN-передача была остановлена.".into());
        }
        let port = listener
            .local_addr()
            .map_err(|e| format!("Не удалось получить порт: {e}"))?
            .port();

        let tracks_owned = tracks.to_vec();
        let (ips, host_name, track_files, manifest_tracks) =
            tokio::task::spawn_blocking(move || {
                let ips = detect_lan_ipv4_candidates();
                let host_name = detect_host_name();
                let mut track_files = Vec::with_capacity(tracks_owned.len());
                let mut manifest_tracks = Vec::with_capacity(tracks_owned.len());
                for (idx, tr) in tracks_owned.into_iter().enumerate() {
                    let pb = PathBuf::from(&tr.path);
                    let lrc_exists = lrc_sidecar_path(&pb).is_file();
                    let has_cover =
                        tr.cover_url.is_some() || extract_audio_cover_bytes(&pb).is_some();
                    track_files.push(pb);
                    manifest_tracks.push(LanTrackManifestItem {
                        index: idx,
                        id: tr.id,
                        filename: tr.filename,
                        title: tr.title,
                        artist: tr.artist,
                        album: tr.album,
                        format: tr.format,
                        duration_seconds: tr.duration_seconds,
                        size_bytes: tr.size_bytes,
                        has_lrc: lrc_exists,
                        has_cover,
                        download_path: format!("/api/track/{idx}"),
                        lrc_path: if lrc_exists {
                            Some(format!("/api/lrc/{idx}"))
                        } else {
                            None
                        },
                        cover_path: if has_cover {
                            Some(format!("/api/cover/{idx}"))
                        } else {
                            None
                        },
                        genre: tr.genre,
                        year: tr.year,
                        track_number: tr.track_number,
                        is_video: tr.is_video,
                    });
                }
                (ips, host_name, track_files, manifest_tracks)
            })
            .await
            .map_err(|e| format!("Ошибка подготовки LAN-передачи: {e}"))?;

        if self.state.lock().map(|st| st.generation != start_gen).unwrap_or(true) {
            return Err("LAN-передача была остановлена.".into());
        }

        let primary_ip = ips
            .first()
            .cloned()
            .unwrap_or_else(|| "127.0.0.1".to_string());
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

        let (tx, mut rx) = watch::channel(false);
        let prev_tx = {
            let mut st = self
                .state
                .lock()
                .map_err(|_| "Внутренняя ошибка состояния LAN.".to_string())?;
            if st.generation != start_gen {
                return Err("LAN-передача была остановлена.".into());
            }
            st.session = Some(data);
            st.shutdown_tx.replace(tx)
        };
        if let Some(prev) = prev_tx {
            let _ = prev.send(true);
        }

        let mgr = self.clone();
        tokio::spawn(async move {
            loop {
                tokio::select! {
                    changed = rx.changed() => {
                        if changed.is_err() || *rx.borrow() {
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
                            Err(e) => {
                                if matches!(
                                    e.kind(),
                                    std::io::ErrorKind::ConnectionReset
                                        | std::io::ErrorKind::ConnectionAborted
                                        | std::io::ErrorKind::Interrupted
                                        | std::io::ErrorKind::WouldBlock
                                ) {
                                    tokio::time::sleep(std::time::Duration::from_millis(50)).await;
                                    continue;
                                }
                                if let Ok(mut st) = mgr.state.lock() {
                                    if st.generation == start_gen {
                                        st.session = None;
                                        st.shutdown_tx = None;
                                    }
                                }
                                break;
                            }
                        }
                    }
                }
            }
        });

        Ok(self.snapshot())
    }

    pub fn stop(&self) {
        let prev_tx = if let Ok(mut st) = self.state.lock() {
            st.generation = st.generation.wrapping_add(1);
            st.session = None;
            st.shutdown_tx.take()
        } else {
            None
        };
        if let Some(tx) = prev_tx {
            let _ = tx.send(true);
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

async fn write_http_head_or_bytes(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    body: &[u8],
    send_body: bool,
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
    if send_body && !body.is_empty() {
        stream.write_all(body).await?;
    }
    Ok(())
}

async fn write_json_or_bytes(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    body: &[u8],
) -> Result<(), std::io::Error> {
    write_http_head_or_bytes(stream, status, content_type, body, true).await
}

async fn read_lan_http_head(stream: &mut TcpStream) -> Result<String, ()> {
    let mut raw = Vec::with_capacity(2048);
    let mut chunk = [0u8; 2048];
    let deadline = std::time::Duration::from_secs(5);
    loop {
        if raw.len() >= 16_384 {
            break;
        }
        let n = tokio::time::timeout(deadline, stream.read(&mut chunk))
            .await
            .map_err(|_| ())?
            .map_err(|_| ())?;
        if n == 0 {
            break;
        }
        raw.extend_from_slice(&chunk[..n]);
        if raw.windows(4).any(|w| w == b"\r\n\r\n") || raw.windows(2).any(|w| w == b"\n\n") {
            break;
        }
    }
    if raw.is_empty() {
        return Err(());
    }
    Ok(String::from_utf8_lossy(&raw).into_owned())
}

async fn handle_lan_connection(
    mgr: LanSyncManager,
    mut stream: TcpStream,
    peer_ip: String,
) -> Result<(), ()> {
    let req_text = read_lan_http_head(&mut stream).await?;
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
    let session_opt = mgr.state.lock().ok().and_then(|st| st.session.clone());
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
        let _ = write_http_head_or_bytes(&mut stream, "200 OK", "application/json; charset=utf-8", &body, method != "HEAD").await;
        return Ok(());
    }

    if path == "/api/manifest" {
        if let Ok(mut st) = mgr.state.lock() {
            if let Some(ref mut s) = st.session {
                s.last_client = Some(peer_ip.clone());
            }
        }
        let body = serde_json::to_vec(&sess.manifest).unwrap_or_default();
        let _ = write_http_head_or_bytes(&mut stream, "200 OK", "application/json; charset=utf-8", &body, method != "HEAD").await;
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
        let Ok(mut file) = tokio::fs::File::open(track_path).await else {
            let _ = write_json_or_bytes(&mut stream, "404 Not Found", "text/plain", b"Missing file").await;
            return Ok(());
        };
        let total = file.metadata().await.map(|m| m.len()).unwrap_or(0);
        let (status, start, end) = if total == 0 {
            ("200 OK", 0, 0)
        } else {
            parse_http_range(range_hdr.as_deref(), total)
        };
        let chunk_len = if total == 0 { 0 } else { end - start + 1 };
        let fname = track_path.file_name().and_then(|s| s.to_str()).unwrap_or("track.bin");
        let safe_disp_name = sanitize_content_disposition_name(fname);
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
             Access-Control-Allow-Origin: *\r\n\
             Content-Disposition: attachment; filename=\"{safe_disp_name}\"\r\n\
             Accept-Ranges: bytes\r\n\
             Connection: close\r\n\r\n"
        );
        if stream.write_all(hdr.as_bytes()).await.is_err() {
            return Ok(());
        }
        if method == "GET" && chunk_len > 0 {
            if file.seek(SeekFrom::Start(start)).await.is_err() {
                return Ok(());
            }
            let mut remaining = chunk_len;
            let mut buf = vec![0u8; 65_536];
            while remaining > 0 {
                let want = (remaining as usize).min(buf.len());
                let Ok(read_n) = file.read(&mut buf[..want]).await else {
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
            if let Ok(mut st) = mgr.state.lock() {
                if let Some(ref mut s) = st.session {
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
                if let Ok(bytes) = tokio::fs::read(&lrc).await {
                    let _ = write_http_head_or_bytes(&mut stream, "200 OK", "text/plain; charset=utf-8", &bytes, method != "HEAD").await;
                    return Ok(());
                }
            }
        }
        let _ = write_json_or_bytes(&mut stream, "404 Not Found", "text/plain", b"No lyrics").await;
        return Ok(());
    }

    if let Some(idx_str) = path.strip_prefix("/api/cover/") {
        if let Ok(idx) = idx_str.parse::<usize>() {
            if let Some(track_path) = sess.track_files.get(idx).cloned() {
                let cov_opt = tokio::task::spawn_blocking(move || extract_audio_cover_bytes(&track_path))
                    .await
                    .ok()
                    .flatten();
                if let Some((mime, bytes)) = cov_opt {
                    let _ = write_http_head_or_bytes(&mut stream, "200 OK", &mime, &bytes, method != "HEAD").await;
                    return Ok(());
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
    #[serde(default)]
    pub downloaded_videos: usize,
    pub skipped_existing: usize,
    pub lyrics_downloaded: usize,
    #[serde(default)]
    pub covers_imported: usize,
    pub imported_paths: Vec<String>,
}

fn authority_has_explicit_port(url_str: &str) -> bool {
    let Some((_, after_scheme)) = url_str.split_once("://") else {
        return false;
    };
    let authority = after_scheme.split(['/', '?', '#']).next().unwrap_or("");
    let host_port = authority.rsplit('@').next().unwrap_or(authority);
    if let Some(rest) = host_port.strip_prefix('[') {
        let Some((_, after_bracket)) = rest.split_once(']') else {
            return false;
        };
        return after_bracket
            .strip_prefix(':')
            .map(|p| !p.is_empty() && p.chars().all(|c| c.is_ascii_digit()))
            .unwrap_or(false);
    }
    host_port
        .rsplit_once(':')
        .map(|(_, p)| !p.is_empty() && p.chars().all(|c| c.is_ascii_digit()))
        .unwrap_or(false)
}

pub fn parse_lan_sync_target(target: &str, pin_override: Option<&str>) -> Result<(String, String), String> {
    let trimmed = target.trim();
    if trimmed.is_empty() {
        return Err("Введите адрес, код подключения или ссылку ytdl-sync:// с телефона.".into());
    }
    let normalized = if trimmed.len() >= 12 && trimmed[..12].eq_ignore_ascii_case("ytdl-sync://") {
        format!("http://{}", &trimmed[12..])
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
    let port = if authority_has_explicit_port(&normalized) {
        parsed
            .port()
            .or_else(|| parsed.port_or_known_default())
            .unwrap_or(8765)
    } else {
        parsed.port().unwrap_or(8765)
    };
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
    let mut b = reqwest::Client::builder()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(std::time::Duration::from_secs(8));
    if timeout_secs > 0 {
        b = b.timeout(std::time::Duration::from_secs(timeout_secs));
    }
    b.build().map_err(|e| format!("HTTP клиент LAN: {e}"))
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

fn embed_or_save_pulled_cover(audio_path: &std::path::Path, mime: &str, bytes: &[u8]) -> bool {
    if bytes.is_empty() {
        return false;
    }
    let mtype = if mime.to_ascii_lowercase().contains("png") {
        MimeType::Png
    } else {
        MimeType::Jpeg
    };
    if let Ok(probe) = Probe::open(audio_path) {
        if let Ok(mut tagged) = probe.read() {
            let tag_type = tagged.primary_tag_type();
            if tagged.primary_tag().is_none() {
                tagged.insert_tag(Tag::new(tag_type));
            }
            if let Some(tag) = tagged.primary_tag_mut() {
                let already = tag.get_picture_type(PictureType::CoverFront).is_some() || !tag.pictures().is_empty();
                if !already {
                    let pic = Picture::new_unchecked(PictureType::CoverFront, Some(mtype.clone()), None, bytes.to_vec());
                    tag.push_picture(pic);
                    if tagged.save_to_path(audio_path, WriteOptions::default()).is_ok() {
                        return true;
                    }
                } else {
                    return false;
                }
            }
        }
    }
    let ext = if mtype == MimeType::Png { "png" } else { "jpg" };
    let stem = audio_path.file_stem().and_then(|s| s.to_str()).unwrap_or("cover");
    if let Some(parent) = audio_path.parent() {
        let sidecar = parent.join(format!("{stem}.{ext}"));
        if !sidecar.exists() && std::fs::write(&sidecar, bytes).is_ok() {
            return true;
        }
    }
    false
}

async fn backfill_pulled_extras(
    client: &reqwest::Client,
    base_url: &str,
    token: &str,
    item: &LanTrackManifestItem,
    dest_file: &std::path::Path,
) -> (usize, usize) {
    let mut lrc_inc = 0usize;
    let mut cov_inc = 0usize;
    if item.has_lrc {
        let identity = crate::lyrics::file_identity(dest_file);
        let lrc_dest = lrc_sidecar_path(dest_file);
        if !lrc_dest.is_file() {
            let lrc_rel = item
                .lrc_path
                .as_deref()
                .filter(|p| is_safe_lan_rel_path(p))
                .map(str::to_string)
                .unwrap_or_else(|| format!("/api/lrc/{}", item.index));
            let lrc_url = format!("{base_url}{lrc_rel}?token={}", urlencoding::encode(token));
            if let Ok(r) = client.get(&lrc_url).send().await {
                if r.status().is_success() && r.content_length().unwrap_or(0) <= 1_048_576 {
                    if let Ok(raw_bytes) = r.bytes().await {
                        if raw_bytes.len() <= 1_048_576 {
                            let txt = String::from_utf8_lossy(&raw_bytes);
                            if !txt.trim().is_empty() && identity.as_deref().is_some_and(|id|
                                crate::lyrics::save_new_lrc(dest_file, &txt, id).is_ok()) {
                                lrc_inc += 1;
                            }
                        }
                    }
                }
            }
        }
    }
    let ext_low = dest_file.extension().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase();
    let is_video_ext = matches!(ext_low.as_str(), "mp4" | "mkv" | "webm" | "mov");
    if !item.is_video && !is_video_ext && (item.has_cover || item.cover_path.is_some()) {
        let dest_for_probe = dest_file.to_path_buf();
        let has_existing_cov = tokio::task::spawn_blocking(move || extract_audio_cover_bytes(&dest_for_probe).is_some())
            .await
            .unwrap_or(false);
        if !has_existing_cov {
            let cov_rel = item
                .cover_path
                .as_deref()
                .filter(|p| is_safe_lan_rel_path(p))
                .map(str::to_string)
                .unwrap_or_else(|| format!("/api/cover/{}", item.index));
            let cov_url = format!("{base_url}{cov_rel}?token={}", urlencoding::encode(token));
            if let Ok(r) = client.get(&cov_url).send().await {
                if r.status().is_success() && r.content_length().unwrap_or(0) <= 8_388_608 {
                    let ctype = r
                        .headers()
                        .get(reqwest::header::CONTENT_TYPE)
                        .and_then(|v| v.to_str().ok())
                        .unwrap_or("image/jpeg")
                        .to_string();
                    if let Ok(bytes) = r.bytes().await {
                        if bytes.len() <= 8_388_608 {
                            let dest_owned = dest_file.to_path_buf();
                            let ok = tokio::task::spawn_blocking(move || {
                                embed_or_save_pulled_cover(&dest_owned, &ctype, &bytes)
                            })
                            .await
                            .unwrap_or(false);
                            if ok {
                                cov_inc += 1;
                            }
                        }
                    }
                }
            }
        }
    }
    (lrc_inc, cov_inc)
}

fn existing_file_matches_manifest_item(dest: &std::path::Path, item: &LanTrackManifestItem) -> bool {
    let Ok(tagged) = Probe::open(dest).and_then(|p| p.read()) else {
        // Reject 0-byte, truncated, or wildly mismatched corrupt files when the remote track is real-sized.
        if item.size_bytes >= 10_000 {
            if let Ok(meta) = std::fs::metadata(dest) {
                let len = meta.len();
                if len < 10_000 || len.abs_diff(item.size_bytes) > (item.size_bytes / 2).max(1_000_000) {
                    return false;
                }
            }
        }
        return true;
    };
    let dur = tagged.properties().duration().as_secs();
    if item.duration_seconds > 0 && dur > 0 && dur.abs_diff(item.duration_seconds) > 6 {
        return false;
    }
    if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
        let local_title = tag.title().map(|s| s.trim().to_lowercase()).unwrap_or_default();
        let remote_title = item.title.trim().to_lowercase();
        if !local_title.is_empty() && !remote_title.is_empty()
            && local_title != remote_title
            && !local_title.contains(&remote_title)
            && !remote_title.contains(&local_title)
        {
            return false;
        }
        let local_artist = tag.artist().map(|s| s.trim().to_lowercase()).unwrap_or_default();
        let remote_artist = item.artist.trim().to_lowercase();
        if !local_artist.is_empty() && !remote_artist.is_empty()
            && local_artist != remote_artist
            && !local_artist.contains(&remote_artist)
            && !remote_artist.contains(&local_artist)
        {
            return false;
        }
    }
    true
}

#[allow(dead_code)]
pub async fn pull_tracks_from_phone_lan(
    base_url: &str,
    token: &str,
    manifest: &LanSyncManifest,
    music_dir: &std::path::Path,
    smart_folders: bool,
    existing_filenames: &HashSet<String>,
) -> Result<PhonePullResult, String> {
    let empty_videos = HashSet::new();
    pull_tracks_from_phone_lan_selective(
        base_url,
        token,
        manifest,
        music_dir,
        music_dir,
        smart_folders,
        existing_filenames,
        &empty_videos,
        None,
    )
    .await
}

fn lan_dest_is_free(cand_path: &std::path::Path, is_audio: bool) -> bool {
    if is_audio { crate::lyrics::free_audio_stem(cand_path) } else { !cand_path.exists() }
}

#[cfg(windows)]
fn move_file_no_overwrite(src: &std::path::Path, dst: &std::path::Path) -> std::io::Result<()> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Storage::FileSystem::MoveFileExW;
    let src_w: Vec<u16> = src.as_os_str().encode_wide().chain(Some(0)).collect();
    let dst_w: Vec<u16> = dst.as_os_str().encode_wide().chain(Some(0)).collect();
    // dwFlags = 0 forbids overwriting an existing target atomically on NTFS/FAT32/exFAT/SMB.
    let ok = unsafe { MoveFileExW(src_w.as_ptr(), dst_w.as_ptr(), 0) };
    if ok != 0 {
        Ok(())
    } else {
        Err(std::io::Error::last_os_error())
    }
}

#[cfg(not(windows))]
fn move_file_no_overwrite(_src: &std::path::Path, _dst: &std::path::Path) -> std::io::Result<()> {
    Err(std::io::Error::new(std::io::ErrorKind::Unsupported, "MoveFileExW unavailable"))
}

fn copy_file_create_new(src: &std::path::Path, dst: &std::path::Path) -> std::io::Result<()> {
    use std::io::Write;
    let expected_len = std::fs::metadata(src)?.len();
    let mut dst_file = std::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(dst)?;
    let res = (|| -> std::io::Result<()> {
        let mut src_file = std::fs::File::open(src)?;
        let copied = std::io::copy(&mut src_file, &mut dst_file)?;
        dst_file.flush()?;
        dst_file.sync_all()?;
        if copied != expected_len {
            return Err(std::io::Error::new(
                std::io::ErrorKind::UnexpectedEof,
                format!("Неполное копирование: {copied} из {expected_len} байт"),
            ));
        }
        Ok(())
    })();
    if res.is_err() {
        let _ = std::fs::remove_file(dst);
    }
    res
}

fn publish_lan_part_with_linker<FL, FM>(
    part: &std::path::Path,
    target_folder: &std::path::Path,
    safe_name: &str,
    artist: &str,
    ext: &str,
    initial_name: &str,
    initial_dest: &std::path::Path,
    require_free_lrc: bool,
    mut hard_linker: FL,
    mut no_overwrite_mover: FM,
) -> Result<(String, PathBuf), String>
where
    FL: FnMut(&std::path::Path, &std::path::Path) -> std::io::Result<()>,
    FM: FnMut(&std::path::Path, &std::path::Path) -> std::io::Result<()>,
{
    let mut cur_name = initial_name.to_string();
    let mut cur_dest = initial_dest.to_path_buf();
    let mut last_err: Option<String> = None;

    for _attempt in 0..32 {
        if !lan_dest_is_free(&cur_dest, require_free_lrc) {
            let (next_name, next_dest) =
                find_unique_lan_dest(target_folder, safe_name, artist, ext, require_free_lrc);
            cur_name = next_name;
            cur_dest = next_dest;
        }
        match hard_linker(part, &cur_dest) {
            Ok(()) => {
                let _ = std::fs::remove_file(part);
                return Ok((cur_name, cur_dest));
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                let (next_name, next_dest) =
                    find_unique_lan_dest(target_folder, safe_name, artist, ext, require_free_lrc);
                cur_name = next_name;
                cur_dest = next_dest;
                continue;
            }
            Err(link_err) => {
                // Hardlinks unsupported (e.g. FAT32/exFAT/SMB) — fall back safely without overwriting or losing `part`.
                match no_overwrite_mover(part, &cur_dest) {
                    Ok(()) => return Ok((cur_name, cur_dest)),
                    Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                        let (next_name, next_dest) = find_unique_lan_dest(
                            target_folder,
                            safe_name,
                            artist,
                            ext,
                            require_free_lrc,
                        );
                        cur_name = next_name;
                        cur_dest = next_dest;
                        continue;
                    }
                    Err(_move_err) => match copy_file_create_new(part, &cur_dest) {
                        Ok(()) => {
                            let _ = std::fs::remove_file(part);
                            return Ok((cur_name, cur_dest));
                        }
                        Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                            let (next_name, next_dest) = find_unique_lan_dest(
                                target_folder,
                                safe_name,
                                artist,
                                ext,
                                require_free_lrc,
                            );
                            cur_name = next_name;
                            cur_dest = next_dest;
                            continue;
                        }
                        Err(copy_err) => {
                            last_err = Some(format!(
                                "Не удалось сохранить файл {} (hardlink: {link_err}; copy: {copy_err}). Временный файл сохранён: {}",
                                cur_dest.display(),
                                part.display()
                            ));
                            break;
                        }
                    },
                }
            }
        }
    }

    Err(last_err.unwrap_or_else(|| {
        format!(
            "Имя файла постоянно занято. Временный файл сохранён: {}",
            part.display()
        )
    }))
}

fn publish_lan_part_safely(
    part: &std::path::Path,
    target_folder: &std::path::Path,
    safe_name: &str,
    artist: &str,
    ext: &str,
    initial_name: &str,
    initial_dest: &std::path::Path,
    require_free_lrc: bool,
) -> Result<(String, PathBuf), String> {
    publish_lan_part_with_linker(
        part,
        target_folder,
        safe_name,
        artist,
        ext,
        initial_name,
        initial_dest,
        require_free_lrc,
        |src, dst| std::fs::hard_link(src, dst),
        move_file_no_overwrite,
    )
}

fn find_unique_lan_dest(
    target_folder: &std::path::Path,
    safe_name: &str,
    artist: &str,
    ext: &str,
    require_free_lrc: bool,
) -> (String, std::path::PathBuf) {
    let clean_artist = artist.trim();
    if !clean_artist.is_empty() {
        let safe_artist = sanitize_folder_segment(clean_artist, "");
        if !safe_artist.is_empty() {
            let cand_name = format!("{safe_artist} - {safe_name}.{ext}");
            let cand_path = target_folder.join(&cand_name);
            if lan_dest_is_free(&cand_path, require_free_lrc) {
                return (cand_name, cand_path);
            }
        }
    }
    let mut n = 2usize;
    loop {
        let cand_name = format!("{safe_name} ({n}).{ext}");
        let cand_path = target_folder.join(&cand_name);
        if lan_dest_is_free(&cand_path, require_free_lrc) {
            return (cand_name, cand_path);
        }
        n += 1;
    }
}

pub async fn pull_tracks_from_phone_lan_selective(
    base_url: &str,
    token: &str,
    manifest: &LanSyncManifest,
    music_dir: &std::path::Path,
    video_dir: &std::path::Path,
    smart_folders: bool,
    existing_filenames: &HashSet<String>,
    existing_video_filenames: &HashSet<String>,
    selected_indices: Option<&HashSet<usize>>,
) -> Result<PhonePullResult, String> {
    std::fs::create_dir_all(music_dir).map_err(|e| format!("Ошибка создания папки музыки: {e}"))?;
    let client = build_lan_http_client(20)?;
    let stream_client = build_lan_http_client(0)?;
    let mut downloaded_tracks = 0usize;
    let mut downloaded_videos = 0usize;
    let mut skipped_existing = 0usize;
    let mut lyrics_downloaded = 0usize;
    let mut covers_imported = 0usize;
    let mut imported_paths = Vec::new();
    let mut seen_music_names: HashSet<String> = existing_filenames
        .iter()
        .map(|s| s.to_lowercase())
        .collect();
    let mut seen_video_names: HashSet<String> = existing_video_filenames
        .iter()
        .map(|s| s.to_lowercase())
        .collect();

    for item in &manifest.tracks {
        if let Some(sel) = selected_indices {
            if !sel.contains(&item.index) {
                continue;
            }
        }
        let raw_name = std::path::Path::new(&item.filename)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("track.mp3");
        let safe_name = sanitize_folder_segment(
            std::path::Path::new(raw_name).file_stem().and_then(|s| s.to_str()).unwrap_or("track"),
            "track",
        );
        let raw_ext = std::path::Path::new(raw_name)
            .extension()
            .and_then(|s| s.to_str())
            .unwrap_or("mp3");
        let ext = allowlisted_media_ext(raw_ext);
        let is_vid = item.is_video || matches!(ext, "mp4" | "mkv" | "webm" | "mov");
        let mut final_filename = format!("{safe_name}.{ext}");

        let target_folder = if is_vid {
            std::fs::create_dir_all(video_dir).map_err(|e| format!("Ошибка создания папки видео: {e}"))?;
            video_dir.to_path_buf()
        } else if smart_folders {
            smart_music_target_dir(music_dir, &item.artist, &item.album)
        } else {
            music_dir.to_path_buf()
        };
        std::fs::create_dir_all(&target_folder).map_err(|e| format!("Ошибка папки назначения: {e}"))?;
        let mut dest = target_folder.join(&final_filename);
        let lower_fname = final_filename.to_lowercase();
        let artist_low = item.artist.trim().to_lowercase();
        let album_low = item.album.trim().to_lowercase();
        let dedup_key = if smart_folders && !is_vid && !album_low.is_empty() {
            format!("{artist_low}::{album_low}::{lower_fname}")
        } else if artist_low.is_empty() {
            lower_fname.clone()
        } else {
            format!("{artist_low}::{lower_fname}")
        };
        let legacy_dedup_key = if artist_low.is_empty() {
            lower_fname.clone()
        } else {
            format!("{artist_low}::{lower_fname}")
        };
        let alt_artist_name = if !artist_low.is_empty() {
            let safe_artist = sanitize_folder_segment(item.artist.trim(), "");
            if !safe_artist.is_empty() {
                Some(format!("{safe_artist} - {safe_name}.{ext}"))
            } else {
                None
            }
        } else {
            None
        };
        let seen_names = if is_vid {
            &mut seen_video_names
        } else {
            &mut seen_music_names
        };

        let mut is_same_existing = false;
        let mut metadata_rejected = false;
        if dest.is_file() {
            let dest_chk = dest.clone();
            let item_chk = item.clone();
            is_same_existing = tokio::task::spawn_blocking(move || {
                existing_file_matches_manifest_item(&dest_chk, &item_chk)
            })
            .await
            .unwrap_or(false);
            if !is_same_existing {
                metadata_rejected = true;
            }
        }

        let mut existing_match_dest: Option<PathBuf> = if is_same_existing {
            Some(dest.clone())
        } else {
            None
        };
        if existing_match_dest.is_none() {
            if let Some(ref cand_name) = alt_artist_name {
                let cand_path = target_folder.join(cand_name);
                if cand_path.is_file() {
                    let cand_chk = cand_path.clone();
                    let item_chk = item.clone();
                    let matched = tokio::task::spawn_blocking(move || {
                        existing_file_matches_manifest_item(&cand_chk, &item_chk)
                    })
                    .await
                    .unwrap_or(false);
                    if matched {
                        existing_match_dest = Some(cand_path);
                    } else {
                        metadata_rejected = true;
                    }
                }
            }
        }
        // Check previously collision-suffixed copies (e.g. "Intro (2).wav") even if the original conflict disappeared.
        if existing_match_dest.is_none() {
            let base_low = safe_name.to_lowercase();
            let alt_base_low = alt_artist_name
                .as_deref()
                .and_then(|s| std::path::Path::new(s).file_stem().and_then(|x| x.to_str()))
                .map(str::to_lowercase);
            let ext_low = ext.to_lowercase();
            let suffix_candidates: Vec<PathBuf> = std::fs::read_dir(&target_folder)
                .ok()
                .into_iter()
                .flat_map(|rd| rd.filter_map(Result::ok))
                .map(|e| e.path())
                .filter(|p| {
                    if !p.is_file() {
                        return false;
                    }
                    let pe = p.extension().and_then(|e| e.to_str()).unwrap_or("").to_lowercase();
                    if pe != ext_low {
                        return false;
                    }
                    let ps = p.file_stem().and_then(|s| s.to_str()).unwrap_or("").to_lowercase();
                    let matches_pref = |pref: &str| {
                        ps.strip_prefix(&format!("{pref} ("))
                            .and_then(|r| r.strip_suffix(')'))
                            .map(|num| !num.is_empty() && num.chars().all(|c| c.is_ascii_digit()))
                            .unwrap_or(false)
                    };
                    matches_pref(&base_low) || alt_base_low.as_deref().map(matches_pref).unwrap_or(false)
                })
                .collect();
            for cand_path in suffix_candidates {
                let cand_chk = cand_path.clone();
                let item_chk = item.clone();
                let matched = tokio::task::spawn_blocking(move || {
                    existing_file_matches_manifest_item(&cand_chk, &item_chk)
                })
                .await
                .unwrap_or(false);
                if matched {
                    existing_match_dest = Some(cand_path);
                    break;
                }
            }
        }

        let exists_by_key = if existing_match_dest.is_some() {
            true
        } else if metadata_rejected {
            // Do not let filename cache override an explicit duration/metadata mismatch on disk.
            false
        } else if is_vid {
            seen_names.contains(&lower_fname)
                || seen_names.contains(&dedup_key)
                || seen_names.contains(&legacy_dedup_key)
        } else if !smart_folders {
            seen_names.contains(&dedup_key)
                || seen_names.contains(&legacy_dedup_key)
                || (artist_low.is_empty() && seen_names.contains(&lower_fname))
        } else {
            seen_names.contains(&dedup_key)
                || (seen_names.contains(&legacy_dedup_key) && dest.is_file())
                || (seen_names.contains(&lower_fname) && dest.is_file())
        };

        if exists_by_key {
            skipped_existing += 1;
            let backfill_dest = existing_match_dest.unwrap_or_else(|| dest.clone());
            if backfill_dest.is_file() && !is_vid {
                let (li, ci) = backfill_pulled_extras(&client, base_url, token, item, &backfill_dest).await;
                lyrics_downloaded += li;
                covers_imported += ci;
            }
            continue;
        }

        let require_free_lrc = !is_vid;
        if !lan_dest_is_free(&dest, require_free_lrc) {
            let (unique_name, unique_dest) =
                find_unique_lan_dest(&target_folder, &safe_name, &item.artist, ext, require_free_lrc);
            final_filename = unique_name;
            dest = unique_dest;
        }

        let dl_rel = if is_safe_lan_rel_path(&item.download_path) {
            item.download_path.clone()
        } else {
            format!("/api/track/{}", item.index)
        };
        let dl_url = format!("{base_url}{dl_rel}?token={}", urlencoding::encode(token));
        let resp = stream_client
            .get(&dl_url)
            .send()
            .await
            .map_err(|e| format!("Ошибка загрузки трека {}: {e}", item.title))?;
        if !resp.status().is_success() {
            let status = resp.status();
            if status.as_u16() == 401 || status.as_u16() == 403 {
                return Err("Телефон отклонил подключение (неверный PIN или доступ запрещён).".into());
            }
            return Err(format!(
                "Телефон вернул HTTP {status} при загрузке «{}».",
                item.title
            ));
        }
        let part = target_folder.join(format!(".{final_filename}.{}.part", uuid::Uuid::new_v4()));
        let mut out_file = tokio::fs::File::create(&part)
            .await
            .map_err(|e| format!("Не удалось создать файл {}: {e}", part.display()))?;
        let mut stream = resp.bytes_stream();
        let copy_res: Result<(), String> = async {
            while let Some(chunk_step) = tokio::time::timeout(
                std::time::Duration::from_secs(30),
                stream.next(),
            )
            .await
            .map_err(|_| format!("Таймаут загрузки трека {}", item.title))?
            {
                let chunk = chunk_step
                    .map_err(|e| format!("Ошибка чтения потока трека {}: {e}", item.title))?;
                tokio::io::AsyncWriteExt::write_all(&mut out_file, &chunk)
                    .await
                    .map_err(|e| format!("Ошибка записи трека {}: {e}", item.title))?;
            }
            tokio::io::AsyncWriteExt::flush(&mut out_file)
                .await
                .map_err(|e| format!("Ошибка сброса файла трека {}: {e}", item.title))
        }
        .await;
        drop(out_file);
        if let Err(err_msg) = copy_res {
            let _ = tokio::fs::remove_file(&part).await;
            return Err(err_msg);
        }
        let part_publish = part.clone();
        let target_folder_publish = target_folder.clone();
        let safe_name_publish = safe_name.clone();
        let artist_publish = item.artist.clone();
        let ext_publish = ext.to_string();
        let final_name_publish = final_filename.clone();
        let dest_publish = dest.clone();
        let require_free_lrc_publish = !is_vid;
        let (published_name, published_dest) = tokio::task::spawn_blocking(move || {
            publish_lan_part_safely(
                &part_publish,
                &target_folder_publish,
                &safe_name_publish,
                &artist_publish,
                &ext_publish,
                &final_name_publish,
                &dest_publish,
                require_free_lrc_publish,
            )
        })
        .await
        .map_err(|e| format!("Ошибка публикации файла: {e}"))??;
        final_filename = published_name;
        dest = published_dest;

        seen_names.insert(final_filename.to_ascii_lowercase());
        seen_names.insert(dedup_key);
        if is_vid {
            downloaded_videos += 1;
        } else {
            downloaded_tracks += 1;
        }
        imported_paths.push(dest.to_string_lossy().to_string());

        if !is_vid {
            let (li, ci) = backfill_pulled_extras(&client, base_url, token, item, &dest).await;
            lyrics_downloaded += li;
            covers_imported += ci;
        }
    }

    Ok(PhonePullResult {
        host_name: manifest.host_name.clone(),
        total_remote_tracks: manifest.tracks.len(),
        downloaded_tracks,
        downloaded_videos,
        skipped_existing,
        lyrics_downloaded,
        covers_imported,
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
            ..Default::default()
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
        let cov = src_dir.join("Phone Track.jpg");
        std::fs::write(&mp3, b"PHONE_MP3_DATA_999").unwrap();
        std::fs::write(&lrc, b"[00:02.50]Phone lyric\n").unwrap();
        let fake_jpg: Vec<u8> = std::iter::repeat_n(0xFFu8, 300).collect();
        std::fs::write(&cov, &fake_jpg).unwrap();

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
            ..Default::default()
        };

        let mgr = LanSyncManager::new();
        let snap = mgr.start(&[track], &[], &[], ProfileBackup::default()).await.unwrap();
        let url_input = format!("ytdl-sync://127.0.0.1:{}?token={}", snap.port, snap.token);
        let (base_url, token, manifest) = fetch_phone_lan_manifest(&url_input, None).await.unwrap();
        assert_eq!(manifest.tracks.len(), 1);
        assert!(manifest.tracks[0].has_cover);

        let existing = HashSet::new();
        let pull = pull_tracks_from_phone_lan(&base_url, &token, &manifest, &dst_dir, true, &existing)
            .await
            .unwrap();
        assert_eq!(pull.downloaded_tracks, 1);
        assert_eq!(pull.lyrics_downloaded, 1);
        assert_eq!(pull.covers_imported, 1);
        let expected_mp3 = dst_dir.join("Mobile Artist").join("On The Go").join("Phone Track.mp3");
        let expected_lrc = dst_dir.join("Mobile Artist").join("On The Go").join("Phone Track.lrc");
        let expected_cov = dst_dir.join("Mobile Artist").join("On The Go").join("Phone Track.jpg");
        assert_eq!(std::fs::read(&expected_mp3).unwrap(), b"PHONE_MP3_DATA_999");
        assert_eq!(std::fs::read_to_string(&expected_lrc).unwrap(), "[00:02.50]Phone lyric\n");
        assert_eq!(std::fs::read(&expected_cov).unwrap().len(), 300);

        // A different format now owns the original stem. Repeat sync must find (2).
        let numbered = expected_mp3.with_file_name("Phone Track (2).mp3");
        std::fs::rename(&expected_mp3, &numbered).unwrap();
        std::fs::write(expected_mp3.with_extension("flac"), b"foreign").unwrap();
        let repeated = pull_tracks_from_phone_lan(&base_url, &token, &manifest, &dst_dir, true, &existing)
            .await.unwrap();
        assert_eq!(repeated.downloaded_tracks, 0);
        assert_eq!(repeated.skipped_existing, 1);
        assert!(!expected_mp3.with_file_name("Phone Track (3).mp3").exists());

        mgr.stop();
        let _ = std::fs::remove_dir_all(&src_dir);
        let _ = std::fs::remove_dir_all(&dst_dir);
    }

    #[test]
    fn lan_sync_deserializes_android_string_track_number_and_strips_crlf() {
        let android_item = r#"{
            "index": 0,
            "id": "tr_1",
            "filename": "song.mp3",
            "title": "Song",
            "artist": "Artist",
            "album": "",
            "format": "MP3",
            "duration_seconds": 120,
            "size_bytes": 1000,
            "has_lrc": false,
            "has_cover": false,
            "download_path": "/api/track/0",
            "lrc_path": null,
            "cover_path": null,
            "genre": "Electronic",
            "year": "2026",
            "track_number": "",
            "is_video": false
        }"#;
        let item: LanTrackManifestItem = serde_json::from_str(android_item).unwrap();
        assert_eq!(item.track_number, None);

        let with_num = android_item.replace("\"track_number\": \"\"", "\"track_number\": \"3/12\"");
        let item2: LanTrackManifestItem = serde_json::from_str(&with_num).unwrap();
        assert_eq!(item2.track_number, Some(3));

        assert_eq!(sanitize_content_disposition_name("bad\r\nX-Injected: 1\"/file.mp3"), "bad__X-Injected: 1__file.mp3");
        assert!(!is_safe_lan_rel_path("@evil.example/cover"));
        assert!(!is_safe_lan_rel_path("//evil.example/cover"));
        assert!(!is_safe_lan_rel_path("/api/cover/0?token=leak"));
        assert!(is_safe_lan_rel_path("/api/cover/0"));
        assert_eq!(allowlisted_media_ext("exe"), "mp3");
        assert_eq!(allowlisted_media_ext("FLAC"), "flac");
    }

    #[tokio::test]
    async fn lan_pull_rejects_malicious_cover_path_and_unsafe_extension() {
        let dst_dir = std::env::temp_dir().join(format!("ytdl_lansec_{}", uuid::Uuid::new_v4()));
        let src_dir = std::env::temp_dir().join(format!("ytdl_lansrc_sec_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dst_dir).unwrap();
        std::fs::create_dir_all(&src_dir).unwrap();
        let src_mp3 = src_dir.join("Track.mp3");
        std::fs::write(&src_mp3, b"AUDIO_BYTES").unwrap();

        let track = MediaLibraryTrack {
            id: "s1".into(),
            path: src_mp3.to_string_lossy().to_string(),
            filename: "Track.mp3".into(),
            title: "Track".into(),
            artist: "Art".into(),
            album: "".into(),
            format: "MP3".into(),
            duration_seconds: 10,
            duration_label: "0:10".into(),
            size_bytes: 11,
            modified_epoch: 1,
            stream_url: String::new(),
            cover_url: None,
            is_video: false,
            subtitle_paths: vec![],
            has_lrc: false,
            lrc_path: None,
            ..Default::default()
        };
        let mgr = LanSyncManager::new();
        let snap = mgr.start(&[track], &[], &[], ProfileBackup::default()).await.unwrap();
        let (_, token, mut manifest) = fetch_phone_lan_manifest(
            &format!("http://127.0.0.1:{}", snap.port),
            Some(&snap.token),
        )
        .await
        .unwrap();
        manifest.tracks[0].filename = "../../payload.exe".into();
        manifest.tracks[0].cover_path = Some("@127.0.0.1:9/steal".into());
        manifest.tracks[0].download_path = "@127.0.0.1:9/steal".into();

        let existing = HashSet::new();
        let pull = pull_tracks_from_phone_lan(
            &format!("http://127.0.0.1:{}", snap.port),
            &token,
            &manifest,
            &dst_dir,
            false,
            &existing,
        )
        .await
        .unwrap();
        assert_eq!(pull.downloaded_tracks, 1);
        assert!(dst_dir.join("payload.mp3").is_file());
        assert!(!dst_dir.parent().unwrap().join("payload.exe").exists());
        mgr.stop();
        let _ = std::fs::remove_dir_all(&dst_dir);
        let _ = std::fs::remove_dir_all(&src_dir);
    }

    #[tokio::test]
    async fn lan_sync_selective_pull_bearer_range_and_existing_backfill() {
        let parsed = parse_lan_sync_target("192.168.1.44:8765?token=111111", Some("654321")).unwrap();
        assert_eq!(parsed, ("http://192.168.1.44:8765".into(), "654321".into()));
        assert!(parse_lan_sync_target("192.168.1.44:8765", None).is_err());

        let src_dir = std::env::temp_dir().join(format!("ytdl_lansel_src_{}", uuid::Uuid::new_v4()));
        let dst_dir = std::env::temp_dir().join(format!("ytdl_lansel_dst_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&src_dir).unwrap();
        std::fs::create_dir_all(&dst_dir).unwrap();

        let mp3_a = src_dir.join("Track A.mp3");
        let lrc_a = src_dir.join("Track A.lrc");
        let cov_a = src_dir.join("Track A.jpg");
        let mp3_b = src_dir.join("Track B.mp3");
        std::fs::write(&mp3_a, b"TRACK_A_BYTES_12345").unwrap();
        std::fs::write(&lrc_a, b"[00:03.00]Track A lyric\n").unwrap();
        std::fs::write(&cov_a, vec![0xFFu8; 320]).unwrap();
        std::fs::write(&mp3_b, b"TRACK_B_BYTES_67890").unwrap();

        let t_a = MediaLibraryTrack {
            id: "a".into(),
            path: mp3_a.to_string_lossy().to_string(),
            filename: "Track A.mp3".into(),
            title: "Track A".into(),
            format: "MP3".into(),
            size_bytes: 19,
            has_lrc: true,
            lrc_path: Some(lrc_a.to_string_lossy().to_string()),
            ..Default::default()
        };
        let t_b = MediaLibraryTrack {
            id: "b".into(),
            path: mp3_b.to_string_lossy().to_string(),
            filename: "Track B.mp3".into(),
            title: "Track B".into(),
            format: "MP3".into(),
            size_bytes: 19,
            ..Default::default()
        };

        let mgr = LanSyncManager::new();
        let snap = mgr.start(&[t_a, t_b], &[], &[], ProfileBackup::default()).await.unwrap();
        let client = reqwest::Client::new();

        let ping = client
            .get(format!("http://127.0.0.1:{}/api/ping", snap.port))
            .header("Authorization", format!("Bearer {}", snap.token))
            .send()
            .await
            .unwrap();
        assert_eq!(ping.status().as_u16(), 200);
        let ping_json: serde_json::Value = ping.json().await.unwrap();
        assert_eq!(ping_json["track_count"].as_u64(), Some(2));

        let range_resp = client
            .get(format!("http://127.0.0.1:{}/api/track/0", snap.port))
            .header("Authorization", format!("Bearer {}", snap.token))
            .header("Range", "bytes=0-4")
            .send()
            .await
            .unwrap();
        assert_eq!(range_resp.status().as_u16(), 206);
        assert_eq!(&range_resp.bytes().await.unwrap()[..], b"TRACK");

        let cov_resp = client
            .get(format!("http://127.0.0.1:{}/api/cover/0?token={}", snap.port, snap.token))
            .send()
            .await
            .unwrap();
        assert_eq!(cov_resp.status().as_u16(), 200);
        assert_eq!(cov_resp.bytes().await.unwrap().len(), 320);

        let head_resp = client
            .head(format!("http://127.0.0.1:{}/api/track/0", snap.port))
            .header("Authorization", format!("Bearer {}", snap.token))
            .send()
            .await
            .unwrap();
        assert_eq!(head_resp.status().as_u16(), 200);
        assert_eq!(head_resp.bytes().await.unwrap().len(), 0);

        let base = format!("http://127.0.0.1:{}", snap.port);
        let manifest = fetch_phone_lan_manifest(&base, Some(&snap.token)).await.unwrap().2;

        // Selective pull of index 1 only ("Track B.mp3")
        let sel_b = HashSet::from([1usize]);
        let pull_b = pull_tracks_from_phone_lan_selective(
            &base,
            &snap.token,
            &manifest,
            &dst_dir,
            &dst_dir,
            false,
            &HashSet::new(),
            &HashSet::new(),
            Some(&sel_b),
        )
        .await
        .unwrap();
        assert_eq!(pull_b.downloaded_tracks, 1);
        assert!(dst_dir.join("Track B.mp3").is_file());
        assert!(!dst_dir.join("Track A.mp3").exists());

        // Pre-populate Track A audio locally without cover/LRC, then backfill on sync
        std::fs::write(dst_dir.join("Track A.mp3"), b"TRACK_A_BYTES_12345").unwrap();
        let sel_a = HashSet::from([0usize]);
        let existing_names = HashSet::from(["Track A.mp3".to_string()]);
        let pull_a = pull_tracks_from_phone_lan_selective(
            &base,
            &snap.token,
            &manifest,
            &dst_dir,
            &dst_dir,
            false,
            &existing_names,
            &HashSet::new(),
            Some(&sel_a),
        )
        .await
        .unwrap();
        assert_eq!(pull_a.downloaded_tracks, 0);
        assert_eq!(pull_a.skipped_existing, 1);
        assert_eq!(pull_a.lyrics_downloaded, 1);
        assert_eq!(pull_a.covers_imported, 1);
        assert!(dst_dir.join("Track A.lrc").is_file());
        assert!(dst_dir.join("Track A.jpg").is_file());

        mgr.stop();
        let _ = std::fs::remove_dir_all(&dst_dir);
        let _ = std::fs::remove_dir_all(&src_dir);
    }

    #[test]
    fn authority_has_explicit_port_detects_standard_and_custom_ports() {
        assert!(authority_has_explicit_port("http://192.168.1.10:80/api/ping"));
        assert!(authority_has_explicit_port("https://peer.local:443/api/ping"));
        assert!(authority_has_explicit_port("http://[::1]:8080/api"));
        assert!(!authority_has_explicit_port("http://[::1]/api"));
        assert!(!authority_has_explicit_port("http://192.168.1.10/api/ping"));
    }

    #[test]
    fn manifest_serializes_track_number_as_string() {
        let item = LanTrackManifestItem {
            index: 0,
            id: "t1".into(),
            filename: "Song.mp3".into(),
            title: "Song".into(),
            artist: "Artist".into(),
            album: "Album".into(),
            format: "MP3".into(),
            duration_seconds: 120,
            size_bytes: 1000,
            has_lrc: false,
            has_cover: false,
            download_path: "/api/track/0".into(),
            lrc_path: None,
            cover_path: None,
            genre: String::new(),
            year: String::new(),
            track_number: Some(3),
            is_video: false,
        };
        let v = serde_json::to_value(&item).unwrap();
        assert_eq!(v["track_number"], serde_json::json!("3"));
    }

    #[tokio::test]
    async fn phone_pull_dedups_prefixed_artist_filename_and_cyrillic() {
        let src_dir = std::env::temp_dir().join(format!("ytdl_landup_src_{}", uuid::Uuid::new_v4()));
        let dst_dir = std::env::temp_dir().join(format!("ytdl_landup_dst_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&src_dir).unwrap();
        std::fs::create_dir_all(&dst_dir).unwrap();
        let mp3 = src_dir.join("Интро.mp3");
        std::fs::write(&mp3, b"CYRILLIC_MP3_BYTES_123456").unwrap();

        let track = MediaLibraryTrack {
            id: "cyr_1".into(),
            path: mp3.to_string_lossy().to_string(),
            filename: "Интро.mp3".into(),
            title: "Интро".into(),
            artist: "Артист".into(),
            album: "Альбом".into(),
            format: "MP3".into(),
            duration_seconds: 60,
            duration_label: "1:00".into(),
            size_bytes: 25,
            modified_epoch: 100,
            stream_url: String::new(),
            cover_url: None,
            is_video: false,
            subtitle_paths: vec![],
            has_lrc: false,
            lrc_path: None,
            ..Default::default()
        };

        let mgr = LanSyncManager::new();
        let snap = mgr.start(&[track], &[], &[], ProfileBackup::default()).await.unwrap();
        let base = format!("http://127.0.0.1:{}", snap.port);
        let (_, _, manifest) = fetch_phone_lan_manifest(&base, Some(&snap.token)).await.unwrap();

        let existing: HashSet<String> = HashSet::new();
        let first = pull_tracks_from_phone_lan_selective(
            &base,
            &snap.token,
            &manifest,
            &dst_dir,
            &dst_dir,
            false,
            &existing,
            &HashSet::new(),
            None,
        )
        .await
        .unwrap();
        assert_eq!(first.downloaded_tracks, 1);

        let second = pull_tracks_from_phone_lan_selective(
            &base,
            &snap.token,
            &manifest,
            &dst_dir,
            &dst_dir,
            false,
            &existing,
            &HashSet::new(),
            None,
        )
        .await
        .unwrap();
        assert_eq!(second.downloaded_tracks, 0, "repeat pull must skip identical artist-prefixed Cyrillic file");
        assert_eq!(second.skipped_existing, 1);

        mgr.stop();
        let _ = std::fs::remove_dir_all(&dst_dir);
        let _ = std::fs::remove_dir_all(&src_dir);
    }

    #[tokio::test]
    async fn phone_pull_uses_separate_file_when_seen_names_hits_mismatched_version() {
        // Minimal valid PCM WAV builder so lofty parses real duration_seconds without external tools.
        fn make_wav(duration_secs: u32) -> Vec<u8> {
            let sample_rate: u32 = 8_000;
            let channels: u16 = 1;
            let bits_per_sample: u16 = 8;
            let byte_rate: u32 = sample_rate * channels as u32 * (bits_per_sample as u32 / 8);
            let data_len: u32 = sample_rate * duration_secs;
            let mut out = Vec::with_capacity(44 + data_len as usize);
            out.extend_from_slice(b"RIFF");
            out.extend_from_slice(&(36 + data_len).to_le_bytes());
            out.extend_from_slice(b"WAVE");
            out.extend_from_slice(b"fmt ");
            out.extend_from_slice(&16u32.to_le_bytes());
            out.extend_from_slice(&1u16.to_le_bytes());
            out.extend_from_slice(&channels.to_le_bytes());
            out.extend_from_slice(&sample_rate.to_le_bytes());
            out.extend_from_slice(&byte_rate.to_le_bytes());
            out.extend_from_slice(&1u16.to_le_bytes());
            out.extend_from_slice(&bits_per_sample.to_le_bytes());
            out.extend_from_slice(b"data");
            out.extend_from_slice(&data_len.to_le_bytes());
            out.resize(44 + data_len as usize, 128);
            out
        }

        // First verify the real metadata check rejects a duration mismatch (20s local vs 60s remote).
        // "wav" is allowlisted in allowlisted_media_ext so lofty parses real PCM duration_seconds natively.
        let src_dir = std::env::temp_dir().join(format!("ytdl_lanver_src_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&src_dir).unwrap();
        let phone_wav_bytes = make_wav(60); // 480 KB, 60s real parsed WAV duration
        let phone_wav = src_dir.join("Versioned.wav");
        let phone_lrc = src_dir.join("Versioned.lrc");
        std::fs::write(&phone_wav, &phone_wav_bytes).unwrap();
        std::fs::write(&phone_lrc, b"[00:01.00]NEW VERSION LRC\n").unwrap();
        let local_wav_bytes = make_wav(20); // 160 KB, 20s real parsed WAV duration

        let track = MediaLibraryTrack {
            id: "ver_2".into(),
            path: phone_wav.to_string_lossy().to_string(),
            filename: "Versioned.wav".into(),
            title: "Versioned".into(),
            artist: "Same Artist".into(),
            album: "Deluxe".into(),
            format: "WAV".into(),
            duration_seconds: 60,
            duration_label: "1:00".into(),
            size_bytes: phone_wav_bytes.len() as u64,
            modified_epoch: 200,
            stream_url: String::new(),
            cover_url: None,
            is_video: false,
            subtitle_paths: vec![],
            has_lrc: true,
            lrc_path: Some(phone_lrc.to_string_lossy().to_string()),
            ..Default::default()
        };

        let mgr = LanSyncManager::new();
        let snap = mgr.start(&[track], &[], &[], ProfileBackup::default()).await.unwrap();
        let base = format!("http://127.0.0.1:{}", snap.port);
        let (_, _, manifest) = fetch_phone_lan_manifest(&base, Some(&snap.token)).await.unwrap();

        for smart_folders in [false, true] {
            let dst_dir = std::env::temp_dir().join(format!(
                "ytdl_lanver_dst_{}_{}",
                smart_folders,
                uuid::Uuid::new_v4()
            ));
            let target_dir = if smart_folders {
                smart_music_target_dir(&dst_dir, "Same Artist", "Deluxe")
            } else {
                dst_dir.clone()
            };
            std::fs::create_dir_all(&target_dir).unwrap();
            std::fs::write(target_dir.join("Versioned.wav"), &local_wav_bytes).unwrap();
            std::fs::write(target_dir.join("Versioned.lrc"), b"[00:01.00]ORIGINAL LRC\n").unwrap();

            // Pre-check that lofty sees the duration mismatch (60s remote vs 20s local).
            assert!(
                !existing_file_matches_manifest_item(&target_dir.join("Versioned.wav"), &manifest.tracks[0]),
                "duration mismatch (20s vs 60s) must fail existing_file_matches_manifest_item (smart_folders={smart_folders})"
            );

            // Populate seen_names cache with the mismatched track's bare and artist-keyed names.
            let mut existing: HashSet<String> = HashSet::new();
            existing.insert("versioned.wav".into());
            existing.insert("same artist::versioned.wav".into());

            let res = pull_tracks_from_phone_lan_selective(
                &base,
                &snap.token,
                &manifest,
                &dst_dir,
                &dst_dir,
                smart_folders,
                &existing,
                &HashSet::new(),
                None,
            )
            .await
            .unwrap();

            assert_eq!(
                res.downloaded_tracks, 1,
                "mismatched version must NOT be skipped via seen_names (smart_folders={smart_folders})"
            );
            assert_eq!(res.skipped_existing, 0);
            assert_eq!(
                std::fs::read(target_dir.join("Versioned.wav")).unwrap().len(),
                local_wav_bytes.len()
            );
            assert_eq!(
                std::fs::read_to_string(target_dir.join("Versioned.lrc")).unwrap(),
                "[00:01.00]ORIGINAL LRC\n"
            );
            let new_wav = std::fs::read_dir(&target_dir)
                .unwrap()
                .filter_map(Result::ok)
                .map(|e| e.path())
                .find(|p| {
                    p.extension().and_then(|e| e.to_str()) == Some("wav")
                        && p.file_name().and_then(|s| s.to_str()) != Some("Versioned.wav")
                })
                .expect("new version must be saved under a distinct filename");
            assert_eq!(std::fs::read(&new_wav).unwrap().len(), phone_wav_bytes.len());
            let new_lrc = new_wav.with_extension("lrc");
            assert_eq!(
                std::fs::read_to_string(&new_lrc).unwrap(),
                "[00:01.00]NEW VERSION LRC\n"
            );
            let _ = std::fs::remove_dir_all(&dst_dir);
        }

        mgr.stop();
        let _ = std::fs::remove_dir_all(&src_dir);
    }

    #[test]
    fn existing_file_rejects_zero_byte_and_find_unique_avoids_lrc_collision() {
        let dir = std::env::temp_dir().join(format!("ytdl_lan_w2_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let empty = dir.join("Song.mp3");
        std::fs::write(&empty, b"").unwrap();
        let item = LanTrackManifestItem {
            filename: "Song.mp3".into(),
            size_bytes: 2_000_000,
            ..Default::default()
        };
        assert!(!existing_file_matches_manifest_item(&empty, &item), "0-byte local file must not match real remote track");

        std::fs::write(dir.join("Artist - Track.lrc"), b"[00:01.00]Foreign").unwrap();
        let (name, _path) = find_unique_lan_dest(&dir, "Track", "Artist", "mp3", true);
        assert_ne!(name, "Artist - Track.mp3", "must skip stem with occupied .lrc");
        std::fs::write(dir.join("Intro.flac"), b"music").unwrap();
        assert!(!lan_dest_is_free(&dir.join("Intro.mp3"), true));
        assert!(!lan_dest_is_free(&dir.join("Artist - Track.mp3"), true));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn pull_tracks_dedups_video_by_filename_even_when_artist_differs_from_subfolder() {
        let dir = std::env::temp_dir().join(format!("ytdl_lan_vid_dedup_{}", uuid::Uuid::new_v4()));
        let m_dir = dir.join("music");
        let v_dir = dir.join("video");
        std::fs::create_dir_all(&m_dir).unwrap();
        std::fs::create_dir_all(&v_dir).unwrap();

        let manifest = LanSyncManifest {
            app: "YT Downloader".into(),
            version: "0.7.6".into(),
            host_name: "Phone".into(),
            tracks: vec![LanTrackManifestItem {
                index: 0,
                id: "v0".into(),
                filename: "HolidayClip.mp4".into(),
                title: "HolidayClip".into(),
                artist: "PhoneChannel".into(),
                format: "MP4".into(),
                is_video: true,
                download_path: "/api/track/0".into(),
                ..Default::default()
            }],
            playlists: vec![],
            favorite_filenames: vec![],
            profile: ProfileBackup::default(),
        };
        let existing_vids: HashSet<String> = ["holidayclip.mp4".to_string()].into_iter().collect();
        let pull = pull_tracks_from_phone_lan_selective(
            "http://127.0.0.1:1",
            "000000",
            &manifest,
            &m_dir,
            &v_dir,
            false,
            &HashSet::new(),
            &existing_vids,
            None,
        )
        .await
        .expect("deduped video should not hit network");
        assert_eq!(pull.skipped_existing, 1);
        assert_eq!(pull.downloaded_videos, 0);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn lan_publish_fallback_without_hardlinks_preserves_file_and_never_overwrites() {
        let dir = tempfile::tempdir().unwrap();
        let part1 = dir.path().join(".song.1.part");
        let existing = dir.path().join("song.mp3");
        std::fs::write(&part1, b"COMPLETE_PAYLOAD_1").unwrap();

        // Hardlink unsupported -> fallback publishes cleanly and removes .part.
        let (name1, dest1) = publish_lan_part_with_linker(
            &part1,
            dir.path(),
            "song",
            "",
            "mp3",
            "song.mp3",
            &existing,
            true,
            |_s, _d| Err(std::io::Error::new(std::io::ErrorKind::Unsupported, "no hardlinks")),
            |_s, _d| Err(std::io::Error::new(std::io::ErrorKind::Unsupported, "force create_new")),
        )
        .expect("create_new fallback must publish downloaded file");
        assert_eq!(name1, "song.mp3");
        assert_eq!(std::fs::read(&dest1).unwrap(), b"COMPLETE_PAYLOAD_1");
        assert!(!part1.exists());

        // Concurrent collision on dest -> MUST NOT overwrite existing, publishes to song (2).mp3.
        let part2 = dir.path().join(".song.2.part");
        std::fs::write(&part2, b"COMPLETE_PAYLOAD_2").unwrap();
        let mut first_race = true;
        let (name2, dest2) = publish_lan_part_with_linker(
            &part2,
            dir.path(),
            "song",
            "",
            "mp3",
            "song.mp3",
            &existing,
            true,
            |_s, _d| {
                if first_race {
                    first_race = false;
                    Err(std::io::Error::new(std::io::ErrorKind::AlreadyExists, "race"))
                } else {
                    Err(std::io::Error::new(std::io::ErrorKind::Unsupported, "no hardlinks"))
                }
            },
            move_file_no_overwrite,
        )
        .expect("collision must pick unique name without losing part");
        assert_eq!(name2, "song (2).mp3");
        assert_eq!(std::fs::read(&existing).unwrap(), b"COMPLETE_PAYLOAD_1");
        assert_eq!(std::fs::read(&dest2).unwrap(), b"COMPLETE_PAYLOAD_2");
        assert!(!part2.exists());
    }

    #[tokio::test]
    async fn lan_pull_deduplicates_numbered_variant_after_original_conflict_disappears() {
        let src_dir = tempfile::tempdir().unwrap();
        let dst_dir = tempfile::tempdir().unwrap();
        let wav = src_dir.path().join("Intro.wav");
        let mut bytes = Vec::with_capacity(44 + 8000 * 5);
        bytes.extend_from_slice(b"RIFF");
        bytes.extend_from_slice(&(36u32 + 8000 * 5).to_le_bytes());
        bytes.extend_from_slice(b"WAVEfmt ");
        bytes.extend_from_slice(&16u32.to_le_bytes());
        bytes.extend_from_slice(&1u16.to_le_bytes());
        bytes.extend_from_slice(&1u16.to_le_bytes());
        bytes.extend_from_slice(&8000u32.to_le_bytes());
        bytes.extend_from_slice(&8000u32.to_le_bytes());
        bytes.extend_from_slice(&1u16.to_le_bytes());
        bytes.extend_from_slice(&8u16.to_le_bytes());
        bytes.extend_from_slice(b"data");
        bytes.extend_from_slice(&(8000u32 * 5).to_le_bytes());
        bytes.resize(44 + 8000 * 5, 128);
        std::fs::write(&wav, &bytes).unwrap();

        // Only the numbered copy exists; the original conflicting Intro.wav disappeared.
        let numbered = dst_dir.path().join("Intro (2).wav");
        std::fs::write(&numbered, &bytes).unwrap();

        let track = MediaLibraryTrack {
            id: "intro_num".into(),
            path: wav.to_string_lossy().to_string(),
            filename: "Intro.wav".into(),
            title: "Intro".into(),
            artist: "Band".into(),
            album: String::new(),
            format: "WAV".into(),
            duration_seconds: 5,
            size_bytes: bytes.len() as u64,
            ..Default::default()
        };
        let mgr = LanSyncManager::new();
        let snap = mgr.start(&[track], &[], &[], ProfileBackup::default()).await.unwrap();
        let base_url = format!("http://127.0.0.1:{}", snap.port);
        let (_, _, manifest) = fetch_phone_lan_manifest(&base_url, Some(&snap.token)).await.unwrap();
        let res = pull_tracks_from_phone_lan_selective(
            &base_url,
            &snap.token,
            &manifest,
            dst_dir.path(),
            dst_dir.path(),
            false,
            &HashSet::new(),
            &HashSet::new(),
            None,
        )
        .await
        .unwrap();
        assert_eq!(res.skipped_existing, 1);
        assert_eq!(res.downloaded_tracks, 0);
        assert!(!dst_dir.path().join("Intro.wav").exists());
        mgr.stop();
    }
}
