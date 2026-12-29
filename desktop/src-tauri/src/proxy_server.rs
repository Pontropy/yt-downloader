use futures_util::StreamExt;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue};
use std::collections::{HashMap, VecDeque};
use std::io::SeekFrom;
use std::path::PathBuf;
use std::sync::{Arc, RwLock};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{Mutex as AsyncMutex, OnceCell};

use crate::presets::{build_streaming_http_client, resolve_effective_proxy};
use crate::runtime_bundle::{configure_hidden_tokio_command, find_ffmpeg_bin};

struct TempDirGuard(PathBuf);

impl Drop for TempDirGuard {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

#[derive(Debug, Default)]
struct BoundedCache<V> {
    map: HashMap<String, V>,
    order: VecDeque<String>,
    cap: usize,
}

impl<V> BoundedCache<V> {
    fn new(cap: usize) -> Self {
        Self {
            map: HashMap::new(),
            order: VecDeque::new(),
            cap,
        }
    }

    fn insert(&mut self, key: String, val: V) {
        if !self.map.contains_key(&key) {
            self.order.push_back(key.clone());
        }
        self.map.insert(key, val);
        while self.map.len() > self.cap {
            if let Some(old) = self.order.pop_front() {
                self.map.remove(&old);
            } else {
                break;
            }
        }
    }

    fn get(&self, key: &str) -> Option<&V> {
        self.map.get(key)
    }
}

#[derive(Debug, Default)]
struct FileRegistry {
    by_token: HashMap<String, PathBuf>,
    by_path: HashMap<PathBuf, String>,
}

#[derive(Debug, Clone)]
pub struct RemoteTarget {
    pub url: String,
    pub headers: HashMap<String, String>,
    pub is_video: bool,
}

#[derive(Debug, Clone)]
pub struct CoverBlob {
    pub mime: String,
    pub bytes: Vec<u8>,
}

#[derive(Clone)]
pub struct LocalMediaServer {
    port: u16,
    remote_map: Arc<RwLock<BoundedCache<RemoteTarget>>>,
    file_registry: Arc<RwLock<FileRegistry>>,
    cover_map: Arc<RwLock<BoundedCache<CoverBlob>>>,
    proxy_getter: Arc<dyn Fn() -> String + Send + Sync>,
    cached_client: Arc<RwLock<Option<(Option<String>, reqwest::Client)>>>,
    hls_cache: Arc<AsyncMutex<HashMap<String, Arc<OnceCell<PathBuf>>>>>,
    hls_order: Arc<AsyncMutex<VecDeque<String>>>,
    hls_dir: Arc<TempDirGuard>,
}

fn sweep_stale_hls_temp_dirs() {
    let cutoff = std::time::SystemTime::now()
        .checked_sub(std::time::Duration::from_secs(24 * 3600));
    let Ok(entries) = std::fs::read_dir(std::env::temp_dir()) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        let name = path.file_name().and_then(|n| n.to_str()).unwrap_or("");
        if !name.starts_with("ytdl_hls_") || !path.is_dir() {
            continue;
        }
        let is_stale = path
            .metadata()
            .and_then(|m| m.modified())
            .ok()
            .zip(cutoff)
            .map(|(mtime, cut)| mtime < cut)
            .unwrap_or(false);
        if is_stale {
            let _ = std::fs::remove_dir_all(&path);
        }
    }
}

impl LocalMediaServer {
    pub async fn start<F>(proxy_getter: F) -> Result<Self, String>
    where
        F: Fn() -> String + Send + Sync + 'static,
    {
        sweep_stale_hls_temp_dirs();
        let listener = TcpListener::bind("127.0.0.1:0")
            .await
            .map_err(|e| format!("Failed binding local media server: {e}"))?;
        let port = listener
            .local_addr()
            .map_err(|e| format!("Failed reading local port: {e}"))?
            .port();
        let hls_root = std::env::temp_dir().join(format!("ytdl_hls_{}", uuid::Uuid::new_v4().simple()));

        let srv = Self {
            port,
            remote_map: Arc::new(RwLock::new(BoundedCache::new(256))),
            file_registry: Arc::new(RwLock::new(FileRegistry::default())),
            cover_map: Arc::new(RwLock::new(BoundedCache::new(2000))),
            proxy_getter: Arc::new(proxy_getter),
            cached_client: Arc::new(RwLock::new(None)),
            hls_cache: Arc::new(AsyncMutex::new(HashMap::new())),
            hls_order: Arc::new(AsyncMutex::new(VecDeque::new())),
            hls_dir: Arc::new(TempDirGuard(hls_root)),
        };

        let loop_srv = srv.clone();
        tokio::spawn(async move {
            loop {
                if let Ok((stream, _)) = listener.accept().await {
                    let s = loop_srv.clone();
                    tokio::spawn(async move {
                        let _ = handle_connection(s, stream).await;
                    });
                }
            }
        });

        Ok(srv)
    }

    pub fn base_url(&self) -> String {
        format!("http://127.0.0.1:{}", self.port)
    }

    pub fn register_remote(&self, url: String, headers: HashMap<String, String>) -> String {
        self.register_remote_media(url, headers, false)
    }

    pub fn register_remote_media(
        &self,
        url: String,
        headers: HashMap<String, String>,
        is_video: bool,
    ) -> String {
        let token = uuid::Uuid::new_v4().simple().to_string();
        if let Ok(mut map) = self.remote_map.write() {
            map.insert(
                token.clone(),
                RemoteTarget {
                    url,
                    headers,
                    is_video,
                },
            );
        }
        format!("{}/stream/{token}", self.base_url())
    }

    pub fn cleanup_hls_dir(&self) {
        let _ = std::fs::remove_dir_all(&self.hls_dir.0);
    }

    pub fn register_file_with_hint(&self, path: PathBuf, hint_filename: &str) -> String {
        let base = self.register_file(path);
        let encoded = urlencoding::encode(hint_filename);
        format!("{base}?name={encoded}")
    }

    pub fn register_file(&self, path: PathBuf) -> String {
        if let Ok(mut reg) = self.file_registry.write() {
            if let Some(existing) = reg.by_path.get(&path) {
                return format!("{}/file/{existing}", self.base_url());
            }
            let token = uuid::Uuid::new_v4().simple().to_string();
            reg.by_token.insert(token.clone(), path.clone());
            reg.by_path.insert(path, token.clone());
            return format!("{}/file/{token}", self.base_url());
        }
        let token = uuid::Uuid::new_v4().simple().to_string();
        format!("{}/file/{token}", self.base_url())
    }

    pub fn remove_path(&self, path: &std::path::Path) {
        if let Ok(mut reg) = self.file_registry.write() {
            if let Some(tok) = reg.by_path.remove(path) {
                reg.by_token.remove(&tok);
            }
        }
    }

    pub fn retain_paths(&self, keep: &std::collections::HashSet<PathBuf>) {
        if let Ok(mut reg) = self.file_registry.write() {
            let mut stale_tokens = Vec::new();
            reg.by_path.retain(|path, tok| {
                let is_live_sub = path
                    .extension()
                    .and_then(|e| e.to_str())
                    .map(|e| e.eq_ignore_ascii_case("srt") || e.eq_ignore_ascii_case("vtt"))
                    .unwrap_or(false)
                    && path.is_file();
                let keep_entry = keep.contains(path) || is_live_sub;
                if !keep_entry {
                    stale_tokens.push(tok.clone());
                }
                keep_entry
            });
            for tok in stale_tokens {
                reg.by_token.remove(&tok);
            }
        }
    }

    pub fn register_cover(&self, key_hint: &str, mime: String, bytes: Vec<u8>) -> String {
        let safe_id = format!(
            "{:x}",
            key_hint
                .bytes()
                .fold(0xcbf29ce484222325u64, |acc, b| (acc ^ (b as u64)).wrapping_mul(0x100000001b3))
        );
        if let Ok(mut map) = self.cover_map.write() {
            map.insert(safe_id.clone(), CoverBlob { mime, bytes });
        }
        format!("{}/cover/{safe_id}", self.base_url())
    }
}

fn mime_for_path(path: &std::path::Path) -> &'static str {
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    match ext.as_str() {
        "mp4" => "video/mp4",
        "mkv" => "video/x-matroska",
        "webm" => "video/webm",
        "mp3" => "audio/mpeg",
        "flac" => "audio/flac",
        "m4a" => "audio/mp4",
        "opus" | "ogg" => "audio/ogg",
        "wav" => "audio/wav",
        "ts" => "video/mp2t",
        "srt" | "lrc" => "text/plain; charset=utf-8",
        "vtt" => "text/vtt; charset=utf-8",
        "jpg" | "jpeg" => "image/jpeg",
        "png" => "image/png",
        "webp" => "image/webp",
        _ => "application/octet-stream",
    }
}

async fn write_head_resp(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    content_len: usize,
) -> Result<(), std::io::Error> {
    let hdr = format!(
        "HTTP/1.1 {status}\r\n\
         Content-Type: {content_type}\r\n\
         Content-Length: {content_len}\r\n\
         Cache-Control: no-store, no-cache\r\n\
         Access-Control-Allow-Origin: *\r\n\
         Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n\
         Access-Control-Allow-Headers: *\r\n\
         Connection: close\r\n\r\n"
    );
    stream.write_all(hdr.as_bytes()).await
}

async fn write_simple_resp(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    body: &[u8],
) -> Result<(), std::io::Error> {
    let hdr = format!(
        "HTTP/1.1 {status}\r\n\
         Content-Type: {content_type}\r\n\
         Content-Length: {}\r\n\
         Cache-Control: no-store, no-cache\r\n\
         Access-Control-Allow-Origin: *\r\n\
         Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n\
         Access-Control-Allow-Headers: *\r\n\
         Connection: close\r\n\r\n",
        body.len()
    );
    stream.write_all(hdr.as_bytes()).await?;
    if !body.is_empty() {
        stream.write_all(body).await?;
    }
    Ok(())
}

async fn read_http_head(stream: &mut TcpStream) -> Result<String, ()> {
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

async fn handle_connection(srv: LocalMediaServer, mut stream: TcpStream) -> Result<(), ()> {
    let req_text = read_http_head(&mut stream).await?;
    let mut lines = req_text.lines();
    let first = lines.next().unwrap_or("");
    let parts: Vec<&str> = first.split_whitespace().collect();
    if parts.len() < 2 {
        return Ok(());
    }
    let method = parts[0];
    let path = parts[1].split('?').next().unwrap_or(parts[1]);

    if method == "OPTIONS" {
        let _ = write_simple_resp(&mut stream, "204 No Content", "text/plain", b"").await;
        return Ok(());
    }
    if method != "GET" && method != "HEAD" {
        let _ = write_simple_resp(&mut stream, "405 Method Not Allowed", "text/plain", b"").await;
        return Ok(());
    }

    let range_hdr = lines
        .find(|l| l.as_bytes().get(..6).is_some_and(|b| b.eq_ignore_ascii_case(b"range:")))
        .and_then(|l| l.split_once(':'))
        .map(|(_, v)| v.trim().to_string());

    if let Some(cover_id) = path.strip_prefix("/cover/") {
        let blob = srv
            .cover_map
            .read()
            .ok()
            .and_then(|m| m.get(cover_id).cloned());
        let Some(c) = blob else {
            let _ = write_simple_resp(&mut stream, "404 Not Found", "text/plain", b"").await;
            return Ok(());
        };
        if method == "HEAD" {
            let _ = write_head_resp(&mut stream, "200 OK", &c.mime, c.bytes.len()).await;
        } else {
            let _ = write_simple_resp(&mut stream, "200 OK", &c.mime, &c.bytes).await;
        }
        return Ok(());
    }

    if let Some(file_tok) = path.strip_prefix("/file/") {
        let fpath = srv
            .file_registry
            .read()
            .ok()
            .and_then(|r| r.by_token.get(file_tok).cloned());
        let Some(p) = fpath else {
            let _ = write_simple_resp(&mut stream, "404 Not Found", "text/plain", b"").await;
            return Ok(());
        };
        return serve_local_file(&mut stream, &p, method, range_hdr.as_deref()).await;
    }

    if let Some(tok) = path.strip_prefix("/stream/") {
        let target = srv.remote_map.read().ok().and_then(|m| m.get(tok).cloned());
        let Some(t) = target else {
            let _ = write_simple_resp(&mut stream, "404 Not Found", "text/plain", b"").await;
            return Ok(());
        };

        let proxy_raw = (srv.proxy_getter)();
        let Ok(client) = get_or_build_client(&srv, &proxy_raw) else {
            let _ = write_simple_resp(&mut stream, "502 Bad Gateway", "text/plain", b"").await;
            return Ok(());
        };
        if t.url.to_ascii_lowercase().contains(".m3u8") {
            match get_or_materialize_hls(&srv, tok, &t, &client).await {
                Ok(local_path) => {
                    return serve_local_file(&mut stream, &local_path, method, range_hdr.as_deref()).await;
                }
                Err(err) => {
                    eprintln!("[HLS PROXY ERR] {err}");
                    let _ = write_simple_resp(&mut stream, "502 Bad Gateway", "text/plain; charset=utf-8", err.as_bytes()).await;
                    return Ok(());
                }
            }
        }

        let hdr_map = build_remote_header_map(&t.headers, range_hdr.as_deref());

        let req_builder = if method == "HEAD" {
            client.head(&t.url)
        } else {
            client.get(&t.url)
        };
        let Ok(Ok(resp)) = tokio::time::timeout(
            std::time::Duration::from_secs(18),
            req_builder.headers(hdr_map).send(),
        )
        .await else {
            let _ = write_simple_resp(&mut stream, "502 Bad Gateway", "text/plain", b"").await;
            return Ok(());
        };

        let code = resp.status().as_u16();
        let reason = resp.status().canonical_reason().unwrap_or("OK");
        let mut out_hdr = format!(
            "HTTP/1.1 {code} {reason}\r\n\
             Access-Control-Allow-Origin: *\r\n\
             Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n\
             Connection: close\r\n"
        );
        for key in ["content-type", "content-length", "content-range", "accept-ranges"] {
            if let Some(val) = resp.headers().get(key).and_then(|v| v.to_str().ok()) {
                out_hdr.push_str(&format!("{key}: {val}\r\n"));
            }
        }
        out_hdr.push_str("\r\n");
        if stream.write_all(out_hdr.as_bytes()).await.is_err() {
            return Ok(());
        }
        if method == "HEAD" {
            return Ok(());
        }
        let mut byte_stream = resp.bytes_stream();
        while let Ok(Some(chunk_res)) = tokio::time::timeout(
            std::time::Duration::from_secs(20),
            byte_stream.next(),
        )
        .await
        {
            let Ok(chunk) = chunk_res else {
                break;
            };
            if stream.write_all(&chunk).await.is_err() {
                break;
            }
        }
        return Ok(());
    }

    let _ = write_simple_resp(&mut stream, "404 Not Found", "text/plain", b"").await;
    Ok(())
}

async fn serve_local_file(
    stream: &mut TcpStream,
    p: &std::path::Path,
    method: &str,
    range_hdr: Option<&str>,
) -> Result<(), ()> {
    let Ok(mut f) = tokio::fs::File::open(p).await else {
        let _ = write_simple_resp(stream, "404 Not Found", "text/plain", b"").await;
        return Ok(());
    };
    let total = f.metadata().await.map(|m| m.len()).unwrap_or(0);
    let mime = mime_for_path(p);
    if total == 0 {
        let _ = write_simple_resp(stream, "200 OK", mime, b"").await;
        return Ok(());
    }
    let (status_line, start, end) = parse_http_range(range_hdr, total);
    let chunk_total = end - start + 1;
    let hdr = if status_line == "206 Partial Content" {
        format!(
            "HTTP/1.1 206 Partial Content\r\n\
             Content-Type: {mime}\r\n\
             Content-Length: {chunk_total}\r\n\
             Content-Range: bytes {start}-{end}/{total}\r\n\
             Accept-Ranges: bytes\r\n\
             Access-Control-Allow-Origin: *\r\n\
             Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n\
             Connection: close\r\n\r\n"
        )
    } else {
        format!(
            "HTTP/1.1 200 OK\r\n\
             Content-Type: {mime}\r\n\
             Content-Length: {total}\r\n\
             Accept-Ranges: bytes\r\n\
             Access-Control-Allow-Origin: *\r\n\
             Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n\
             Connection: close\r\n\r\n"
        )
    };
    if stream.write_all(hdr.as_bytes()).await.is_err() {
        return Ok(());
    }
    if method == "HEAD" {
        return Ok(());
    }
    if f.seek(SeekFrom::Start(start)).await.is_err() {
        return Ok(());
    }
    let mut remaining = chunk_total;
    let mut copy_buf = vec![0u8; 65536];
    while remaining > 0 {
        let to_read = (remaining as usize).min(copy_buf.len());
        let Ok(rn) = f.read(&mut copy_buf[..to_read]).await else {
            break;
        };
        if rn == 0 {
            break;
        }
        if stream.write_all(&copy_buf[..rn]).await.is_err() {
            break;
        }
        remaining -= rn as u64;
    }
    Ok(())
}

fn get_or_build_client(srv: &LocalMediaServer, proxy_raw: &str) -> Result<reqwest::Client, String> {
    let eff_proxy = resolve_effective_proxy(proxy_raw);
    if let Some(c) = srv
        .cached_client
        .read()
        .ok()
        .and_then(|g| g.as_ref().filter(|(p, _)| p == &eff_proxy).map(|(_, c)| c.clone()))
    {
        return Ok(c);
    }
    let c = build_streaming_http_client(proxy_raw)?;
    if let Ok(mut g) = srv.cached_client.write() {
        *g = Some((eff_proxy, c.clone()));
    }
    Ok(c)
}

fn build_remote_header_map(headers: &HashMap<String, String>, range_hdr: Option<&str>) -> HeaderMap {
    let mut hdr_map = HeaderMap::new();
    for (k, v) in headers {
        if matches!(
            k.trim().to_ascii_lowercase().as_str(),
            "host" | "connection" | "range" | "content-length" | "accept-encoding" | "transfer-encoding" | "te" | "keep-alive"
        ) {
            continue;
        }
        if let (Ok(hn), Ok(hv)) = (
            HeaderName::from_bytes(k.as_bytes()),
            HeaderValue::from_str(v),
        ) {
            hdr_map.insert(hn, hv);
        }
    }
    if let Some(r) = range_hdr {
        if let Ok(hv) = HeaderValue::from_str(r) {
            hdr_map.insert(reqwest::header::RANGE, hv);
        }
    }
    hdr_map
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct HlsSegment {
    url: String,
    byte_range: Option<String>,
}

fn is_disallowed_ssrf_ip(ip: std::net::IpAddr) -> bool {
    match ip {
        std::net::IpAddr::V4(v4) => {
            let o = v4.octets();
            v4.is_loopback()
                || v4.is_private()
                || v4.is_link_local()
                || v4.is_unspecified()
                || v4.is_multicast()
                || v4.is_broadcast()
                || o[0] == 0
                || (o[0] == 100 && (64..=127).contains(&o[1]))
        }
        std::net::IpAddr::V6(v6) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                return is_disallowed_ssrf_ip(std::net::IpAddr::V4(v4));
            }
            let seg0 = v6.segments()[0];
            v6.is_loopback()
                || v6.is_unspecified()
                || v6.is_multicast()
                || (seg0 & 0xfe00) == 0xfc00
                || (seg0 & 0xffc0) == 0xfe80
        }
    }
}

fn is_disallowed_ssrf_url(url: &url::Url) -> bool {
    let scheme = url.scheme().to_ascii_lowercase();
    if scheme != "http" && scheme != "https" {
        return true;
    }
    let Some(host) = url.host_str() else {
        return true;
    };
    let host_low = host.trim_matches(['[', ']']).to_ascii_lowercase();
    if host_low.is_empty() || host_low == "localhost" || host_low.ends_with(".localhost") {
        return true;
    }
    if let Ok(ip) = host_low.parse::<std::net::IpAddr>() {
        return is_disallowed_ssrf_ip(ip);
    }
    false
}

async fn validate_public_http_url(raw: &str) -> Result<url::Url, String> {
    let parsed = url::Url::parse(raw).map_err(|e| format!("Некорректный URL HLS: {e}"))?;
    if is_disallowed_ssrf_url(&parsed) {
        return Err("Запрещён локальный или приватный адрес в HLS-плейлисте.".into());
    }
    let host = parsed.host_str().unwrap_or("").trim_matches(['[', ']']);
    if host.parse::<std::net::IpAddr>().is_err() {
        let port = parsed.port_or_known_default().unwrap_or(80);
        if let Ok(addrs) = tokio::net::lookup_host((host, port)).await {
            for sa in addrs {
                if is_disallowed_ssrf_ip(sa.ip()) {
                    return Err("Домен HLS-плейлиста указывает на приватный/локальный IP.".into());
                }
            }
        }
    }
    Ok(parsed)
}

fn headers_for_hls_hop(
    origin_url: &str,
    hop_url: &str,
    base_headers: &HashMap<String, String>,
    range: Option<&str>,
) -> HeaderMap {
    let same_origin = match (url::Url::parse(origin_url), url::Url::parse(hop_url)) {
        (Ok(a), Ok(b)) => {
            a.scheme().eq_ignore_ascii_case(b.scheme())
                && a.host_str().map(str::to_ascii_lowercase) == b.host_str().map(str::to_ascii_lowercase)
                && a.port_or_known_default() == b.port_or_known_default()
        }
        _ => false,
    };
    if same_origin {
        return build_remote_header_map(base_headers, range);
    }
    let safe_headers: HashMap<String, String> = base_headers
        .iter()
        .filter(|(k, _)| {
            !matches!(
                k.to_ascii_lowercase().as_str(),
                "cookie" | "authorization" | "proxy-authorization" | "referer"
            )
        })
        .map(|(k, v)| (k.clone(), v.clone()))
        .collect();
    build_remote_header_map(&safe_headers, range)
}

fn parse_hls_segments(m3u_text: &str, base_url: &str) -> (bool, Vec<HlsSegment>) {
    let parsed_base = url::Url::parse(base_url).ok();
    let resolve = |raw: &str| -> Option<String> {
        let tr = raw.trim();
        if tr.is_empty() {
            return None;
        }
        if let Some(ref base) = parsed_base {
            base.join(tr).ok().map(|u| u.to_string())
        } else {
            Some(tr.to_string())
        }
    };
    let mut has_init_map = false;
    let mut segs = Vec::new();
    let mut pending_range: Option<String> = None;
    let mut last_range_end: u64 = 0;

    for line in m3u_text.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("#EXT-X-MAP:") {
            let map_uri = rest.find("URI=\"").and_then(|pos| {
                let after = &rest[pos + 5..];
                after.find('"').map(|end_q| &after[..end_q])
            });
            let map_range = rest.find("BYTERANGE=\"").and_then(|pos| {
                let after = &rest[pos + 11..];
                after.find('"').map(|end_q| &after[..end_q])
            }).and_then(|br| {
                let (len_s, off_s) = br.split_once('@').unwrap_or((br, "0"));
                let len = len_s.trim().parse::<u64>().ok().filter(|&l| l > 0)?;
                let start = off_s.trim().parse::<u64>().ok()?;
                Some(format!("bytes={start}-{}", start + len - 1))
            });
            if let Some(u) = map_uri.and_then(resolve) {
                segs.push(HlsSegment { url: u, byte_range: map_range });
                has_init_map = true;
            }
            continue;
        }
        if let Some(br_raw) = trimmed.strip_prefix("#EXT-X-BYTERANGE:") {
            let br = br_raw.trim();
            let (len_s, off_opt) = match br.split_once('@') {
                Some((l, o)) => (l.trim(), o.trim().parse::<u64>().ok()),
                None => (br, Some(last_range_end)),
            };
            if let (Ok(len), Some(start)) = (len_s.parse::<u64>(), off_opt) {
                if len > 0 {
                    let end = start + len - 1;
                    pending_range = Some(format!("bytes={start}-{end}"));
                    last_range_end = start + len;
                }
            }
            continue;
        }
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        if let Some(u) = resolve(trimmed) {
            segs.push(HlsSegment {
                url: u,
                byte_range: pending_range.take(),
            });
        } else {
            pending_range = None;
        }
    }
    (has_init_map, segs)
}

fn parse_hls_playlist_urls(m3u_text: &str, base_url: &str) -> (bool, Vec<String>) {
    let (has_init_map, segs) = parse_hls_segments(m3u_text, base_url);
    (has_init_map, segs.into_iter().map(|s| s.url).collect())
}

async fn get_or_materialize_hls(
    srv: &LocalMediaServer,
    tok: &str,
    target: &RemoteTarget,
    client: &reqwest::Client,
) -> Result<PathBuf, String> {
    let cell = {
        let mut cache = srv.hls_cache.lock().await;
        if let Some(c) = cache.get(tok) {
            c.clone()
        } else {
            let mut order = srv.hls_order.lock().await;
            order.push_back(tok.to_string());
            while order.len() > 12 {
                if let Some(old_tok) = order.pop_front() {
                    if let Some(old_cell) = cache.remove(&old_tok) {
                        if let Some(old_path) = old_cell.get() {
                            let _ = std::fs::remove_file(old_path);
                        }
                    }
                }
            }
            let new_cell = Arc::new(OnceCell::new());
            cache.insert(tok.to_string(), new_cell.clone());
            new_cell
        }
    };

    let res = cell
        .get_or_try_init(|| async {
            let root = &srv.hls_dir.0;
            let _ = tokio::fs::create_dir_all(root).await;
            let origin_url = target.url.clone();
            validate_public_http_url(&origin_url).await?;
            let origin_hdr_map = headers_for_hls_hop(&origin_url, &origin_url, &target.headers, None);

            let mut playlist_url = origin_url.clone();
            let mut m3u_text = tokio::time::timeout(
                std::time::Duration::from_secs(12),
                client.get(&playlist_url).headers(origin_hdr_map).send(),
            )
            .await
            .map_err(|_| "Таймаут загрузки m3u8.".to_string())?
            .map_err(|e| format!("Ошибка загрузки m3u8: {e}"))?
            .error_for_status()
            .map_err(|e| format!("HTTP m3u8 error: {e}"))?
            .text()
            .await
            .map_err(|e| format!("Ошибка чтения m3u8: {e}"))?;

            if m3u_text.contains("#EXT-X-STREAM-INF") {
                if let Some(child_url) = parse_hls_segments(&m3u_text, &playlist_url).1.into_iter().next().map(|s| s.url) {
                    validate_public_http_url(&child_url).await?;
                    let child_hdr_map = headers_for_hls_hop(&origin_url, &child_url, &target.headers, None);
                    playlist_url = child_url;
                    m3u_text = tokio::time::timeout(
                        std::time::Duration::from_secs(12),
                        client.get(&playlist_url).headers(child_hdr_map).send(),
                    )
                    .await
                    .map_err(|_| "Таймаут загрузки variant m3u8.".to_string())?
                    .map_err(|e| format!("Ошибка загрузки variant m3u8: {e}"))?
                    .error_for_status()
                    .map_err(|e| format!("HTTP variant m3u8 error: {e}"))?
                    .text()
                    .await
                    .map_err(|e| format!("Ошибка чтения variant m3u8: {e}"))?;
                }
            }

            let (has_init_map, segs) = parse_hls_segments(&m3u_text, &playlist_url);
            if segs.is_empty() || segs.len() > 2000 {
                return Err("Пустой или некорректный HLS-плейлист.".into());
            }

            let total_segs = segs.len();
            let base_hdrs = target.headers.clone();
            let fetched: Vec<Result<(usize, bytes::Bytes), String>> = futures_util::stream::iter(segs.into_iter().enumerate())
                .map(|(idx, seg)| {
                    let c = client.clone();
                    let orig = origin_url.clone();
                    let hdrs = base_hdrs.clone();
                    async move {
                        validate_public_http_url(&seg.url).await?;
                        let h = headers_for_hls_hop(&orig, &seg.url, &hdrs, seg.byte_range.as_deref());
                        let resp = tokio::time::timeout(
                            std::time::Duration::from_secs(12),
                            c.get(&seg.url).headers(h).send(),
                        )
                        .await
                        .map_err(|_| format!("Таймаут сегмента #{idx}"))?
                        .map_err(|e| format!("Ошибка сегмента #{idx}: {e}"))?
                        .error_for_status()
                        .map_err(|e| format!("HTTP сегмента #{idx}: {e}"))?;
                        let b = tokio::time::timeout(
                            std::time::Duration::from_secs(12),
                            resp.bytes(),
                        )
                        .await
                        .map_err(|_| format!("Таймаут чтения сегмента #{idx}"))?
                        .map_err(|e| format!("Чтение сегмента #{idx}: {e}"))?;
                        Ok((idx, b))
                    }
                })
                .buffer_unordered(8)
                .collect()
                .await;

            let mut ordered: Vec<Option<bytes::Bytes>> = vec![None; total_segs];
            for item in fetched {
                let (idx, data) = item?;
                ordered[idx] = Some(data);
            }

            let url_low = playlist_url.to_ascii_lowercase();
            let is_video = target.is_video;
            let prefer_mp3 = !is_video && !has_init_map && (url_low.contains("/mp3") || url_low.contains("mp3_"));
            let raw_ext = if has_init_map { "mp4" } else if prefer_mp3 { "mp3" } else { "ts" };
            let raw_path = root.join(format!("{tok}_raw.{raw_ext}"));
            {
                let mut f = tokio::fs::File::create(&raw_path)
                    .await
                    .map_err(|e| format!("Ошибка создания HLS-файла: {e}"))?;
                for chunk in ordered.into_iter().flatten() {
                    f.write_all(&chunk)
                        .await
                        .map_err(|e| format!("Ошибка записи HLS-сегмента: {e}"))?;
                }
                let _ = f.flush().await;
            }

            if let Some(ffmpeg_bin) = find_ffmpeg_bin() {
                let final_ext = if is_video { "mp4" } else if prefer_mp3 { "mp3" } else { "m4a" };
                let out_path = root.join(format!("{tok}.{final_ext}"));
                let run_local_ff = |out_file: &PathBuf, copy_only: bool| {
                    let mut cmd = tokio::process::Command::new(&ffmpeg_bin);
                    configure_hidden_tokio_command(&mut cmd);
                    cmd.kill_on_drop(true);
                    let mut args = vec![
                        "-y".into(),
                        "-loglevel".into(),
                        "error".into(),
                        "-i".into(),
                        raw_path.to_string_lossy().to_string(),
                    ];
                    if is_video {
                        if copy_only {
                            args.extend(["-c".into(), "copy".into(), "-movflags".into(), "+faststart".into()]);
                        } else {
                            args.extend([
                                "-c:v".into(), "libx264".into(),
                                "-preset".into(), "veryfast".into(),
                                "-c:a".into(), "aac".into(),
                                "-b:a".into(), "160k".into(),
                                "-movflags".into(), "+faststart".into(),
                            ]);
                        }
                    } else {
                        args.push("-vn".into());
                        if copy_only {
                            args.extend(["-c:a".into(), "copy".into()]);
                            if prefer_mp3 {
                                args.extend(["-f".into(), "mp3".into()]);
                            } else {
                                args.extend(["-movflags".into(), "+faststart".into()]);
                            }
                        } else {
                            args.extend([
                                "-c:a".into(),
                                "aac".into(),
                                "-b:a".into(),
                                "160k".into(),
                                "-movflags".into(),
                                "+faststart".into(),
                            ]);
                        }
                    }
                    args.push(out_file.to_string_lossy().to_string());
                    cmd.args(&args)
                        .stdin(std::process::Stdio::null())
                        .stdout(std::process::Stdio::null())
                        .stderr(std::process::Stdio::null());
                    cmd
                };

                if let Ok(Ok(st)) = tokio::time::timeout(
                    std::time::Duration::from_secs(15),
                    run_local_ff(&out_path, true).status(),
                )
                .await
                {
                    if st.success() && std::fs::metadata(&out_path).map(|m| m.len() > 256).unwrap_or(false) {
                        let _ = tokio::fs::remove_file(&raw_path).await;
                        return Ok(out_path);
                    }
                }
                let _ = tokio::fs::remove_file(&out_path).await;

                let out_aac = root.join(format!("{tok}_aac.m4a"));
                if let Ok(Ok(st)) = tokio::time::timeout(
                    std::time::Duration::from_secs(20),
                    run_local_ff(&out_aac, false).status(),
                )
                .await
                {
                    if st.success() && std::fs::metadata(&out_aac).map(|m| m.len() > 256).unwrap_or(false) {
                        let _ = tokio::fs::remove_file(&raw_path).await;
                        return Ok(out_aac);
                    }
                }
                let _ = tokio::fs::remove_file(&out_aac).await;
            }

            if std::fs::metadata(&raw_path).map(|m| m.len() > 0).unwrap_or(false) {
                Ok(raw_path)
            } else {
                let _ = tokio::fs::remove_file(&raw_path).await;
                Err("Пустой результат HLS-сегментов.".into())
            }
        })
        .await;

    match res {
        Ok(path) => {
            let still_cached = {
                let cache = srv.hls_cache.lock().await;
                cache.get(tok).map(|c| Arc::ptr_eq(c, &cell)).unwrap_or(false)
            };
            if !still_cached {
                let _ = std::fs::remove_file(path);
                return Err("HLS-файл был вытеснен из кэша.".into());
            }
            Ok(path.clone())
        }
        Err(e) => {
            let mut cache = srv.hls_cache.lock().await;
            if cache.get(tok).map(|c| Arc::ptr_eq(c, &cell)).unwrap_or(false) {
                cache.remove(tok);
                drop(cache);
                let mut order = srv.hls_order.lock().await;
                order.retain(|t| t != tok);
            }
            Err(e)
        }
    }
}

pub fn parse_http_range(range_hdr: Option<&str>, total: u64) -> (&'static str, u64, u64) {
    if total == 0 {
        return ("200 OK", 0, 0);
    }
    let last_idx = total - 1;
    let fallback = ("200 OK", 0, last_idx);
    let Some(rh) = range_hdr else {
        return fallback;
    };
    let trimmed = rh.trim();
    if !trimmed.as_bytes().get(..6).is_some_and(|p| p.eq_ignore_ascii_case(b"bytes=")) {
        return fallback;
    }
    let r = &trimmed[6..];
    let first_spec = r.split(',').next().unwrap_or("").trim();
    let Some((s_str, e_str)) = first_spec.split_once('-') else {
        return fallback;
    };
    let s_trim = s_str.trim();
    let e_trim = e_str.trim();

    if s_trim.is_empty() && !e_trim.is_empty() {
        let Ok(suffix_len) = e_trim.parse::<u64>() else {
            return fallback;
        };
        if suffix_len == 0 {
            return fallback;
        }
        return ("206 Partial Content", total.saturating_sub(suffix_len), last_idx);
    }

    let Ok(s) = s_trim.parse::<u64>() else {
        return fallback;
    };
    let e = if e_trim.is_empty() {
        last_idx
    } else {
        e_trim.parse::<u64>().unwrap_or(last_idx)
    }
    .min(last_idx);
    if s <= e && s < total {
        ("206 Partial Content", s, e)
    } else {
        fallback
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs::File;
    use std::io::Write;

    #[tokio::test]
    async fn serves_local_range_and_covers_with_cors() {
        let dir = std::env::temp_dir().join(format!("ytdl_srv_test_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let file_path = dir.join("demo.mp3");
        {
            let mut f = File::create(&file_path).unwrap();
            f.write_all(b"0123456789ABCDEF").unwrap();
        }

        let srv = LocalMediaServer::start(|| "direct".into()).await.unwrap();
        let file_url = srv.register_file(file_path.clone());
        let cover_url = srv.register_cover("k1", "image/jpeg".into(), vec![0xFF, 0xD8, 0xFF]);

        let client = reqwest::Client::new();
        let resp = client
            .get(&file_url)
            .header("Range", "bytes=2-5")
            .send()
            .await
            .unwrap();
        assert_eq!(resp.status().as_u16(), 206);
        assert_eq!(
            resp.headers()
                .get("access-control-allow-origin")
                .and_then(|v| v.to_str().ok()),
            Some("*")
        );
        assert_eq!(resp.bytes().await.unwrap().as_ref(), b"2345");

        let suffix_resp = client
            .get(&file_url)
            .header("Range", "bytes=-4")
            .send()
            .await
            .unwrap();
        assert_eq!(suffix_resp.status().as_u16(), 206);
        assert_eq!(
            suffix_resp
                .headers()
                .get("content-range")
                .and_then(|v| v.to_str().ok()),
            Some("bytes 12-15/16")
        );
        assert_eq!(suffix_resp.bytes().await.unwrap().as_ref(), b"CDEF");

        let c_resp = client.get(&cover_url).send().await.unwrap();
        assert_eq!(c_resp.status().as_u16(), 200);
        assert_eq!(c_resp.bytes().await.unwrap().as_ref(), &[0xFF, 0xD8, 0xFF]);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn parse_http_range_handles_zero_total_and_case_insensitive_bytes() {
        assert_eq!(parse_http_range(Some("bytes=0-5"), 0), ("200 OK", 0, 0));
        assert_eq!(parse_http_range(Some("bytes=-3"), 0), ("200 OK", 0, 0));
        assert_eq!(parse_http_range(Some("BYTES=4-7"), 16), ("206 Partial Content", 4, 7));
    }

    #[tokio::test]
    async fn handle_connection_survives_utf8_headers_and_fragmented_reads() {
        let dir = std::env::temp_dir().join(format!("ytdl_utf8_srv_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let file_path = dir.join("utf8.mp3");
        std::fs::write(&file_path, b"0123456789").unwrap();

        let srv = LocalMediaServer::start(|| "direct".into()).await.unwrap();
        let file_url = srv.register_file(file_path);
        let parsed = url::Url::parse(&file_url).unwrap();
        let addr = format!("127.0.0.1:{}", parsed.port().unwrap());
        let path = parsed.path();

        let mut sock = TcpStream::connect(&addr).await.unwrap();
        let p1 = format!("GET {path} HTTP/1.1\r\nX-Мой: Привет\r\n");
        let p2 = "Range: bytes=2-4\r\nHost: 127.0.0.1\r\n\r\n";
        sock.write_all(p1.as_bytes()).await.unwrap();
        tokio::time::sleep(std::time::Duration::from_millis(25)).await;
        sock.write_all(p2.as_bytes()).await.unwrap();
        let mut resp = Vec::new();
        let _ = tokio::io::AsyncReadExt::read_to_end(&mut sock, &mut resp).await;
        let text = String::from_utf8_lossy(&resp);
        assert!(text.contains("206 Partial Content"), "resp={text}");
        assert!(text.ends_with("234"), "resp={text}");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn local_media_server_handles_options_404_and_covers() {
        let srv = LocalMediaServer::start(|| String::new()).await.unwrap();
        let addr = srv.base_url().trim_start_matches("http://").to_string();

        async fn send_raw(addr: &str, req: &str) -> Vec<u8> {
            let mut s = TcpStream::connect(addr).await.unwrap();
            s.write_all(req.as_bytes()).await.unwrap();
            let mut resp = Vec::new();
            s.read_to_end(&mut resp).await.unwrap();
            resp
        }

        let opt = String::from_utf8_lossy(
            &send_raw(&addr, "OPTIONS /file/any HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").await,
        )
        .into_owned();
        assert!(opt.contains("204 No Content"), "opt={opt}");
        assert!(opt.contains("Access-Control-Allow-Origin: *"), "opt={opt}");

        let post = String::from_utf8_lossy(
            &send_raw(&addr, "POST /file/any HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").await,
        )
        .into_owned();
        assert!(post.contains("405 Method Not Allowed"), "post={post}");

        let miss_file = String::from_utf8_lossy(
            &send_raw(&addr, "GET /file/missing HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").await,
        )
        .into_owned();
        assert!(miss_file.contains("404 Not Found"), "miss_file={miss_file}");

        let miss_cov = String::from_utf8_lossy(
            &send_raw(&addr, "GET /cover/missing HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").await,
        )
        .into_owned();
        assert!(miss_cov.contains("404 Not Found"), "miss_cov={miss_cov}");

        let cover_url = srv.register_cover("album_key_v130", "image/png".into(), vec![0x89, 0x50, 0x4E, 0x47]);
        let cover_path = cover_url.strip_prefix(&srv.base_url()).unwrap();
        let cover_resp = send_raw(
            &addr,
            &format!("GET {cover_path} HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"),
        )
        .await;
        let cover_txt = String::from_utf8_lossy(&cover_resp);
        assert!(cover_txt.contains("200 OK"), "cover={cover_txt}");
        assert!(cover_txt.contains("Cache-Control: no-store, no-cache"), "cover={cover_txt}");
        assert!(cover_txt.contains("Content-Type: image/png"), "cover={cover_txt}");
        assert!(cover_resp.ends_with(&[0x89, 0x50, 0x4E, 0x47]));
    }

    #[tokio::test]
    async fn retain_paths_and_remove_path_prune_stale_media_entries() {
        let dir = std::env::temp_dir().join(format!("ytdl_prune_srv_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let f1 = dir.join("keep.mp3");
        let f2 = dir.join("drop.mp3");
        let f3 = dir.join("manual.mp3");
        std::fs::write(&f1, b"KEEP").unwrap();
        std::fs::write(&f2, b"DROP").unwrap();
        std::fs::write(&f3, b"MAN").unwrap();

        let srv = LocalMediaServer::start(|| String::new()).await.unwrap();
        let u1 = srv.register_file(f1.clone());
        let u2 = srv.register_file(f2.clone());
        let u3 = srv.register_file(f3.clone());

        srv.remove_path(&f3);
        let keep = std::collections::HashSet::from([f1]);
        srv.retain_paths(&keep);

        let client = reqwest::Client::new();
        assert_eq!(client.get(&u1).send().await.unwrap().status().as_u16(), 200);
        let r2 = client.get(&u2).send().await.unwrap();
        assert_eq!(r2.status().as_u16(), 404);
        assert_eq!(
            r2.headers().get("cache-control").and_then(|v| v.to_str().ok()),
            Some("no-store, no-cache")
        );
        assert_eq!(client.get(&u3).send().await.unwrap().status().as_u16(), 404);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn parse_hls_playlist_urls_extracts_init_map_and_relative_segments() {
        let m3u = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4?tok=1\"\n#EXTINF:10.0,\nseg0.m4s?tok=1\nseg1.m4s?tok=1\n";
        let (has_map, urls) = parse_hls_playlist_urls(m3u, "https://cdn.example.com/hls/aac_160k/playlist.m3u8");
        assert!(has_map);
        assert_eq!(
            urls,
            vec![
                "https://cdn.example.com/hls/aac_160k/init.mp4?tok=1",
                "https://cdn.example.com/hls/aac_160k/seg0.m4s?tok=1",
                "https://cdn.example.com/hls/aac_160k/seg1.m4s?tok=1",
            ]
        );
    }

    #[test]
    fn ssrf_guard_and_cross_origin_header_stripping() {
        let local = url::Url::parse("http://127.0.0.1:8765/api/manifest").unwrap();
        let priv10 = url::Url::parse("http://10.0.0.1/secret").unwrap();
        let v6 = url::Url::parse("http://[::1]:8080/x").unwrap();
        let pub_u = url::Url::parse("https://cdn.example.com/seg.m4s").unwrap();
        assert!(is_disallowed_ssrf_url(&local));
        assert!(is_disallowed_ssrf_url(&priv10));
        assert!(is_disallowed_ssrf_url(&v6));
        assert!(!is_disallowed_ssrf_url(&pub_u));

        let mut hdrs = HashMap::new();
        hdrs.insert("Cookie".into(), "SID=secret".into());
        hdrs.insert("Authorization".into(), "Bearer secret".into());
        hdrs.insert("User-Agent".into(), "YTTest/1.0".into());
        let same = headers_for_hls_hop(
            "https://origin.example/master.m3u8",
            "https://origin.example/seg0.m4s",
            &hdrs,
            Some("bytes=0-99"),
        );
        assert!(same.contains_key("cookie"));
        assert!(same.contains_key("authorization"));
        assert_eq!(same.get("range").unwrap().to_str().unwrap(), "bytes=0-99");

        let cross = headers_for_hls_hop(
            "https://origin.example/master.m3u8",
            "https://other.example/seg0.m4s",
            &hdrs,
            None,
        );
        assert!(!cross.contains_key("cookie"));
        assert!(!cross.contains_key("authorization"));
        assert!(cross.contains_key("user-agent"));
    }

    #[test]
    fn parse_hls_segments_handles_byterange() {
        let m3u = "#EXTM3U\n#EXT-X-MAP:URI=\"media.mp4\",BYTERANGE=\"100@0\"\n#EXT-X-BYTERANGE:200@100\nmedia.mp4\n#EXT-X-BYTERANGE:50\nmedia.mp4\n";
        let (has_map, segs) = parse_hls_segments(m3u, "https://cdn.example/p.m3u8");
        assert!(has_map);
        assert_eq!(segs.len(), 3);
        assert_eq!(segs[0].byte_range.as_deref(), Some("bytes=0-99"));
        assert_eq!(segs[1].byte_range.as_deref(), Some("bytes=100-299"));
        assert_eq!(segs[2].byte_range.as_deref(), Some("bytes=300-349"));
    }
}
