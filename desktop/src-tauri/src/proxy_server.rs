use futures_util::StreamExt;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue};
use std::collections::HashMap;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::PathBuf;
use std::sync::{Arc, RwLock};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

use crate::presets::build_http_client;

#[derive(Debug, Clone)]
pub struct RemoteTarget {
    pub url: String,
    pub headers: HashMap<String, String>,
}

#[derive(Debug, Clone)]
pub struct CoverBlob {
    pub mime: String,
    pub bytes: Vec<u8>,
}

#[derive(Clone)]
pub struct LocalMediaServer {
    port: u16,
    remote_map: Arc<RwLock<HashMap<String, RemoteTarget>>>,
    file_map: Arc<RwLock<HashMap<String, PathBuf>>>,
    file_rev_map: Arc<RwLock<HashMap<PathBuf, String>>>,
    cover_map: Arc<RwLock<HashMap<String, CoverBlob>>>,
    proxy_getter: Arc<dyn Fn() -> String + Send + Sync>,
}

impl LocalMediaServer {
    pub async fn start<F>(proxy_getter: F) -> Result<Self, String>
    where
        F: Fn() -> String + Send + Sync + 'static,
    {
        let listener = TcpListener::bind("127.0.0.1:0")
            .await
            .map_err(|e| format!("Failed binding local media server: {e}"))?;
        let port = listener
            .local_addr()
            .map_err(|e| format!("Failed reading local port: {e}"))?
            .port();

        let srv = Self {
            port,
            remote_map: Arc::new(RwLock::new(HashMap::new())),
            file_map: Arc::new(RwLock::new(HashMap::new())),
            file_rev_map: Arc::new(RwLock::new(HashMap::new())),
            cover_map: Arc::new(RwLock::new(HashMap::new())),
            proxy_getter: Arc::new(proxy_getter),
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
        let token = uuid::Uuid::new_v4().simple().to_string();
        if let Ok(mut map) = self.remote_map.write() {
            if map.len() > 256 {
                map.clear();
            }
            map.insert(token.clone(), RemoteTarget { url, headers });
        }
        format!("{}/stream/{token}", self.base_url())
    }

    pub fn register_file(&self, path: PathBuf) -> String {
        if let Ok(rev) = self.file_rev_map.read() {
            if let Some(existing) = rev.get(&path) {
                return format!("{}/file/{existing}", self.base_url());
            }
        }
        let token = uuid::Uuid::new_v4().simple().to_string();
        if let Ok(mut fmap) = self.file_map.write() {
            fmap.insert(token.clone(), path.clone());
        }
        if let Ok(mut rev) = self.file_rev_map.write() {
            rev.insert(path, token.clone());
        }
        format!("{}/file/{token}", self.base_url())
    }

    pub fn register_cover(&self, key_hint: &str, mime: String, bytes: Vec<u8>) -> String {
        let safe_id = format!(
            "{:x}",
            key_hint
                .bytes()
                .fold(0xcbf29ce484222325u64, |acc, b| (acc ^ (b as u64)).wrapping_mul(0x100000001b3))
        );
        if let Ok(mut map) = self.cover_map.write() {
            if map.len() > 2000 {
                map.clear();
            }
            map.insert(safe_id.clone(), CoverBlob { mime, bytes });
        }
        format!("{}/cover/{safe_id}", self.base_url())
    }
}

fn mime_for_path(path: &PathBuf) -> &'static str {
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
        "srt" => "text/plain; charset=utf-8",
        _ => "application/octet-stream",
    }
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

async fn handle_connection(srv: LocalMediaServer, mut stream: TcpStream) -> Result<(), ()> {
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
        .find(|l| l.len() > 6 && l[..6].eq_ignore_ascii_case("range:"))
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
            let _ = write_simple_resp(&mut stream, "200 OK", &c.mime, b"").await;
        } else {
            let _ = write_simple_resp(&mut stream, "200 OK", &c.mime, &c.bytes).await;
        }
        return Ok(());
    }

    if let Some(file_tok) = path.strip_prefix("/file/") {
        let fpath = srv.file_map.read().ok().and_then(|m| m.get(file_tok).cloned());
        let Some(p) = fpath else {
            let _ = write_simple_resp(&mut stream, "404 Not Found", "text/plain", b"").await;
            return Ok(());
        };
        let Ok(mut f) = File::open(&p) else {
            let _ = write_simple_resp(&mut stream, "404 Not Found", "text/plain", b"").await;
            return Ok(());
        };
        let total = f.metadata().map(|m| m.len()).unwrap_or(0);
        if total == 0 {
            let _ = write_simple_resp(&mut stream, "200 OK", mime_for_path(&p), b"").await;
            return Ok(());
        }
        let mime = mime_for_path(&p);

        let (status_line, start, end) = parse_http_range(range_hdr.as_deref(), total);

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
        if f.seek(SeekFrom::Start(start)).is_err() {
            return Ok(());
        }
        let mut remaining = chunk_total;
        let mut copy_buf = vec![0u8; 65536];
        while remaining > 0 {
            let to_read = (remaining as usize).min(copy_buf.len());
            let Ok(rn) = f.read(&mut copy_buf[..to_read]) else {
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
        return Ok(());
    }

    if let Some(tok) = path.strip_prefix("/stream/") {
        let target = srv.remote_map.read().ok().and_then(|m| m.get(tok).cloned());
        let Some(t) = target else {
            let _ = write_simple_resp(&mut stream, "404 Not Found", "text/plain", b"").await;
            return Ok(());
        };

        let proxy = (srv.proxy_getter)();
        let Ok(client) = build_http_client(&proxy, 30) else {
            let _ = write_simple_resp(&mut stream, "502 Bad Gateway", "text/plain", b"").await;
            return Ok(());
        };

        let mut hdr_map = HeaderMap::new();
        for (k, v) in &t.headers {
            if let (Ok(hn), Ok(hv)) = (
                HeaderName::from_bytes(k.as_bytes()),
                HeaderValue::from_str(v),
            ) {
                hdr_map.insert(hn, hv);
            }
        }
        if let Some(ref r) = range_hdr {
            if let Ok(hv) = HeaderValue::from_str(r) {
                hdr_map.insert(reqwest::header::RANGE, hv);
            }
        }

        let req_builder = if method == "HEAD" {
            client.head(&t.url)
        } else {
            client.get(&t.url)
        };
        let Ok(resp) = req_builder.headers(hdr_map).send().await else {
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
        while let Some(chunk_res) = byte_stream.next().await {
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

pub fn parse_http_range(range_hdr: Option<&str>, total: u64) -> (&'static str, u64, u64) {
    let last_idx = total.saturating_sub(1);
    let fallback = ("200 OK", 0, last_idx);
    let Some(rh) = range_hdr else {
        return fallback;
    };
    let Some(r) = rh.strip_prefix("bytes=") else {
        return fallback;
    };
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
        return ("206 Partial Content", total.saturating_sub(suffix_len), total - 1);
    }

    let Ok(s) = s_trim.parse::<u64>() else {
        return fallback;
    };
    let e = if e_trim.is_empty() {
        total - 1
    } else {
        e_trim.parse::<u64>().unwrap_or(total - 1)
    }
    .min(total - 1);
    if s <= e && s < total {
        ("206 Partial Content", s, e)
    } else {
        fallback
    }
}

#[cfg(test)]
mod tests {
    use super::*;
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
}
