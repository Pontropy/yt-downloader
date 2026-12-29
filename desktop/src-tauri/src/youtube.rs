use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};

use crate::downloader::{append_net_and_runtime_args, friendly_error_hint};
use crate::presets::{build_http_client, parse_netscape_cookies_header};
use crate::runtime_bundle::{configure_hidden_tokio_command, find_ytdlp_bin};

pub const DEFAULT_DESKTOP_REPO_SLUG: &str = "Pontropy/yt-downloader";
pub const CHANNEL_SEARCH_PARAMS: &str = "EgIQAg==";
pub const DEFAULT_CHANNEL_VIDEOS_PARAMS: &str = "EgZ2aWRlb3PyBgQKAjoA";

const YOUTUBE_WEB_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SearchResultEntry {
    pub id: String,
    pub url: String,
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub album: String,
    #[serde(default)]
    pub duration_seconds: u64,
    #[serde(default)]
    pub duration_label: String,
    #[serde(default)]
    pub thumbnail_url: Option<String>,
    #[serde(default)]
    pub view_count_text: String,
    #[serde(default)]
    pub published_ago: String,
    #[serde(default)]
    pub is_music: bool,
    #[serde(default = "default_source_youtube")]
    pub source: String, // "youtube" | "ytmusic" | "soundcloud" | "spotify"
    #[serde(default)]
    pub stream_hint: Option<String>,
}

fn default_source_youtube() -> String {
    "youtube".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChannelSearchEntry {
    pub channel_id: String,
    pub title: String,
    #[serde(default)]
    pub handle: String,
    #[serde(default)]
    pub subscriber_count_text: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub avatar_url: Option<String>,
    #[serde(default)]
    pub banner_url: Option<String>,
    #[serde(default)]
    pub is_verified: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChannelProfile {
    pub channel_id: String,
    pub title: String,
    pub handle: String,
    pub subscriber_count_text: String,
    pub video_count_text: String,
    pub description: String,
    pub avatar_url: Option<String>,
    pub banner_url: Option<String>,
    pub is_verified: bool,
    pub latest_videos: Vec<SearchResultEntry>,
    pub popular_token: Option<String>,
    pub videos_tab_params: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct YoutubeSearchPage {
    pub videos: Vec<SearchResultEntry>,
    pub channels: Vec<ChannelSearchEntry>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ResolvedStreamBundle {
    pub stream_url: String,
    pub audio_stream_url: Option<String>,
    pub user_agent: Option<String>,
    pub height: Option<u32>,
    pub fps: Option<f64>,
    pub headers: HashMap<String, String>,
    pub audio_headers: HashMap<String, String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ReleaseUpdateInfo {
    pub tag_name: String,
    pub release_name: String,
    pub notes: String,
    pub html_url: String,
    pub asset_url: Option<String>,
    pub asset_name: Option<String>,
    pub asset_size_bytes: u64,
    pub asset_digest: Option<String>,
    pub is_newer_than_current: bool,
}

pub fn format_duration_seconds(seconds: u64) -> String {
    if seconds == 0 {
        return String::new();
    }
    let h = seconds / 3600;
    let m = (seconds % 3600) / 60;
    let s = seconds % 60;
    if h > 0 {
        format!("{h}:{m:02}:{s:02}")
    } else {
        format!("{m}:{s:02}")
    }
}

pub fn parse_duration_text(raw: &str) -> u64 {
    let parts: Vec<&str> = raw.trim().split(':').collect();
    if parts.len() < 2 || parts.len() > 3 {
        return 0;
    }
    let mut nums = Vec::new();
    for p in parts {
        let Ok(n) = p.trim().parse::<u64>() else {
            return 0;
        };
        nums.push(n);
    }
    if nums.len() == 2 {
        nums[0] * 60 + nums[1]
    } else {
        nums[0] * 3600 + nums[1] * 60 + nums[2]
    }
}

fn ru_plural(value: u64, one: &str, few: &str, many: &str) -> String {
    let v = value.max(1);
    let mod100 = v % 100;
    let mod10 = v % 10;
    let word = if (11..=14).contains(&mod100) {
        many
    } else if mod10 == 1 {
        one
    } else if (2..=4).contains(&mod10) {
        few
    } else {
        many
    };
    format!("{v} {word} назад")
}

pub fn format_relative_upload_date(
    published_text: Option<&str>,
    timestamp_seconds: Option<f64>,
    is_live: bool,
) -> String {
    if is_live {
        return "В эфире".to_string();
    }
    if let Some(txt) = published_text.map(str::trim).filter(|s| !s.is_empty()) {
        let low = txt.to_lowercase();
        if low.contains("live") || low.contains("эфир") {
            return "В эфире".to_string();
        }
        if low.contains("just now") || low.contains("только что") {
            return "Только что".to_string();
        }
        static UNIT_RE: OnceLock<Regex> = OnceLock::new();
        let re = UNIT_RE.get_or_init(|| {
            Regex::new(r"(?i)(\d+)\s*(years?|yrs?|months?|mos?|weeks?|wks?|days?|hours?|hrs?|minutes?|mins?|seconds?|secs?|год\S*|лет|мес\S*|нед\S*|дн\S*|день|дня|час\S*|мин\S*|сек\S*)").unwrap()
        });
        if let Some(cap) = re.captures(txt) {
            let n = cap[1].parse::<u64>().unwrap_or(1).max(1);
            let u = cap[2].to_lowercase();
            if u.starts_with('y') || u.starts_with("год") || u == "лет" {
                return ru_plural(n, "год", "года", "лет");
            }
            if u.starts_with("mo") || u.starts_with("мес") {
                return format!("{n} мес. назад");
            }
            if u.starts_with('w') || u.starts_with("нед") {
                return format!("{n} нед. назад");
            }
            if u.starts_with('d') || u.starts_with("дн") || u.starts_with("ден") {
                return format!("{n} дн. назад");
            }
            if u.starts_with('h') || u.starts_with("час") {
                return format!("{n} ч. назад");
            }
            if u.starts_with("mi") || u.starts_with("мин") {
                return format!("{n} мин. назад");
            }
            return "Только что".to_string();
        }
        return txt.to_string();
    }
    if let Some(ts) = timestamp_seconds {
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs_f64())
            .unwrap_or(ts);
        let diff = (now - ts).max(0.0) as u64;
        if diff < 60 {
            return "Только что".to_string();
        }
        if diff < 3600 {
            return format!("{} мин. назад", (diff / 60).max(1));
        }
        if diff < 86400 {
            return format!("{} ч. назад", (diff / 3600).max(1));
        }
        if diff < 7 * 86400 {
            return format!("{} дн. назад", (diff / 86400).max(1));
        }
        if diff < 30 * 86400 {
            return format!("{} нед. назад", (diff / (7 * 86400)).max(1));
        }
        if diff < 365 * 86400 {
            return format!("{} мес. назад", (diff / (30 * 86400)).max(1));
        }
        return ru_plural((diff / (365 * 86400)).max(1), "год", "года", "лет");
    }
    String::new()
}

fn runs_text(val: Option<&Value>) -> String {
    let Some(v) = val else {
        return String::new();
    };
    if let Some(s) = v.get("simpleText").and_then(|x| x.as_str()) {
        return s.trim().to_string();
    }
    if let Some(s) = v.get("content").and_then(|x| x.as_str()) {
        return s.trim().to_string();
    }
    if let Some(arr) = v.get("runs").and_then(|x| x.as_array()) {
        let joined: String = arr
            .iter()
            .filter_map(|r| r.get("text").and_then(|t| t.as_str()))
            .collect();
        return joined.trim().to_string();
    }
    String::new()
}

fn last_thumb_url(val: Option<&Value>) -> Option<String> {
    let arr = val?.as_array()?;
    for item in arr.iter().rev() {
        if let Some(u) = item.get("url").and_then(|x| x.as_str()) {
            let t = u.trim();
            if t.starts_with("//") {
                return Some(format!("https:{t}"));
            }
            if t.starts_with("http") {
                return Some(t.to_string());
            }
        }
    }
    None
}

pub fn parse_youtube_search_payload(raw_json: &str, default_artist: &str, video_limit: usize) -> YoutubeSearchPage {
    let Ok(root) = serde_json::from_str::<Value>(raw_json) else {
        return YoutubeSearchPage::default();
    };
    let mut video_objs = Vec::new();
    let mut lockup_objs = Vec::new();
    let mut chan_objs = Vec::new();

    fn walk(v: &Value, vids: &mut Vec<Value>, lockups: &mut Vec<Value>, chans: &mut Vec<Value>) {
        if let Some(obj) = v.as_object() {
            if let Some(vr) = obj.get("videoRenderer").or_else(|| obj.get("gridVideoRenderer")) {
                vids.push(vr.clone());
            }
            if let Some(lv) = obj.get("lockupViewModel") {
                lockups.push(lv.clone());
            }
            if let Some(cr) = obj.get("channelRenderer") {
                chans.push(cr.clone());
            }
            for child in obj.values() {
                walk(child, vids, lockups, chans);
            }
        } else if let Some(arr) = v.as_array() {
            for child in arr {
                walk(child, vids, lockups, chans);
            }
        }
    }
    walk(&root, &mut video_objs, &mut lockup_objs, &mut chan_objs);

    let mut seen_c = HashSet::new();
    let mut channels = Vec::new();
    for ch in &chan_objs {
        let cid = ch.get("channelId").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        let title = runs_text(ch.get("title"));
        if cid.is_empty() || title.is_empty() || !seen_c.insert(cid.clone()) {
            continue;
        }
        let sub_text = runs_text(ch.get("subscriberCountText"));
        let vc_text = runs_text(ch.get("videoCountText"));
        let (handle, subs) = if sub_text.starts_with('@') {
            (sub_text, vc_text)
        } else {
            (vc_text, sub_text)
        };
        let avatar = last_thumb_url(ch.get("thumbnail").and_then(|t| t.get("thumbnails")));
        let verified = ch
            .get("ownerBadges")
            .and_then(|b| b.as_array())
            .map(|arr| {
                arr.iter().any(|x| {
                    x.get("metadataBadgeRenderer")
                        .and_then(|m| m.get("style"))
                        .and_then(|s| s.as_str())
                        .map(|s| s.contains("VERIFIED"))
                        .unwrap_or(false)
                })
            })
            .unwrap_or(false);
        channels.push(ChannelSearchEntry {
            channel_id: cid,
            title,
            handle,
            subscriber_count_text: subs,
            description: runs_text(ch.get("descriptionSnippet")),
            avatar_url: avatar,
            banner_url: None,
            is_verified: verified,
        });
        if channels.len() >= 10 {
            break;
        }
    }

    let mut seen_v = HashSet::new();
    let mut videos = Vec::new();

    for vr in &video_objs {
        let vid = vr.get("videoId").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        let title = runs_text(vr.get("title"));
        if vid.is_empty() || title.is_empty() || !seen_v.insert(vid.clone()) {
            continue;
        }
        let mut artist = runs_text(vr.get("ownerText").or_else(|| vr.get("shortBylineText")));
        if artist.is_empty() {
            artist = default_artist.to_string();
        }
        let dur_txt = runs_text(vr.get("lengthText"));
        let dur_sec = parse_duration_text(&dur_txt);
        let pub_raw = runs_text(vr.get("publishedTimeText"));
        let is_live = dur_txt.is_empty() && pub_raw.to_ascii_lowercase().contains("watching");
        let published_ago = format_relative_upload_date(
            if pub_raw.is_empty() { None } else { Some(&pub_raw) },
            None,
            is_live,
        );
        let views = runs_text(vr.get("shortViewCountText").or_else(|| vr.get("viewCountText")));
        let thumb = last_thumb_url(vr.get("thumbnail").and_then(|t| t.get("thumbnails")))
            .or_else(|| Some(format!("https://i.ytimg.com/vi/{vid}/hqdefault.jpg")));
        videos.push(SearchResultEntry {
            id: vid.clone(),
            url: format!("https://www.youtube.com/watch?v={vid}"),
            title,
            artist,
            album: String::new(),
            duration_seconds: dur_sec,
            duration_label: format_duration_seconds(dur_sec),
            thumbnail_url: thumb,
            view_count_text: views,
            published_ago,
            is_music: false,
            source: "youtube".into(),
            stream_hint: None,
        });
        if videos.len() >= video_limit {
            break;
        }
    }

    if videos.len() < video_limit {
        for lv in &lockup_objs {
            let vid = lv.get("contentId").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
            let ctype = lv.get("contentType").and_then(|x| x.as_str()).unwrap_or("");
            if vid.is_empty() || (!ctype.is_empty() && !ctype.contains("VIDEO")) || !seen_v.insert(vid.clone()) {
                continue;
            }
            let meta = lv.get("metadata").and_then(|m| m.get("lockupMetadataViewModel"));
            let title = meta
                .and_then(|m| m.get("title"))
                .and_then(|t| t.get("content"))
                .and_then(|c| c.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            if title.is_empty() {
                continue;
            }
            let mut row_texts = Vec::new();
            if let Some(rows) = meta
                .and_then(|m| m.get("metadata"))
                .and_then(|c| c.get("contentMetadataViewModel"))
                .and_then(|c| c.get("metadataRows"))
                .and_then(|r| r.as_array())
            {
                for r in rows {
                    if let Some(parts) = r.get("metadataParts").and_then(|p| p.as_array()) {
                        for p in parts {
                            if let Some(txt) = p.get("text").and_then(|t| t.get("content")).and_then(|s| s.as_str()) {
                                let t = txt.trim();
                                if !t.is_empty() {
                                    row_texts.push(t.to_string());
                                }
                            }
                        }
                    }
                }
            }
            let artist = row_texts.first().cloned().unwrap_or_else(|| default_artist.to_string());
            let mut views = String::new();
            let mut pub_raw = String::new();
            for t in row_texts.iter().skip(1) {
                let low = t.to_ascii_lowercase();
                if low.contains("view") || low.contains("просм") {
                    views = t.clone();
                } else if pub_raw.is_empty() {
                    pub_raw = t.clone();
                }
            }
            let published_ago = format_relative_upload_date(
                if pub_raw.is_empty() { None } else { Some(&pub_raw) },
                None,
                false,
            );
            videos.push(SearchResultEntry {
                id: vid.clone(),
                url: format!("https://www.youtube.com/watch?v={vid}"),
                title,
                artist,
                album: String::new(),
                duration_seconds: 0,
                duration_label: String::new(),
                thumbnail_url: Some(format!("https://i.ytimg.com/vi/{vid}/hqdefault.jpg")),
                view_count_text: views,
                published_ago,
                is_music: false,
                source: "youtube".into(),
                stream_hint: None,
            });
            if videos.len() >= video_limit {
                break;
            }
        }
    }

    YoutubeSearchPage { videos, channels }
}

pub fn parse_ytmusic_search_payload(raw_json: &str, limit: usize) -> Vec<SearchResultEntry> {
    let Ok(root) = serde_json::from_str::<Value>(raw_json) else {
        return Vec::new();
    };
    let mut items = Vec::new();
    fn walk(v: &Value, items: &mut Vec<Value>) {
        if let Some(obj) = v.as_object() {
            if let Some(m) = obj.get("musicResponsiveListItemRenderer") {
                items.push(m.clone());
            }
            for c in obj.values() {
                walk(c, items);
            }
        } else if let Some(arr) = v.as_array() {
            for c in arr {
                walk(c, items);
            }
        }
    }
    walk(&root, &mut items);

    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for item in items {
        let vid = item
            .get("playlistItemData")
            .and_then(|p| p.get("videoId"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        if vid.is_empty() || !seen.insert(vid.clone()) {
            continue;
        }
        let cols = item.get("flexColumns").and_then(|c| c.as_array()).cloned().unwrap_or_default();
        let mut texts = Vec::new();
        for col in cols {
            let t = runs_text(
                col.get("musicResponsiveListItemFlexColumnRenderer")
                    .and_then(|r| r.get("text")),
            );
            texts.push(t);
        }
        let title = texts.first().cloned().unwrap_or_default();
        if title.is_empty() {
            continue;
        }
        let meta = texts.get(1).cloned().unwrap_or_default();
        let mut dur_sec = 0;
        let mut artist = String::new();
        for part in meta.split('•').map(str::trim).filter(|s| !s.is_empty()) {
            let d = parse_duration_text(part);
            if d > 0 && dur_sec == 0 {
                dur_sec = d;
            } else if artist.is_empty()
                && !matches!(
                    part.trim().to_lowercase().as_str(),
                    "song" | "трек" | "песня" | "video" | "видео" | "сингл" | "single" | "эпизод" | "episode"
                )
            {
                artist = part.to_string();
            }
        }
        let plays = texts.get(2).cloned().unwrap_or_default().replace("plays", "прослушиваний");
        let thumb = last_thumb_url(
            item.get("thumbnail")
                .and_then(|t| t.get("musicThumbnailRenderer"))
                .and_then(|m| m.get("thumbnail"))
                .and_then(|t| t.get("thumbnails")),
        )
        .or_else(|| Some(format!("https://i.ytimg.com/vi/{vid}/hqdefault.jpg")));

        out.push(SearchResultEntry {
            id: vid.clone(),
            url: format!("https://music.youtube.com/watch?v={vid}"),
            title,
            artist,
            album: String::new(),
            duration_seconds: dur_sec,
            duration_label: format_duration_seconds(dur_sec),
            thumbnail_url: thumb,
            view_count_text: plays,
            published_ago: String::new(),
            is_music: true,
            source: "ytmusic".into(),
            stream_hint: None,
        });
        if out.len() >= limit {
            break;
        }
    }
    out
}

pub fn parse_channel_browse_payload(raw_json: &str, fallback: &ChannelSearchEntry) -> Option<ChannelProfile> {
    let root = serde_json::from_str::<Value>(raw_json).ok()?;
    let page = parse_youtube_search_payload(raw_json, &fallback.title, 30);

    let mut title = fallback.title.clone();
    let mut avatar = fallback.avatar_url.clone();
    let mut banner = fallback.banner_url.clone();
    let mut verified = fallback.is_verified;

    if let Some(ph) = root
        .get("header")
        .and_then(|h| h.get("pageHeaderRenderer"))
        .and_then(|p| p.get("content"))
        .and_then(|c| c.get("pageHeaderViewModel"))
    {
        if let Some(t) = ph
            .get("title")
            .and_then(|x| x.get("dynamicTextViewModel"))
            .and_then(|d| d.get("text"))
            .and_then(|t| t.get("content"))
            .and_then(|s| s.as_str())
        {
            if !t.trim().is_empty() {
                title = t.trim().to_string();
            }
        }
        if let Some(b) = last_thumb_url(
            ph.get("banner")
                .and_then(|b| b.get("imageBannerViewModel"))
                .and_then(|i| i.get("image"))
                .and_then(|i| i.get("sources")),
        ) {
            banner = Some(b);
        }
        if let Some(a) = last_thumb_url(
            ph.get("image")
                .and_then(|i| i.get("decoratedAvatarViewModel"))
                .and_then(|d| d.get("avatar"))
                .and_then(|a| a.get("avatarViewModel"))
                .and_then(|v| v.get("image"))
                .and_then(|i| i.get("sources")),
        ) {
            avatar = Some(a);
        }
        if let Some(att) = ph
            .get("title")
            .and_then(|x| x.get("dynamicTextViewModel"))
            .and_then(|d| d.get("text"))
            .and_then(|t| t.get("attachmentRuns"))
            .and_then(|a| a.as_array())
        {
            if !att.is_empty() {
                verified = true;
            }
        }
    }

    // Extract popular continuation token
    let mut popular_token = None;
    fn find_pop(v: &Value, tok: &mut Option<String>) {
        if tok.is_some() {
            return;
        }
        if let Some(obj) = v.as_object() {
            if let Some(chip) = obj.get("chipViewModel") {
                let text = chip.get("text").and_then(|t| t.as_str()).unwrap_or("");
                if text.eq_ignore_ascii_case("Popular") || text.eq_ignore_ascii_case("Популярные") {
                    if let Some(t) = chip
                        .get("tapCommand")
                        .and_then(|c| c.get("innertubeCommand"))
                        .and_then(|i| i.get("continuationCommand"))
                        .and_then(|c| c.get("token"))
                        .and_then(|s| s.as_str())
                    {
                        *tok = Some(t.to_string());
                        return;
                    }
                }
            }
            for c in obj.values() {
                find_pop(c, tok);
            }
        } else if let Some(arr) = v.as_array() {
            for c in arr {
                find_pop(c, tok);
            }
        }
    }
    find_pop(&root, &mut popular_token);

    Some(ChannelProfile {
        channel_id: fallback.channel_id.clone(),
        title,
        handle: fallback.handle.clone(),
        subscriber_count_text: fallback.subscriber_count_text.clone(),
        video_count_text: String::new(),
        description: fallback.description.clone(),
        avatar_url: avatar,
        banner_url: banner,
        is_verified: verified,
        latest_videos: page.videos,
        popular_token,
        videos_tab_params: None,
    })
}

async fn post_innertube(endpoint: &str, payload: Value, proxy_setting: &str) -> Result<String, String> {
    let client = build_http_client(proxy_setting, 12)?;
    let mut body = payload;
    body["context"] = json!({
        "client": {
            "clientName": "WEB",
            "clientVersion": "2.20261125.00.00",
            "hl": "en",
            "gl": "US"
        }
    });
    let url = format!("https://www.youtube.com/youtubei/v1/{endpoint}?prettyPrint=false");
    let resp = client
        .post(&url)
        .header("User-Agent", YOUTUBE_WEB_UA)
        .header("Cookie", "SOCS=CAI")
        .json(&body)
        .send()
        .await
        .map_err(|e| format!("YouTube API error: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("YouTube API HTTP {}", resp.status()));
    }
    resp.text().await.map_err(|e| e.to_string())
}

pub async fn post_ytmusic_innertube_with_cookies(
    endpoint: &str,
    payload: Value,
    proxy_setting: &str,
    cookies_file: Option<&str>,
) -> Result<String, String> {
    let client = build_http_client(proxy_setting, 25)?;
    let mut body = payload;
    body["context"] = json!({
        "client": {
            "clientName": "WEB_REMIX",
            "clientVersion": "1.20261125.01.00",
            "hl": "ru",
            "gl": "RU"
        }
    });
    let url = format!("https://music.youtube.com/youtubei/v1/{endpoint}?prettyPrint=false");
    let cookie_hdr = parse_netscape_cookies_header(cookies_file).unwrap_or_else(|| "SOCS=CAI".into());
    for attempt in 0..2 {
        let resp_res = client
            .post(&url)
            .header("User-Agent", YOUTUBE_WEB_UA)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("Accept-Encoding", "identity")
            .header("Cookie", cookie_hdr.as_str())
            .json(&body)
            .send()
            .await;
        match resp_res {
            Ok(resp) => {
                if !resp.status().is_success() {
                    let status = resp.status();
                    if status.is_server_error() && attempt == 0 {
                        tokio::time::sleep(std::time::Duration::from_millis(250)).await;
                        continue;
                    }
                    return Err(format!("YouTube Music API HTTP {status}"));
                }
                match resp.text().await {
                    Ok(txt) => return Ok(txt),
                    Err(e) => {
                        if attempt == 0 {
                            tokio::time::sleep(std::time::Duration::from_millis(250)).await;
                            continue;
                        }
                        return Err(e.to_string());
                    }
                }
            }
            Err(e) => {
                if attempt == 0 {
                    tokio::time::sleep(std::time::Duration::from_millis(250)).await;
                    continue;
                }
                return Err(format!("YouTube Music API error: {e}"));
            }
        }
    }
    Err("YouTube Music API request failed".into())
}

pub async fn post_ytmusic_innertube(
    endpoint: &str,
    payload: Value,
    proxy_setting: &str,
) -> Result<String, String> {
    post_ytmusic_innertube_with_cookies(endpoint, payload, proxy_setting, None).await
}

pub async fn search_youtube_videos(query: &str, proxy_setting: &str) -> Result<YoutubeSearchPage, String> {
    let raw = post_innertube("search", json!({ "query": query }), proxy_setting).await?;
    let page = parse_youtube_search_payload(&raw, "", 24);
    Ok(page)
}

pub async fn search_youtube_authors(query: &str, proxy_setting: &str) -> Result<YoutubeSearchPage, String> {
    let raw = post_innertube(
        "search",
        json!({ "query": query, "params": CHANNEL_SEARCH_PARAMS }),
        proxy_setting,
    )
    .await?;
    let page = parse_youtube_search_payload(&raw, "", 10);
    Ok(YoutubeSearchPage {
        videos: Vec::new(),
        channels: page.channels,
    })
}

pub async fn search_ytmusic(
    query: &str,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
) -> Result<Vec<SearchResultEntry>, String> {
    let client = build_http_client(proxy_setting, 12)?;
    let body = json!({
        "context": {
            "client": {
                "clientName": "WEB_REMIX",
                "clientVersion": "1.20261125.01.00",
                "hl": "en",
                "gl": "US"
            }
        },
        "query": query,
        "params": "EgWKAQIIAWoMEAMQBBAJEAoQBRAV"
    });
    let cookie_hdr = parse_netscape_cookies_header(cookies_file).unwrap_or_else(|| "SOCS=CAI".into());
    if let Ok(resp) = client
        .post("https://music.youtube.com/youtubei/v1/search?prettyPrint=false")
        .header("User-Agent", YOUTUBE_WEB_UA)
        .header("Origin", "https://music.youtube.com")
        .header("Cookie", cookie_hdr)
        .json(&body)
        .send()
        .await
    {
        if resp.status().is_success() {
            if let Ok(raw) = resp.text().await {
                let list = parse_ytmusic_search_payload(&raw, 24);
                if !list.is_empty() {
                    return Ok(list);
                }
            }
        }
    }

    // Fallback via yt-dlp flat search
    let bin = find_ytdlp_bin();
    let mut args = vec![
        "--dump-single-json".into(),
        "--flat-playlist".into(),
        "--no-warnings".into(),
        "--no-check-certificates".into(),
    ];
    append_net_and_runtime_args(&mut args, proxy_setting, cookies_browser, cookies_file);
    args.push(format!("ytsearch15:{query}"));

    let mut cmd = tokio::process::Command::new(&bin);
    configure_hidden_tokio_command(&mut cmd);
    cmd.args(&args);
    let out = crate::runtime_bundle::run_command_with_timeout(
        &mut cmd,
        25,
        "Таймаут поиска yt-dlp",
        "",
    )
    .await?;
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        if !err.is_empty() {
            return Err(friendly_error_hint(&err));
        }
        return Err("Ошибка поиска YT Music (yt-dlp).".into());
    }
    let val: Value = serde_json::from_slice(&out.stdout).unwrap_or(Value::Null);
    let mut results = Vec::new();
    if let Some(entries) = val.get("entries").and_then(|e| e.as_array()) {
        for e in entries {
            let vid = e.get("id").and_then(|v| v.as_str()).unwrap_or("").trim();
            let title = e.get("title").and_then(|v| v.as_str()).unwrap_or("").trim();
            if vid.is_empty() || title.is_empty() {
                continue;
            }
            let dur = e.get("duration").and_then(|v| v.as_f64()).unwrap_or(0.0).round() as u64;
            let artist = e
                .get("artist")
                .or_else(|| e.get("uploader"))
                .or_else(|| e.get("channel"))
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            results.push(SearchResultEntry {
                id: vid.to_string(),
                url: format!("https://music.youtube.com/watch?v={vid}"),
                title: title.to_string(),
                artist,
                album: String::new(),
                duration_seconds: dur,
                duration_label: format_duration_seconds(dur),
                thumbnail_url: Some(format!("https://i.ytimg.com/vi/{vid}/hqdefault.jpg")),
                view_count_text: String::new(),
                published_ago: String::new(),
                is_music: true,
                source: "ytmusic".into(),
                stream_hint: None,
            });
        }
    }
    Ok(results)
}

pub fn extract_youtube_video_id(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let low_trimmed = trimmed.to_ascii_lowercase();
    if ["sc_", "cat_", "sp_", "lib_", "m3u_"]
        .iter()
        .any(|pfx| low_trimmed.starts_with(pfx))
    {
        return None;
    }
    if trimmed.len() == 11 && trimmed.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_') {
        return Some(trimmed.to_string());
    }
    if let Ok(parsed) = url::Url::parse(trimmed) {
        let host = parsed.host_str().unwrap_or("").to_ascii_lowercase();
        let is_yt_host = host == "youtu.be"
            || host == "youtube.com"
            || host.ends_with(".youtube.com")
            || host == "youtube-nocookie.com"
            || host.ends_with(".youtube-nocookie.com");
        if !is_yt_host {
            return None;
        }
        for (k, v) in parsed.query_pairs() {
            if k == "v" && v.len() == 11 {
                return Some(v.to_string());
            }
        }
        if let Some(segs) = parsed.path_segments() {
            let parts: Vec<&str> = segs.filter(|s| !s.is_empty()).collect();
            if parts.len() == 1 && host == "youtu.be" && parts[0].len() == 11 {
                return Some(parts[0].to_string());
            }
            if parts.len() >= 2 && matches!(parts[0], "shorts" | "embed" | "live") && parts[1].len() == 11 {
                return Some(parts[1].to_string());
            }
        }
    }
    None
}

pub fn parse_ytmusic_radio_payload(
    raw: &str,
    exclude_video_id: &str,
    limit: usize,
) -> Vec<SearchResultEntry> {
    let Ok(root) = serde_json::from_str::<Value>(raw) else {
        return Vec::new();
    };
    let mut items = Vec::new();
    fn walk(v: &Value, items: &mut Vec<Value>) {
        if let Some(obj) = v.as_object() {
            if let Some(m) = obj.get("playlistPanelVideoRenderer") {
                items.push(m.clone());
            }
            for c in obj.values() {
                walk(c, items);
            }
        } else if let Some(arr) = v.as_array() {
            for c in arr {
                walk(c, items);
            }
        }
    }
    walk(&root, &mut items);

    let mut out = Vec::new();
    let mut seen = HashSet::new();
    if !exclude_video_id.trim().is_empty() {
        seen.insert(exclude_video_id.trim().to_string());
    }

    for item in items {
        let vid = item
            .get("videoId")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        if vid.is_empty() || !seen.insert(vid.clone()) {
            continue;
        }
        let title = runs_text(item.get("title"));
        if title.is_empty() {
            continue;
        }
        let byline = runs_text(item.get("longBylineText").or_else(|| item.get("shortBylineText")));
        let mut artist = String::new();
        let mut album = String::new();
        for part in byline.split('•').map(str::trim).filter(|s| !s.is_empty()) {
            if parse_duration_text(part) > 0 {
                continue;
            }
            if part.chars().all(|c| c.is_ascii_digit()) && part.len() == 4 {
                continue;
            }
            if artist.is_empty() {
                artist = part.to_string();
            } else if album.is_empty() {
                album = part.to_string();
            }
        }
        let dur_sec = parse_duration_text(&runs_text(item.get("lengthText")));
        let thumb = last_thumb_url(item.pointer("/thumbnail/thumbnails"))
            .or_else(|| Some(format!("https://i.ytimg.com/vi/{vid}/hqdefault.jpg")));

        out.push(SearchResultEntry {
            id: vid.clone(),
            url: format!("https://music.youtube.com/watch?v={vid}"),
            title,
            artist,
            album,
            duration_seconds: dur_sec,
            duration_label: format_duration_seconds(dur_sec),
            thumbnail_url: thumb,
            view_count_text: "Поток (Beta)".into(),
            published_ago: String::new(),
            is_music: true,
            source: "ytmusic".into(),
            stream_hint: None,
        });
        if out.len() >= limit {
            break;
        }
    }
    out
}

fn strip_potok_noise(raw: &str) -> String {
    static BRACKET_RE: OnceLock<Regex> = OnceLock::new();
    let re = BRACKET_RE.get_or_init(|| {
        Regex::new(r"(?i)\s*[\(\[](?:official\s*(?:music\s*)?video|official\s*audio|lyrics?|visualizer|hd|4k|hq|explicit|feat\.?[^)\]]*)[\)\]]").unwrap()
    });
    re.replace_all(raw, " ")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

pub fn clean_potok_seed_query(artist: &str, title: &str) -> String {
    let a_low = artist.trim().to_lowercase();
    let junk_artist = matches!(
        a_low.as_str(),
        "" | "локальная медиатека"
            | "неизвестный исполнитель"
            | "unknown artist"
            | "youtube"
            | "youtube music"
            | "soundcloud"
            | "spotify"
            | "поток"
            | "авто-волна"
    );
    let clean_title = strip_potok_noise(title);
    let clean_artist = if junk_artist {
        String::new()
    } else {
        strip_potok_noise(artist)
    };
    format!("{clean_artist} {clean_title}").trim().to_string()
}

pub fn pick_best_potok_seed_candidate<'a>(
    candidates: &'a [SearchResultEntry],
    target_artist: &str,
    target_title: &str,
    target_dur_secs: u64,
) -> Option<&'a SearchResultEntry> {
    let clean_a = strip_potok_noise(target_artist).to_lowercase();
    let clean_t = strip_potok_noise(target_title).to_lowercase();
    let title_words: Vec<&str> = clean_t
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| w.chars().count() >= 2)
        .collect();
    let artist_words: Vec<&str> = clean_a
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| w.chars().count() >= 2 && *w != "локальная" && *w != "медиатека")
        .collect();

    candidates.iter().max_by_key(|cand| {
        let ct = cand.title.to_lowercase();
        let ca = cand.artist.to_lowercase();
        let ct_tokens: std::collections::HashSet<&str> = ct
            .split(|c: char| !c.is_alphanumeric())
            .filter(|w| !w.is_empty())
            .collect();
        let ca_tokens: std::collections::HashSet<&str> = ca
            .split(|c: char| !c.is_alphanumeric())
            .filter(|w| !w.is_empty())
            .collect();
        let mut score: i64 = 0;
        for w in &title_words {
            if ct_tokens.contains(w) {
                score += 18;
            }
        }
        for w in &artist_words {
            if ca_tokens.contains(w) || ct_tokens.contains(w) {
                score += 22;
            }
        }
        if ct == clean_t {
            score += 25;
        }
        if !clean_a.is_empty() && ca == clean_a {
            score += 25;
        }
        if ct.contains("cover") && !clean_t.contains("cover") {
            score -= 20;
        }
        if ct.contains("remix") && !clean_t.contains("remix") {
            score -= 12;
        }
        if target_dur_secs > 0 && cand.duration_seconds > 0 {
            let diff = target_dur_secs.abs_diff(cand.duration_seconds);
            if diff <= 8 {
                score += 30;
            } else if diff <= 20 {
                score += 10;
            } else if diff > 45 {
                score -= 25;
            }
        }
        score
    })
}

pub async fn fetch_ytmusic_radio_with_cookies(
    video_id: &str,
    proxy_setting: &str,
    cookies_file: Option<&str>,
) -> Result<Vec<SearchResultEntry>, String> {
    let clean_id = extract_youtube_video_id(video_id)
        .unwrap_or_else(|| video_id.trim().to_string());
    if clean_id.is_empty() {
        return Err("Не удалось определить ID трека для Потока.".into());
    }
    let radio_raw = post_ytmusic_innertube_with_cookies(
        "next",
        json!({
            "videoId": clean_id,
            "playlistId": format!("RDAMVM{clean_id}"),
            "isAudioOnly": true
        }),
        proxy_setting,
        cookies_file,
    )
    .await?;
    let mut tracks = parse_ytmusic_radio_payload(&radio_raw, &clean_id, 24);
    if tracks.is_empty() {
        let fallback_raw = post_ytmusic_innertube_with_cookies(
            "next",
            json!({
                "videoId": clean_id,
                "isAudioOnly": true
            }),
            proxy_setting,
            cookies_file,
        )
        .await?;
        tracks = parse_ytmusic_radio_payload(&fallback_raw, &clean_id, 24);
    }
    Ok(tracks)
}

#[allow(dead_code)]
pub async fn fetch_ytmusic_radio(
    video_id: &str,
    proxy_setting: &str,
) -> Result<Vec<SearchResultEntry>, String> {
    fetch_ytmusic_radio_with_cookies(video_id, proxy_setting, None).await
}

pub async fn fetch_channel_profile(channel: &ChannelSearchEntry, proxy_setting: &str) -> Result<ChannelProfile, String> {
    let raw = post_innertube(
        "browse",
        json!({ "browseId": channel.channel_id, "params": DEFAULT_CHANNEL_VIDEOS_PARAMS }),
        proxy_setting,
    )
    .await?;
    parse_channel_browse_payload(&raw, channel).ok_or_else(|| "Не удалось загрузить профиль канала.".to_string())
}

pub async fn fetch_channel_popular(token: &str, channel_title: &str, proxy_setting: &str) -> Result<Vec<SearchResultEntry>, String> {
    let raw = post_innertube("browse", json!({ "continuation": token }), proxy_setting).await?;
    Ok(parse_youtube_search_payload(&raw, channel_title, 30).videos)
}

pub fn find_new_videos_since(
    latest: &[SearchResultEntry],
    last_seen_id: Option<&str>,
    max_items: usize,
) -> Vec<SearchResultEntry> {
    let Some(seen_id) = last_seen_id.map(str::trim).filter(|s| !s.is_empty()) else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for v in latest {
        if v.id == seen_id {
            break;
        }
        out.push(v.clone());
        if out.len() >= max_items {
            break;
        }
    }
    out
}

fn extract_http_headers(obj: &Value, fallback: &HashMap<String, String>) -> HashMap<String, String> {
    let mut map = fallback.clone();
    if let Some(hdrs) = obj.get("http_headers").and_then(|h| h.as_object()) {
        for (k, v) in hdrs {
            let kl = k.trim().to_ascii_lowercase();
            if !kl.is_empty()
                && !matches!(
                    kl.as_str(),
                    "host"
                        | "connection"
                        | "range"
                        | "content-length"
                        | "accept-encoding"
                        | "transfer-encoding"
                        | "te"
                        | "keep-alive"
                )
            {
                if let Some(vs) = v.as_str() {
                    if !vs.trim().is_empty() {
                        map.insert(k.trim().to_string(), vs.trim().to_string());
                    }
                }
            }
        }
    }
    map
}

pub fn parse_direct_stream_bundle(raw_json: &str, is_audio_only: bool) -> Option<ResolvedStreamBundle> {
    let root: Value = serde_json::from_str(raw_json).ok()?;
    let root_headers = extract_http_headers(&root, &HashMap::new());
    let root_ua = root_headers.get("User-Agent").cloned();

    if let Some(req_fmts) = root.get("requested_formats").and_then(|r| r.as_array()) {
        if !req_fmts.is_empty() {
            if is_audio_only {
                let af = req_fmts
                    .iter()
                    .rev()
                    .find(|f| {
                        f.get("url").and_then(|u| u.as_str()).map(|s| s.starts_with("http")).unwrap_or(false)
                            && !matches!(f.get("acodec").and_then(|a| a.as_str()), None | Some("") | Some("none"))
                    })
                    .or_else(|| {
                        req_fmts.iter().rev().find(|f| {
                            f.get("url").and_then(|u| u.as_str()).map(|s| s.starts_with("http")).unwrap_or(false)
                        })
                    });
                if let Some(f) = af {
                    let h = extract_http_headers(f, &root_headers);
                    return Some(ResolvedStreamBundle {
                        stream_url: f["url"].as_str()?.trim().to_string(),
                        audio_stream_url: None,
                        user_agent: h.get("User-Agent").cloned().or(root_ua),
                        height: None,
                        fps: None,
                        headers: h,
                        audio_headers: HashMap::new(),
                    });
                }
            } else {
                let vf = req_fmts.iter().find(|f| {
                    f.get("url").and_then(|u| u.as_str()).map(|s| s.starts_with("http")).unwrap_or(false)
                        && !matches!(f.get("vcodec").and_then(|v| v.as_str()), None | Some("") | Some("none"))
                });
                if let Some(v) = vf {
                    let vurl = v["url"].as_str()?.trim().to_string();
                    let af = req_fmts.iter().find(|f| {
                        f.get("url").and_then(|u| u.as_str()).map(|s| s.starts_with("http") && s != vurl).unwrap_or(false)
                            && !matches!(f.get("acodec").and_then(|a| a.as_str()), None | Some("") | Some("none"))
                    });
                    let vh = extract_http_headers(v, &root_headers);
                    let (aurl, ah) = if let Some(a) = af {
                        (
                            Some(a["url"].as_str()?.trim().to_string()),
                            extract_http_headers(a, &root_headers),
                        )
                    } else {
                        (None, HashMap::new())
                    };
                    return Some(ResolvedStreamBundle {
                        stream_url: vurl,
                        audio_stream_url: aurl,
                        user_agent: vh.get("User-Agent").cloned().or(root_ua),
                        height: v.get("height").and_then(|x| x.as_u64()).map(|x| x as u32),
                        fps: v.get("fps").and_then(|x| x.as_f64()),
                        headers: vh,
                        audio_headers: ah,
                    });
                }
            }
        }
    }

    if let Some(top_url) = root.get("url").and_then(|u| u.as_str()).map(str::trim).filter(|s| s.starts_with("http")) {
        return Some(ResolvedStreamBundle {
            stream_url: top_url.to_string(),
            audio_stream_url: None,
            user_agent: root_ua,
            height: root.get("height").and_then(|x| x.as_u64()).map(|x| x as u32),
            fps: root.get("fps").and_then(|x| x.as_f64()),
            headers: root_headers,
            audio_headers: HashMap::new(),
        });
    }

    None
}

fn should_retry_youtube_fallback_client(url: &str, po_token: Option<&str>, err: &str) -> bool {
    if po_token.map(str::trim).filter(|s| !s.is_empty()).is_some() {
        return false;
    }
    let low_url = url.to_ascii_lowercase();
    if !low_url.contains("youtube.com") && !low_url.contains("youtu.be") {
        return false;
    }
    let low_err = err.to_ascii_lowercase();
    low_err.contains("not a bot")
        || low_err.contains("sign in to confirm")
        || low_err.contains("needs to be reloaded")
        || low_err.contains("http error 403")
}

pub async fn resolve_online_streams_with_options(
    url: &str,
    is_audio_only: bool,
    max_video_height: Option<u32>,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
    po_token: Option<&str>,
) -> Result<ResolvedStreamBundle, String> {
    let bin = find_ytdlp_bin();
    let fmt_selector = if is_audio_only {
        "bestaudio[ext=m4a]/bestaudio/best".to_string()
    } else if let Some(h) = max_video_height.filter(|h| *h > 0 && *h < 4320) {
        format!(
            "bestvideo[height<={h}][vcodec^=avc1]+bestaudio[ext=m4a]/bestvideo[height<={h}][vcodec!*=av01]+bestaudio/best[height<={h}]/best"
        )
    } else {
        "bestvideo[vcodec^=avc1]+bestaudio[ext=m4a]/bestvideo[vcodec!*=av01]+bestaudio/best".to_string()
    };

    let trimmed_url = url.trim();
    if !(trimmed_url.starts_with("http://") || trimmed_url.starts_with("https://")) {
        return Err("Некорректная ссылка потока.".into());
    }

    for attempt in 0..2 {
        let mut args = vec![
            "--dump-single-json".into(),
            "--no-playlist".into(),
            "--no-warnings".into(),
            "-f".into(),
            fmt_selector.clone(),
        ];
        append_net_and_runtime_args(&mut args, proxy_setting, cookies_browser, cookies_file);
        if let Some(pot) = po_token.map(str::trim).filter(|s| !s.is_empty()) {
            let formatted = crate::downloader::format_po_token_arg(pot);
            args.extend(["--extractor-args".into(), format!("youtube:po_token={formatted}")]);
        } else if attempt == 1 {
            args.extend([
                "--extractor-args".into(),
                "youtube:player_client=tv_simply,web_embedded,web".into(),
            ]);
        }
        args.push("--".into());
        args.push(trimmed_url.to_string());

        let mut cmd = tokio::process::Command::new(&bin);
        configure_hidden_tokio_command(&mut cmd);
        cmd.args(&args);
        let out = crate::runtime_bundle::run_command_with_timeout(
            &mut cmd,
            25,
            "Таймаут получения потока",
            "Ошибка yt-dlp: ",
        )
        .await?;
        if !out.status.success() {
            let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
            if attempt == 0 && should_retry_youtube_fallback_client(url, po_token, &err) {
                continue;
            }
            return Err(if err.is_empty() { "Не удалось получить поток".into() } else { err });
        }
        let raw = String::from_utf8_lossy(&out.stdout);
        return parse_direct_stream_bundle(&raw, is_audio_only)
            .ok_or_else(|| "Не найден совместимый поток для воспроизведения.".to_string());
    }
    Err("Не удалось получить поток".into())
}

pub async fn resolve_online_streams(
    url: &str,
    is_audio_only: bool,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
) -> Result<ResolvedStreamBundle, String> {
    resolve_online_streams_with_options(
        url,
        is_audio_only,
        if is_audio_only { None } else { Some(1080) },
        proxy_setting,
        cookies_browser,
        cookies_file,
        None,
    )
    .await
}

pub async fn test_network_proxy_connection(proxy_setting: &str) -> Result<String, String> {
    let client = build_http_client(proxy_setting, 8)?;
    let started = std::time::Instant::now();
    let resp = client
        .get("https://music.youtube.com/generate_204")
        .header("User-Agent", YOUTUBE_WEB_UA)
        .send()
        .await
        .map_err(|e| format!("Нет связи с YouTube Music: {e}"))?;
    let ms = started.elapsed().as_millis();
    Ok(format!("Соединение с YouTube Music ОК (HTTP {}, {ms} мс)", resp.status().as_u16()))
}

pub fn parse_semver(raw: &str) -> (u64, u64, u64, bool, String) {
    let mut cleaned = raw.trim().trim_start_matches(['v', 'V']);
    if let Some(s) = cleaned.strip_suffix("-demo") {
        cleaned = s;
    }
    let (core, pre) = cleaned.split_once('-').unwrap_or((cleaned, ""));
    let mut nums = core
        .split('.')
        .map(|s| s.parse::<u64>().unwrap_or(0))
        .collect::<Vec<_>>();
    while nums.len() < 3 {
        nums.push(0);
    }
    (nums[0], nums[1], nums[2], !pre.trim().is_empty(), pre.trim().to_ascii_lowercase())
}

pub fn is_remote_newer(current: &str, remote: &str) -> bool {
    let (cm, cn, cp, cpre, cl) = parse_semver(current);
    let (rm, rn, rp, rpre, rl) = parse_semver(remote);
    if (rm, rn, rp) != (cm, cn, cp) {
        return (rm, rn, rp) > (cm, cn, cp);
    }
    if cpre != rpre {
        return !rpre;
    }
    rl > cl
}

pub fn extract_platform_release_version(
    platform_label: &str,
    tag_name: &str,
    release_name: &str,
    notes: &str,
) -> String {
    let esc_lbl = regex::escape(platform_label);
    let ver_pat = r"v?(\d+\.\d+\.\d+(?:-[0-9a-zA-Z.-]+)?)";
    let title_re = Regex::new(&format!(r"(?i)\b{esc_lbl}\s+{ver_pat}")).unwrap();
    if let Some(cap) = title_re.captures(release_name) {
        return format!("v{}", &cap[1]);
    }
    let notes_structured_re = Regex::new(&format!(
        r"(?im)(?:^|[(\[:|•#>*\-])\s*\**\b{esc_lbl}\b(?:\s*\([^)\r\n]*\))?[:\s*\-]*{ver_pat}"
    ))
    .unwrap();
    if let Some(cap) = notes_structured_re.captures(notes) {
        return format!("v{}", &cap[1]);
    }
    tag_name.to_string()
}

pub async fn check_latest_github_release(
    current_version: &str,
    repo_slug: &str,
    proxy_setting: &str,
) -> Result<ReleaseUpdateInfo, String> {
    let client = build_http_client(proxy_setting, 12)?;
    let api_url = format!("https://api.github.com/repos/{repo_slug}/releases/latest");
    if let Ok(resp) = client
        .get(&api_url)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .send()
        .await
    {
        if resp.status().is_success() {
            if let Ok(root) = resp.json::<Value>().await {
                if let Some(tag) = root.get("tag_name").and_then(|t| t.as_str()).map(str::trim).filter(|s| !s.is_empty()) {
                    let name = root.get("name").and_then(|v| v.as_str()).unwrap_or(tag).trim().to_string();
                    let notes = root.get("body").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
                    let html_url = root.get("html_url").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
                    let assets = root.get("assets").and_then(|v| v.as_array()).cloned().unwrap_or_default();
                    let picked = assets
                        .iter()
                        .find(|a| {
                            a.get("name")
                                .and_then(|n| n.as_str())
                                .map(|s| s.eq_ignore_ascii_case("YT.Downloader.exe"))
                                .unwrap_or(false)
                        })
                        .or_else(|| {
                            assets.iter().find(|a| {
                                a.get("name")
                                    .and_then(|n| n.as_str())
                                    .map(|s| s.to_ascii_lowercase().ends_with(".exe"))
                                    .unwrap_or(false)
                            })
                        });
                    let eff_tag = extract_platform_release_version("Desktop", tag, &name, &notes);
                    return Ok(ReleaseUpdateInfo {
                        tag_name: eff_tag.clone(),
                        release_name: name,
                        notes,
                        html_url,
                        asset_url: picked.and_then(|a| a.get("browser_download_url")).and_then(|u| u.as_str()).map(str::to_string),
                        asset_name: picked.and_then(|a| a.get("name")).and_then(|u| u.as_str()).map(str::to_string),
                        asset_digest: picked.and_then(|a| a.get("digest")).and_then(|u| u.as_str()).map(str::to_string),
                        asset_size_bytes: picked.and_then(|a| a.get("size")).and_then(|u| u.as_u64()).unwrap_or(0),
                        is_newer_than_current: is_remote_newer(current_version, &eff_tag),
                    });
                }
            }
        }
    }

    let web_url = format!("https://github.com/{repo_slug}/releases/latest");
    let resp = client.get(&web_url).send().await.map_err(|e| format!("GitHub check error: {e}"))?;
    let final_url = resp.url().to_string();
    let page_html = resp.text().await.unwrap_or_default();
    let idx = final_url
        .to_ascii_lowercase()
        .find("/releases/tag/")
        .ok_or_else(|| "Не удалось определить последний релиз на GitHub (приватный или недоступен).".to_string())?;
    let tag = final_url[idx + "/releases/tag/".len()..]
        .split(['?', '#'])
        .next()
        .unwrap_or("")
        .trim_matches('/')
        .to_string();

    let title_re = Regex::new(r"(?is)<title>(.*?)</title>").unwrap();
    let release_name = title_re
        .captures(&page_html)
        .map(|c| {
            c[1].replace("&amp;", "&")
                .replace("&quot;", "\"")
                .trim()
                .strip_suffix(" · Pontropy/yt-downloader · GitHub")
                .unwrap_or(c[1].replace("&amp;", "&").trim())
                .to_string()
        })
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| format!("Release {tag}"));
    let eff_tag = extract_platform_release_version("Desktop", &tag, &release_name, &release_name);

    let mut asset_url: Option<String> = None;
    let mut asset_name: Option<String> = None;
    let assets_url = format!("https://github.com/{repo_slug}/releases/expanded_assets/{tag}");
    if let Ok(ar) = client.get(&assets_url).send().await {
        if ar.status().is_success() {
            if let Ok(assets_html) = ar.text().await {
                let exe_re = Regex::new(r#"(?i)href="([^"]+/releases/download/[^"]+\.exe)""#).unwrap();
                let mut picked_href: Option<String> = None;
                for cap in exe_re.captures_iter(&assets_html) {
                    let href = cap[1].trim().to_string();
                    let is_primary = href.to_ascii_lowercase().ends_with("/yt.downloader.exe");
                    if picked_href.is_none() || is_primary {
                        picked_href = Some(href);
                        if is_primary {
                            break;
                        }
                    }
                }
                if let Some(href) = picked_href {
                    let full = if href.starts_with("http") {
                        href
                    } else {
                        format!("https://github.com{href}")
                    };
                    asset_name = full.rsplit('/').next().map(str::to_string);
                    asset_url = Some(full);
                }
            }
        }
    }

    Ok(ReleaseUpdateInfo {
        tag_name: eff_tag.clone(),
        release_name,
        notes: String::new(),
        html_url: final_url,
        asset_url,
        asset_name,
        asset_size_bytes: 0,
        asset_digest: None,
        is_newer_than_current: is_remote_newer(current_version, &eff_tag),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_relative_dates_and_semver() {
        assert_eq!(
            format_relative_upload_date(Some("3 days ago"), None, false),
            "3 дн. назад"
        );
        assert_eq!(
            format_relative_upload_date(Some("1 year ago"), None, false),
            "1 год назад"
        );
        assert_eq!(format_relative_upload_date(None, None, true), "В эфире");
        assert!(is_remote_newer("2.0.1", "v3.0.0"));
        assert!(!is_remote_newer("3.0.0", "v2.0.1"));
        let ext = extract_platform_release_version(
            "Desktop",
            "v1.0.0",
            "YT Downloader — Desktop v1.0.0 & Android v0.4.0",
            "",
        );
        assert_eq!(ext, "v1.0.0");
        assert!(!is_remote_newer("1.0.0", &ext));
        let ext_v101 = extract_platform_release_version(
            "Desktop",
            "v1.0.1",
            "YT Downloader — Desktop v1.0.1 & Android v0.4.0",
            "",
        );
        assert_eq!(ext_v101, "v1.0.1");
        assert!(is_remote_newer("1.0.0", &ext_v101));
        assert!(!is_remote_newer("1.0.1", &ext_v101));
    }

    #[test]
    fn extract_platform_release_version_separates_desktop_and_android_v130() {
        let ext = extract_platform_release_version(
            "Desktop",
            "v1.3.0",
            "YT Downloader — Desktop v1.3.0 & Android v0.7.0",
            "Поток (Beta) + cover sync",
        );
        assert_eq!(ext, "v1.3.0");
        assert!(is_remote_newer("1.2.0", &ext));
        assert!(!is_remote_newer("1.3.0", &ext));
        assert!(!is_remote_newer("1.4.0", &ext));

        let from_body = extract_platform_release_version(
            "Desktop",
            "v1.3.0",
            "Android v0.7.0 release",
            "Windows build: Desktop v1.3.2",
        );
        assert_eq!(from_body, "v1.3.2");
    }

    #[tokio::test]
    #[ignore = "requires live internet access"]
    async fn live_github_updater_smoke() {
        let info = check_latest_github_release("0.1.0", DEFAULT_DESKTOP_REPO_SLUG, "auto")
            .await
            .expect("Failed to check Pontropy/yt-downloader release");
        println!(
            "[LIVE OTA] tag={} name='{}' asset={:?} url={:?} newer={}",
            info.tag_name, info.release_name, info.asset_name, info.asset_url, info.is_newer_than_current
        );
        assert!(info.tag_name.starts_with('v'));
        assert!(is_remote_newer("0.1.0", &info.tag_name));
        assert!(!is_remote_newer("99.0.0", &info.tag_name));
        assert_eq!(info.asset_name.as_deref(), Some("YT.Downloader.exe"));
        assert!(info.is_newer_than_current);
    }

    #[test]
    fn parses_ytmusic_payload_cleanly() {
        let raw = r#"{
          "contents": [{
            "musicResponsiveListItemRenderer": {
              "playlistItemData": {"videoId": "song123"},
              "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Midnight Drift"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "ArtistX • 3:45"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "1.2M plays"}]}}}
              ]
            }
          }]
        }"#;
        let items = parse_ytmusic_search_payload(raw, 10);
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].id, "song123");
        assert_eq!(items[0].artist, "ArtistX");
        assert_eq!(items[0].duration_seconds, 225);
        assert_eq!(items[0].source, "ytmusic");
    }

    #[test]
    fn parses_ytmusic_next_radio_payload() {
        let raw = r#"{
          "contents": {
            "singleColumnMusicWatchNextResultsRenderer": {
              "tabbedRenderer": {
                "watchNextTabbedResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "musicQueueRenderer": {
                          "content": {
                            "playlistPanelRenderer": {
                              "contents": [
                                {"playlistPanelVideoRenderer": {"videoId": "seed1111111", "title": {"runs": [{"text": "Seed Song"}]}, "longBylineText": {"runs": [{"text": "Artist A • Album A • 2024"}]}, "lengthText": {"runs": [{"text": "2:30"}]}}},
                                {"playlistPanelVideoRenderer": {"videoId": "next2222222", "title": {"runs": [{"text": "Wave Track"}]}, "longBylineText": {"runs": [{"text": "Artist B • Night LP • 3:12"}]}, "lengthText": {"runs": [{"text": "3:12"}]}}}
                              ]
                            }
                          }
                        }
                      }
                    }
                  }]
                }
              }
            }
          }
        }"#;
        let out = parse_ytmusic_radio_payload(raw, "seed1111111", 10);
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].id, "next2222222");
        assert_eq!(out[0].title, "Wave Track");
        assert_eq!(out[0].artist, "Artist B");
        assert_eq!(out[0].album, "Night LP");
        assert_eq!(out[0].duration_seconds, 192);
    }

    #[test]
    fn cleans_potok_junk_artist_and_picks_best_scored_candidate() {
        assert_eq!(clean_potok_seed_query("Локальная медиатека", "Night Drive (Official Video)"), "Night Drive");
        assert_eq!(clean_potok_seed_query("Daft Punk", "Get Lucky [Lyrics]"), "Daft Punk Get Lucky");
        let list = vec![
            SearchResultEntry {
                id: "1".into(),
                url: "https://music.youtube.com/watch?v=1".into(),
                title: "Track (Remix Edition)".into(),
                artist: "Other".into(),
                album: String::new(),
                duration_seconds: 300,
                duration_label: String::new(),
                thumbnail_url: None,
                view_count_text: String::new(),
                published_ago: String::new(),
                is_music: true,
                source: "ytmusic".into(),
                stream_hint: None,
            },
            SearchResultEntry {
                id: "2".into(),
                url: "https://music.youtube.com/watch?v=2".into(),
                title: "Midnight City".into(),
                artist: "M83".into(),
                album: String::new(),
                duration_seconds: 243,
                duration_label: String::new(),
                thumbnail_url: None,
                view_count_text: String::new(),
                published_ago: String::new(),
                is_music: true,
                source: "ytmusic".into(),
                stream_hint: None,
            },
        ];
        let best = pick_best_potok_seed_candidate(&list, "M83", "Midnight City", 240).unwrap();
        assert_eq!(best.id, "2");
    }

    #[tokio::test]
    #[ignore = "requires live internet access"]
    async fn live_ytmusic_radio_wave_smoke() {
        let tracks = fetch_ytmusic_radio("https://music.youtube.com/watch?v=dQw4w9WgXcQ", "auto")
            .await
            .expect("Live fetch_ytmusic_radio failed");
        println!("[LIVE WAVE] count={} first={:?}", tracks.len(), tracks.first().map(|t| (&t.title, &t.artist, &t.id)));
        assert!(!tracks.is_empty(), "Expected live YT Music Wave radio tracks, got 0");
    }

    #[test]
    fn extract_platform_release_version_ignores_prose_mentions_in_body() {
        let ext = extract_platform_release_version(
            "Desktop",
            "v1.3.2",
            "Release v1.3.2",
            "Fixes regression introduced in Desktop v1.3.1 when scanning FLAC.\n- Desktop: v1.3.2\n- Android: v0.7.2",
        );
        assert_eq!(ext, "v1.3.2");
    }

    #[test]
    fn should_retry_youtube_fallback_client_respects_url_token_and_error() {
        assert!(should_retry_youtube_fallback_client(
            "https://music.youtube.com/watch?v=lYBUbBu4W08",
            None,
            "ERROR: [youtube] lYBUbBu4W08: Sign in to confirm you're not a bot",
        ));
        assert!(!should_retry_youtube_fallback_client(
            "https://music.youtube.com/watch?v=lYBUbBu4W08",
            Some("web.gvs+abc"),
            "Sign in to confirm you're not a bot",
        ));
        assert!(!should_retry_youtube_fallback_client(
            "https://soundcloud.com/a/b",
            None,
            "HTTP Error 403",
        ));
    }

    #[test]
    fn ytmusic_search_parser_ignores_russian_song_type_badge() {
        let raw = r#"{
          "contents": [{
            "musicResponsiveListItemRenderer": {
              "playlistItemData": {"videoId": "dQw4w9WgXcQ"},
              "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Never Gonna Give You Up"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Песня • Rick Astley • 3:33"}]}}}
              ]
            }
          }]
        }"#;
        let out = parse_ytmusic_search_payload(raw, 10);
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].artist, "Rick Astley");
        assert_eq!(out[0].duration_seconds, 213);
    }

    #[tokio::test]
    async fn resolve_online_streams_rejects_flag_like_non_http_url() {
        let err = resolve_online_streams_with_options(
            "--config-locations=/etc/passwd",
            true,
            None,
            "direct",
            "none",
            None,
            None,
        )
        .await
        .expect_err("flag-like URL must be rejected");
        assert!(err.contains("Некорректная ссылка"), "err: {err}");
    }

    #[test]
    fn relative_date_handles_capitalized_cyrillic() {
        assert_eq!(
            format_relative_upload_date(Some("2 Года назад"), None, false),
            "2 года назад"
        );
        assert_eq!(
            format_relative_upload_date(Some("5 Дней назад"), None, false),
            "5 дн. назад"
        );
    }
}
