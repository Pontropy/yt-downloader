use regex::Regex;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::OnceLock;
use tokio::sync::RwLock;

use crate::presets::build_http_client;
use crate::youtube::{
    format_duration_seconds, resolve_online_streams, ResolvedStreamBundle, SearchResultEntry,
};

const FALLBACK_SC_CLIENT_ID: &str = "2yeWkbX88QhTzS3OtZp8cLGaJRrOAWwF";

static SC_CLIENT_ID_CACHE: OnceLock<RwLock<Option<String>>> = OnceLock::new();

fn cache_lock() -> &'static RwLock<Option<String>> {
    SC_CLIENT_ID_CACHE.get_or_init(|| RwLock::new(None))
}

pub async fn get_soundcloud_client_id(proxy_setting: &str, force_refresh: bool) -> String {
    if !force_refresh {
        if let Some(cid) = cache_lock().read().await.clone() {
            return cid;
        }
    }
    if let Ok(client) = build_http_client(proxy_setting, 15) {
        if let Ok(resp) = client
            .get("https://soundcloud.com")
            .header("Accept-Encoding", "identity")
            .send()
            .await
        {
            if let Ok(html) = resp.text().await {
                let script_re = Regex::new(r#"https://a-v2\.sndcdn\.com/assets/[^"'\s]+\.js"#).unwrap();
                let cid_re = Regex::new(r#"(?:client_id\s*:\s*"|client_id=)([a-zA-Z0-9_-]{20,48})"#).unwrap();
                let scripts: Vec<&str> = script_re.find_iter(&html).map(|m| m.as_str()).collect();
                for s_url in scripts.iter().rev().take(6) {
                    if let Ok(s_resp) = client
                        .get(*s_url)
                        .header("Accept-Encoding", "identity")
                        .send()
                        .await
                    {
                        if let Ok(js) = s_resp.text().await {
                            if let Some(cap) = cid_re.captures(&js) {
                                let cid = cap[1].to_string();
                                *cache_lock().write().await = Some(cid.clone());
                                return cid;
                            }
                        }
                    }
                }
            }
        }
    }
    FALLBACK_SC_CLIENT_ID.to_string()
}

pub async fn search_soundcloud(query: &str, proxy_setting: &str) -> Result<Vec<SearchResultEntry>, String> {
    let cleaned = query.trim();
    if cleaned.is_empty() {
        return Ok(Vec::new());
    }
    let client = build_http_client(proxy_setting, 12)?;
    let mut cid = get_soundcloud_client_id(proxy_setting, false).await;

    for attempt in 0..2 {
        let url = format!(
            "https://api-v2.soundcloud.com/search/tracks?q={}&client_id={}&limit=25",
            urlencoding::encode(cleaned),
            urlencoding::encode(&cid)
        );
        let resp = client.get(&url).send().await.map_err(|e| format!("SoundCloud network error: {e}"))?;
        if (resp.status().as_u16() == 401 || resp.status().as_u16() == 403) && attempt == 0 {
            cid = get_soundcloud_client_id(proxy_setting, true).await;
            continue;
        }
        if !resp.status().is_success() {
            return Err(format!("SoundCloud HTTP {}", resp.status()));
        }
        let root: Value = resp.json().await.map_err(|e| format!("SoundCloud JSON error: {e}"))?;
        return Ok(parse_soundcloud_collection(&root));
    }
    Ok(Vec::new())
}

/// Picks an unencrypted SoundCloud transcoding URL (progressive preferred, open audio/mpeg HLS next, other open HLS fallback).
/// Appends `track_authorization` from the track object when available and missing from the URL.
/// Returns `None` when the track is blocked or DRM-only (`cbc-encrypted-hls` / `ctr-encrypted-hls`).
fn pick_open_transcoding_url(item: &Value) -> Option<String> {
    if item
        .get("policy")
        .and_then(|v| v.as_str())
        .map(|s| s.eq_ignore_ascii_case("BLOCK"))
        .unwrap_or(false)
    {
        return None;
    }
    let track_auth = item
        .get("track_authorization")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty());
    let attach_auth = |url: String| -> String {
        if let Some(auth) = track_auth {
            if !url.contains("track_authorization=") {
                let sep = if url.contains('?') { '&' } else { '?' };
                return format!("{url}{sep}track_authorization={}", urlencoding::encode(auth));
            }
        }
        url
    };
    let arr = item
        .get("media")
        .and_then(|m| m.get("transcodings"))
        .and_then(|t| t.as_array())?;
    let mut mpeg_hls: Option<String> = None;
    let mut other_hls: Option<String> = None;
    for tc in arr {
        if tc.get("snipped").and_then(|v| v.as_bool()).unwrap_or(false) {
            continue;
        }
        let Some(url) = tc.get("url").and_then(|u| u.as_str()).filter(|s| s.starts_with("http")) else {
            continue;
        };
        let fmt_obj = tc.get("format");
        let proto = fmt_obj
            .and_then(|f| f.get("protocol"))
            .and_then(|p| p.as_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        let mime = fmt_obj
            .and_then(|f| f.get("mime_type"))
            .and_then(|m| m.as_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        if proto.contains("encrypted") || proto.contains("drm") {
            continue;
        }
        if proto == "progressive" {
            return Some(attach_auth(url.to_string()));
        }
        if proto == "hls" {
            if mime.contains("audio/mpeg") {
                if mpeg_hls.is_none() {
                    mpeg_hls = Some(url.to_string());
                }
            } else if other_hls.is_none() {
                other_hls = Some(url.to_string());
            }
        }
    }
    mpeg_hls.or(other_hls).map(attach_auth)
}

pub fn parse_soundcloud_collection(root: &Value) -> Vec<SearchResultEntry> {
    let Some(coll) = root.get("collection").and_then(|c| c.as_array()) else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for item in coll {
        let id_num = item.get("id").and_then(|v| v.as_u64()).unwrap_or(0);
        let title = item.get("title").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
        let permalink = item.get("permalink_url").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
        if id_num == 0 || title.is_empty() {
            continue;
        }
        let Some(open_tc_url) = pick_open_transcoding_url(item) else {
            continue;
        };
        let artist = item
            .get("user")
            .and_then(|u| u.get("username"))
            .and_then(|s| s.as_str())
            .unwrap_or("SoundCloud")
            .trim()
            .to_string();
        let dur_ms = item.get("duration").and_then(|v| v.as_u64()).unwrap_or(0);
        let dur_sec = dur_ms / 1000;
        let artwork = item
            .get("artwork_url")
            .or_else(|| item.get("user").and_then(|u| u.get("avatar_url")))
            .and_then(|v| v.as_str())
            .map(|s| s.replace("-large", "-t500x500"));

        let transcoding = Some(format!("sc_transcoding:{open_tc_url}"));

        let playback_count = item.get("playback_count").and_then(|v| v.as_u64()).unwrap_or(0);
        let view_text = if playback_count > 1000 {
            format!("{:.1}K прослушиваний", playback_count as f64 / 1000.0)
        } else if playback_count > 0 {
            format!("{playback_count} прослушиваний")
        } else {
            String::new()
        };

        out.push(SearchResultEntry {
            id: format!("sc_{id_num}"),
            url: if permalink.is_empty() {
                format!("https://api-v2.soundcloud.com/tracks/{id_num}")
            } else {
                permalink
            },
            title,
            artist,
            album: String::new(),
            duration_seconds: dur_sec,
            duration_label: format_duration_seconds(dur_sec),
            thumbnail_url: artwork,
            view_count_text: view_text,
            published_ago: String::new(),
            is_music: true,
            source: "soundcloud".into(),
            stream_hint: transcoding,
        });
    }
    out
}

fn append_client_id_param(base_url: &str, client_id: &str) -> String {
    let sep = if base_url.contains('?') { '&' } else { '?' };
    format!("{base_url}{sep}client_id={}", urlencoding::encode(client_id))
}

pub async fn resolve_soundcloud_stream(
    track_url: &str,
    track_id: &str,
    stream_hint: Option<&str>,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
) -> Result<ResolvedStreamBundle, String> {
    let client = build_http_client(proxy_setting, 12)?;
    let mut cid = get_soundcloud_client_id(proxy_setting, false).await;

    let mut hls_fallback: Option<String> = None;

    for attempt in 0..2 {
        let mut unauthorized = false;

        // 1. Direct transcoding URL (progressive immediately; open HLS saved as fallback)
        if let Some(hint) = stream_hint {
            if let Some(tc_url) = hint.strip_prefix("sc_transcoding:") {
                let fetch_url = append_client_id_param(tc_url, &cid);
                if let Ok(resp) = client.get(&fetch_url).send().await {
                    if resp.status().as_u16() == 401 || resp.status().as_u16() == 403 {
                        unauthorized = true;
                    } else if let Ok(data) = resp.json::<Value>().await {
                        if let Some(media_url) = data.get("url").and_then(|u| u.as_str()) {
                            if media_url.starts_with("http") {
                                if !media_url.contains(".m3u8") {
                                    return Ok(ResolvedStreamBundle {
                                        stream_url: media_url.to_string(),
                                        audio_stream_url: None,
                                        user_agent: None,
                                        height: None,
                                        fps: None,
                                        headers: HashMap::new(),
                                        audio_headers: HashMap::new(),
                                    });
                                }
                                if hls_fallback.is_none() {
                                    hls_fallback = Some(media_url.to_string());
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Lookup by numeric track ID on SoundCloud API v2 (skip when step 1 already returned a playable open HLS fallback)
        let numeric_id = track_id.strip_prefix("sc_").unwrap_or("");
        if !unauthorized
            && hls_fallback.is_none()
            && !numeric_id.is_empty()
            && numeric_id.chars().all(|c| c.is_ascii_digit())
        {
            let info_url = format!(
                "https://api-v2.soundcloud.com/tracks/{numeric_id}?client_id={}",
                urlencoding::encode(&cid)
            );
            if let Ok(resp) = client.get(&info_url).send().await {
                if resp.status().as_u16() == 401 || resp.status().as_u16() == 403 {
                    unauthorized = true;
                } else if let Ok(data) = resp.json::<Value>().await {
                    if let Some(tc_url) = pick_open_transcoding_url(&data) {
                        let fetch_url = append_client_id_param(&tc_url, &cid);
                        if let Ok(mr) = client.get(&fetch_url).send().await {
                            if mr.status().as_u16() == 401 || mr.status().as_u16() == 403 {
                                unauthorized = true;
                            } else if let Ok(md) = mr.json::<Value>().await {
                                if let Some(media_url) = md.get("url").and_then(|u| u.as_str()) {
                                    if media_url.starts_with("http") {
                                        if !media_url.contains(".m3u8") {
                                            return Ok(ResolvedStreamBundle {
                                                stream_url: media_url.to_string(),
                                                audio_stream_url: None,
                                                user_agent: None,
                                                height: None,
                                                fps: None,
                                                headers: HashMap::new(),
                                                audio_headers: HashMap::new(),
                                            });
                                        }
                                        if hls_fallback.is_none() {
                                            hls_fallback = Some(media_url.to_string());
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if unauthorized && attempt == 0 {
            cid = get_soundcloud_client_id(proxy_setting, true).await;
            continue;
        }
        break;
    }

    if let Some(hls_url) = hls_fallback {
        return Ok(ResolvedStreamBundle {
            stream_url: hls_url,
            audio_stream_url: None,
            user_agent: None,
            height: None,
            fps: None,
            headers: HashMap::new(),
            audio_headers: HashMap::new(),
        });
    }

    // 3. Fallback via yt-dlp on SoundCloud permalink
    if track_url.starts_with("http") {
        return resolve_online_streams(
            track_url,
            true,
            proxy_setting,
            cookies_browser,
            cookies_file,
        )
        .await;
    }

    Err("Не удалось получить аудиопоток SoundCloud.".into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_soundcloud_payload() {
        let json: Value = serde_json::from_str(
            r#"{
              "collection": [{
                "id": 98765,
                "title": "Neon Phonk",
                "permalink_url": "https://soundcloud.com/dj/neon-phonk",
                "duration": 185000,
                "artwork_url": "https://i1.sndcdn.com/artworks-1-large.jpg",
                "playback_count": 42000,
                "user": {"username": "DJ Fox"},
                "media": {"transcodings": [{"url": "https://api-v2.soundcloud.com/media/abc/stream/progressive", "format": {"protocol": "progressive"}}]}
              }]
            }"#,
        )
        .unwrap();
        let list = parse_soundcloud_collection(&json);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].id, "sc_98765");
        assert_eq!(list[0].artist, "DJ Fox");
        assert_eq!(list[0].album, "");
        assert_eq!(list[0].duration_seconds, 185);
        assert_eq!(
            list[0].thumbnail_url.as_deref(),
            Some("https://i1.sndcdn.com/artworks-1-t500x500.jpg")
        );
        assert_eq!(
            list[0].stream_hint.as_deref(),
            Some("sc_transcoding:https://api-v2.soundcloud.com/media/abc/stream/progressive")
        );
    }

    #[test]
    fn skips_drm_and_blocked_soundcloud_tracks() {
        let json: Value = serde_json::from_str(
            r#"{
              "collection": [
                {
                  "id": 2324976944,
                  "title": "Encrypted Track",
                  "permalink_url": "https://soundcloud.com/x/enc",
                  "duration": 160000,
                  "user": {"username": "Miyagi"},
                  "media": {"transcodings": [{"url": "https://api-v2.soundcloud.com/media/enc/stream/hls", "format": {"protocol": "cbc-encrypted-hls"}}]}
                },
                {
                  "id": 999,
                  "title": "Blocked Snipped",
                  "policy": "BLOCK",
                  "duration": 30000,
                  "user": {"username": "Blocked"},
                  "media": {"transcodings": [{"url": "https://api-v2.soundcloud.com/media/b/stream/progressive", "format": {"protocol": "progressive"}}]}
                },
                {
                  "id": 2438280756,
                  "title": "Playable Open HLS",
                  "permalink_url": "https://soundcloud.com/x/open",
                  "duration": 200000,
                  "user": {"username": "Miyagi"},
                  "media": {"transcodings": [{"url": "https://api-v2.soundcloud.com/media/ok/stream/hls", "snipped": false, "format": {"protocol": "hls"}}]}
                }
              ]
            }"#,
        )
        .unwrap();
        let list = parse_soundcloud_collection(&json);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].id, "sc_2438280756");
    }

    #[test]
    fn append_client_id_param_chooses_correct_separator() {
        assert_eq!(
            append_client_id_param("https://api-v2.soundcloud.com/media/1/stream/hls", "abc"),
            "https://api-v2.soundcloud.com/media/1/stream/hls?client_id=abc"
        );
        assert_eq!(
            append_client_id_param("https://api-v2.soundcloud.com/media/1/stream/hls?track_authorization=xyz", "abc"),
            "https://api-v2.soundcloud.com/media/1/stream/hls?track_authorization=xyz&client_id=abc"
        );
    }

    #[test]
    fn pick_open_transcoding_prefers_mpeg_hls_over_opus_and_appends_track_auth() {
        let item: Value = serde_json::from_str(
            r#"{
              "track_authorization": "tok+123",
              "media": {
                "transcodings": [
                  {"url": "https://api-v2.soundcloud.com/media/opus/stream/hls", "snipped": false, "format": {"protocol": "hls", "mime_type": "audio/ogg; codecs=\"opus\""}},
                  {"url": "https://api-v2.soundcloud.com/media/mp3/stream/hls", "snipped": false, "format": {"protocol": "hls", "mime_type": "audio/mpeg"}}
                ]
              }
            }"#,
        )
        .unwrap();
        let picked = pick_open_transcoding_url(&item).expect("expected open HLS");
        assert!(picked.contains("/media/mp3/stream/hls"), "expected audio/mpeg HLS, got {picked}");
        assert!(picked.contains("track_authorization=tok%2B123"), "expected encoded track_authorization, got {picked}");
    }
}
