use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::sync::OnceLock;

use crate::presets::build_http_client;
use crate::soundcloud::search_soundcloud;
use crate::spotify::{
    fetch_spotify_collection, search_spotify_catalog, SpotifyCollection,
};
use crate::youtube::{
    parse_duration_text, post_ytmusic_innertube, post_ytmusic_innertube_with_cookies, search_ytmusic,
    SearchResultEntry,
};

const YTM_ARTISTS_PARAMS: &str = "EgWKAQIgAWoMEAMQBBAJEAoQBRAV";
const YTM_ALBUMS_PARAMS: &str = "EgWKAQIYAWoMEAMQBBAJEAoQBRAV";

fn default_ytm_source() -> String {
    "ytmusic".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MusicArtistSummary {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub subtitle: String,
    #[serde(default)]
    pub monthly_listeners_text: String,
    #[serde(default)]
    pub subscriber_count_text: String,
    #[serde(default)]
    pub avatar_url: Option<String>,
    #[serde(default)]
    pub banner_url: Option<String>,
    #[serde(default)]
    pub spotify_url: Option<String>,
    #[serde(default = "default_ytm_source")]
    pub source: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MusicAlbumSummary {
    pub id: String,
    pub browse_id: String,
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub year_text: String,
    #[serde(default)]
    pub track_count_text: String,
    #[serde(default)]
    pub thumbnail_url: Option<String>,
    #[serde(default)]
    pub is_single_or_ep: bool,
    #[serde(default)]
    pub url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MusicArtistProfile {
    pub summary: MusicArtistSummary,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub popular_tracks: Vec<SearchResultEntry>,
    #[serde(default)]
    pub latest_tracks: Vec<SearchResultEntry>,
    #[serde(default)]
    pub latest_releases: Vec<MusicAlbumSummary>,
    #[serde(default)]
    pub albums: Vec<MusicAlbumSummary>,
    #[serde(default)]
    pub deezer_fans_text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MusicAlbumProfile {
    pub summary: MusicAlbumSummary,
    #[serde(default)]
    pub tracks: Vec<SearchResultEntry>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct MusicSearchPage {
    pub artists: Vec<MusicArtistSummary>,
    pub albums: Vec<MusicAlbumSummary>,
    pub tracks: Vec<SearchResultEntry>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VerifiedTrackSource {
    pub platform: String,
    pub quality_badge: String,
    pub match_score: u32,
    pub entry: SearchResultEntry,
}

#[derive(Debug)]
pub(crate) struct ParsedArtistBrowse {
    pub profile: MusicArtistProfile,
    pub top_songs_playlist_id: Option<String>,
}

struct DeezerArtistInfo {
    avatar_url: Option<String>,
    fans_label: String,
}

fn clean_spaces(raw: &str) -> String {
    raw.replace('\u{00a0}', " ").trim().to_string()
}

fn extract_runs_or_simple(val: Option<&Value>) -> String {
    let Some(v) = val else {
        return String::new();
    };
    if let Some(s) = v.get("simpleText").and_then(|x| x.as_str()) {
        if !s.trim().is_empty() {
            return clean_spaces(s);
        }
    }
    if let Some(runs) = v.get("runs").and_then(|x| x.as_array()) {
        let joined: String = runs
            .iter()
            .filter_map(|r| r.get("text").and_then(|t| t.as_str()))
            .collect();
        return clean_spaces(&joined);
    }
    String::new()
}

fn upscale_ytm_image(url: Option<&str>) -> Option<String> {
    let u = url?.trim();
    if u.is_empty() {
        return None;
    }
    static SIZE_RE: OnceLock<Regex> = OnceLock::new();
    let re = SIZE_RE.get_or_init(|| Regex::new(r"=w\d+-h\d+").unwrap());
    let normalized = if u.starts_with("//") {
        format!("https:{u}")
    } else {
        u.to_string()
    };
    Some(
        re.replace(&normalized, "=w720-h720")
            .replace("=s120", "=s720"),
    )
}

fn extract_ytm_thumb_list(elem: Option<&Value>) -> Vec<String> {
    let Some(obj) = elem.and_then(|v| v.as_object()) else {
        return Vec::new();
    };
    let arr = obj
        .get("musicThumbnailRenderer")
        .and_then(|m| m.get("thumbnail"))
        .and_then(|t| t.get("thumbnails"))
        .or_else(|| obj.get("thumbnails"))
        .and_then(|a| a.as_array());
    let Some(list) = arr else {
        return Vec::new();
    };
    list.iter()
        .filter_map(|item| item.get("url").and_then(|u| u.as_str()))
        .filter_map(|s| {
            let trimmed = s.trim();
            if trimmed.is_empty() {
                None
            } else if trimmed.starts_with("//") {
                Some(format!("https:{trimmed}"))
            } else {
                Some(trimmed.to_string())
            }
        })
        .collect()
}

fn extract_ytm_thumb(elem: Option<&Value>) -> Option<String> {
    extract_ytm_thumb_list(elem)
        .last()
        .and_then(|u| upscale_ytm_image(Some(u)))
}

fn flex_col_texts(item: &Value) -> Vec<String> {
    item.get("flexColumns")
        .and_then(|c| c.as_array())
        .map(|arr| {
            arr.iter()
                .map(|col| {
                    let text_val = col
                        .get("musicResponsiveListItemFlexColumnRenderer")
                        .and_then(|r| r.get("text"));
                    extract_runs_or_simple(text_val)
                })
                .collect()
        })
        .unwrap_or_default()
}

fn split_stats_tokens(subtitle: &str) -> (String, String) {
    let mut listeners = String::new();
    let mut subs = String::new();
    for raw in subtitle.split('•') {
        let part = clean_spaces(raw);
        if part.is_empty() {
            continue;
        }
        let low = part.to_lowercase();
        if (low.contains("слуш") || low.contains("listener")) && listeners.is_empty() {
            listeners = part;
        } else if (low.contains("подпис") || low.contains("subscrib")) && subs.is_empty() {
            subs = part;
        }
    }
    (listeners, subs)
}

fn year_regex() -> &'static Regex {
    static YEAR_RE: OnceLock<Regex> = OnceLock::new();
    YEAR_RE.get_or_init(|| Regex::new(r"\b(19\d{2}|20\d{2})\b").unwrap())
}

fn is_release_kind_token(tok: &str) -> bool {
    matches!(
        tok.trim().to_lowercase().as_str(),
        "альбом" | "album" | "ep" | "сингл" | "single"
    )
}

fn parse_music_card_artist(card: &Value) -> Option<MusicArtistSummary> {
    let target_browse = card
        .get("onTap")
        .and_then(|o| o.get("browseEndpoint"))
        .and_then(|b| b.get("browseId"))
        .and_then(|s| s.as_str())
        .map(str::to_string)
        .or_else(|| {
            card.get("title")
                .and_then(|t| t.get("runs"))
                .and_then(|r| r.as_array())
                .and_then(|arr| arr.first())
                .and_then(|f| f.get("navigationEndpoint"))
                .and_then(|n| n.get("browseEndpoint"))
                .and_then(|b| b.get("browseId"))
                .and_then(|s| s.as_str())
                .map(str::to_string)
        })
        .unwrap_or_default();
    if !target_browse.starts_with("UC") {
        return None;
    }
    let name = extract_runs_or_simple(card.get("title"));
    if name.is_empty() {
        return None;
    }
    let subtitle = extract_runs_or_simple(card.get("subtitle"));
    let avatar = extract_ytm_thumb(card.get("thumbnail"));
    let banner = upscale_ytm_image(avatar.as_deref());
    let (monthly_listeners_text, subscriber_count_text) = split_stats_tokens(&subtitle);
    Some(MusicArtistSummary {
        id: target_browse,
        name,
        subtitle,
        monthly_listeners_text,
        subscriber_count_text,
        avatar_url: avatar,
        banner_url: banner,
        spotify_url: None,
        source: "ytmusic".to_string(),
    })
}

fn parse_music_artist_list_item(item: &Value, browse_id: &str) -> Option<MusicArtistSummary> {
    if browse_id.trim().is_empty() {
        return None;
    }
    let cols = flex_col_texts(item);
    let name = cols.first()?.trim().to_string();
    if name.is_empty() {
        return None;
    }
    let subtitle = cols.get(1).cloned().unwrap_or_default();
    let thumb = extract_ytm_thumb(item.get("thumbnail"));
    let banner = upscale_ytm_image(thumb.as_deref());
    let (monthly_listeners_text, subscriber_count_text) = split_stats_tokens(&subtitle);
    Some(MusicArtistSummary {
        id: browse_id.to_string(),
        name,
        subtitle,
        monthly_listeners_text,
        subscriber_count_text,
        avatar_url: thumb,
        banner_url: banner,
        spotify_url: None,
        source: "ytmusic".to_string(),
    })
}

fn parse_music_album_list_item(item: &Value, browse_id: &str) -> Option<MusicAlbumSummary> {
    if browse_id.trim().is_empty() {
        return None;
    }
    let cols = flex_col_texts(item);
    let title = cols.first()?.trim().to_string();
    if title.is_empty() {
        return None;
    }
    let meta = cols.get(1).cloned().unwrap_or_default();
    let parts: Vec<String> = meta
        .split('•')
        .map(clean_spaces)
        .filter(|s| !s.is_empty())
        .collect();
    let is_single = parts.iter().any(|p| {
        let low = p.to_lowercase();
        low == "сингл" || low == "single" || low == "ep"
    });
    let yre = year_regex();
    let year_text = parts
        .iter()
        .find(|p| yre.is_match(p))
        .cloned()
        .unwrap_or_default();
    let artist = parts
        .iter()
        .find(|p| !yre.is_match(p) && !is_release_kind_token(p))
        .cloned()
        .unwrap_or_default();
    let thumb = extract_ytm_thumb(item.get("thumbnail"));
    Some(MusicAlbumSummary {
        id: browse_id.to_string(),
        browse_id: browse_id.to_string(),
        title,
        artist,
        year_text,
        track_count_text: if is_single {
            parts.first().cloned().unwrap_or_default()
        } else {
            String::new()
        },
        thumbnail_url: thumb,
        is_single_or_ep: is_single,
        url: format!("https://music.youtube.com/browse/{browse_id}"),
    })
}

fn parse_music_album_two_row(
    two_row: &Value,
    browse_id: &str,
    fallback_artist: &str,
    force_single_or_ep: bool,
) -> Option<MusicAlbumSummary> {
    if browse_id.trim().is_empty() {
        return None;
    }
    let title = extract_runs_or_simple(two_row.get("title"));
    if title.is_empty() {
        return None;
    }
    let subtitle = extract_runs_or_simple(two_row.get("subtitle"));
    let parts: Vec<String> = subtitle
        .split('•')
        .map(clean_spaces)
        .filter(|s| !s.is_empty())
        .collect();
    let yre = year_regex();
    let year_text = parts
        .iter()
        .find(|p| yre.is_match(p))
        .cloned()
        .or_else(|| {
            if subtitle.len() <= 6 && subtitle.chars().any(|c| c.is_ascii_digit()) {
                Some(subtitle.clone())
            } else {
                None
            }
        })
        .unwrap_or_default();
    let is_single = force_single_or_ep
        || parts.iter().any(|p| {
            let low = p.to_lowercase();
            low == "сингл" || low == "single" || low == "ep"
        });
    let thumb = extract_ytm_thumb(two_row.get("thumbnailRenderer"));
    Some(MusicAlbumSummary {
        id: browse_id.to_string(),
        browse_id: browse_id.to_string(),
        title,
        artist: fallback_artist.to_string(),
        year_text,
        track_count_text: String::new(),
        thumbnail_url: thumb,
        is_single_or_ep: is_single,
        url: format!("https://music.youtube.com/browse/{browse_id}"),
    })
}

fn parse_music_track_list_item(
    item: &Value,
    video_id: &str,
    default_artist: &str,
    default_album: &str,
    default_thumb: Option<&str>,
) -> Option<SearchResultEntry> {
    let cols = flex_col_texts(item);
    let title = cols.first()?.trim().to_string();
    if title.is_empty() {
        return None;
    }
    let fixed_dur = item
        .get("fixedColumns")
        .and_then(|c| c.as_array())
        .and_then(|a| a.first())
        .and_then(|f| f.get("musicResponsiveListItemFixedColumnRenderer"))
        .and_then(|r| r.get("text"));
    let mut dur_sec = parse_duration_text(&extract_runs_or_simple(fixed_dur));
    let mut artist = default_artist.to_string();
    let mut album = default_album.to_string();
    let mut plays = String::new();

    for col in cols.iter().skip(1) {
        if col.is_empty() {
            continue;
        }
        for raw in col.split('•') {
            let part = clean_spaces(raw);
            if part.is_empty() {
                continue;
            }
            let d = parse_duration_text(&part);
            let low = part.to_lowercase();
            if d > 0 && dur_sec == 0 {
                dur_sec = d;
            } else if low.contains("просл")
                || low.contains("plays")
                || low.contains("views")
                || low.contains("просм")
            {
                if plays.is_empty() {
                    plays = part
                        .replace("plays", "просл.")
                        .replace("Plays", "просл.")
                        .replace("прослушиваний", "просл.");
                }
            } else if matches!(
                low.as_str(),
                "song" | "трек" | "песня" | "video" | "видео" | "сингл" | "single" | "эпизод" | "episode"
            ) {
                continue;
            } else if artist.is_empty() {
                artist = part;
            } else if album.is_empty() && part != artist {
                album = part;
            }
        }
    }

    let thumb = extract_ytm_thumb(item.get("thumbnail"))
        .or_else(|| default_thumb.map(str::to_string))
        .unwrap_or_else(|| format!("https://i.ytimg.com/vi/{video_id}/hqdefault.jpg"));

    Some(SearchResultEntry {
        id: video_id.to_string(),
        url: format!("https://music.youtube.com/watch?v={video_id}"),
        title,
        artist,
        album,
        duration_seconds: dur_sec,
        duration_label: crate::youtube::format_duration_seconds(dur_sec),
        thumbnail_url: Some(thumb),
        view_count_text: plays,
        published_ago: "YT Music".to_string(),
        is_music: true,
        source: "ytmusic".to_string(),
        stream_hint: None,
    })
}

pub(crate) fn parse_unified_music_search_json(raw_json: &str) -> MusicSearchPage {
    let Ok(root) = serde_json::from_str::<Value>(raw_json) else {
        return MusicSearchPage::default();
    };
    let mut artists = Vec::new();
    let mut albums = Vec::new();
    let mut tracks = Vec::new();
    let mut seen_artists = HashSet::new();
    let mut seen_albums = HashSet::new();
    let mut seen_tracks = HashSet::new();

    fn walk(
        val: &Value,
        artists: &mut Vec<MusicArtistSummary>,
        albums: &mut Vec<MusicAlbumSummary>,
        tracks: &mut Vec<SearchResultEntry>,
        seen_a: &mut HashSet<String>,
        seen_alb: &mut HashSet<String>,
        seen_t: &mut HashSet<String>,
    ) {
        match val {
            Value::Object(obj) => {
                if let Some(card) = obj.get("musicCardShelfRenderer") {
                    if let Some(a) = parse_music_card_artist(card) {
                        if seen_a.insert(a.id.clone()) {
                            artists.push(a);
                        }
                    }
                }
                if let Some(item) = obj.get("musicResponsiveListItemRenderer") {
                    let vid = item
                        .get("playlistItemData")
                        .and_then(|p| p.get("videoId"))
                        .and_then(|v| v.as_str())
                        .map(str::trim)
                        .unwrap_or("");
                    let nav_browse = item
                        .get("navigationEndpoint")
                        .and_then(|n| n.get("browseEndpoint"));
                    let browse_id = nav_browse
                        .and_then(|b| b.get("browseId"))
                        .and_then(|s| s.as_str())
                        .map(str::trim)
                        .unwrap_or("");
                    let page_type = nav_browse
                        .and_then(|b| b.get("browseEndpointContextSupportedConfigs"))
                        .and_then(|c| c.get("browseEndpointContextMusicConfig"))
                        .and_then(|m| m.get("pageType"))
                        .and_then(|s| s.as_str())
                        .unwrap_or("");

                    if !vid.is_empty() {
                        if let Some(tr) = parse_music_track_list_item(item, vid, "", "", None) {
                            if seen_t.insert(tr.id.clone()) {
                                tracks.push(tr);
                            }
                        }
                    } else if browse_id.starts_with("UC") || page_type == "MUSIC_PAGE_TYPE_ARTIST" {
                        if let Some(a) = parse_music_artist_list_item(item, browse_id) {
                            if seen_a.insert(a.id.clone()) {
                                artists.push(a);
                            }
                        }
                    } else if browse_id.starts_with("MPREb_") || page_type == "MUSIC_PAGE_TYPE_ALBUM" {
                        if let Some(alb) = parse_music_album_list_item(item, browse_id) {
                            if seen_alb.insert(alb.browse_id.clone()) {
                                albums.push(alb);
                            }
                        }
                    }
                }
                if let Some(two_row) = obj.get("musicTwoRowItemRenderer") {
                    let two_nav = two_row
                        .get("navigationEndpoint")
                        .and_then(|n| n.get("browseEndpoint"));
                    let browse_id = two_nav
                        .and_then(|b| b.get("browseId"))
                        .and_then(|s| s.as_str())
                        .unwrap_or("");
                    let two_page_type = two_nav
                        .and_then(|b| b.get("browseEndpointContextSupportedConfigs"))
                        .and_then(|c| c.get("browseEndpointContextMusicConfig"))
                        .and_then(|m| m.get("pageType"))
                        .and_then(|s| s.as_str())
                        .unwrap_or("");
                    if browse_id.starts_with("MPREb_") || two_page_type == "MUSIC_PAGE_TYPE_ALBUM" {
                        if let Some(alb) = parse_music_album_two_row(two_row, browse_id, "", false) {
                            if seen_alb.insert(alb.browse_id.clone()) {
                                albums.push(alb);
                            }
                        }
                    } else if browse_id.starts_with("UC") || two_page_type == "MUSIC_PAGE_TYPE_ARTIST" {
                        let name = extract_runs_or_simple(two_row.get("title"));
                        if !name.is_empty() && seen_a.insert(browse_id.to_string()) {
                            let sub = extract_runs_or_simple(two_row.get("subtitle"));
                            let thumb = extract_ytm_thumb(two_row.get("thumbnailRenderer"));
                            let banner = upscale_ytm_image(thumb.as_deref());
                            let (monthly_listeners_text, subscriber_count_text) =
                                split_stats_tokens(&sub);
                            artists.push(MusicArtistSummary {
                                id: browse_id.to_string(),
                                name,
                                subtitle: sub,
                                monthly_listeners_text,
                                subscriber_count_text,
                                avatar_url: thumb,
                                banner_url: banner,
                                spotify_url: None,
                                source: "ytmusic".to_string(),
                            });
                        }
                    }
                }
                for child in obj.values() {
                    walk(child, artists, albums, tracks, seen_a, seen_alb, seen_t);
                }
            }
            Value::Array(arr) => {
                for child in arr {
                    walk(child, artists, albums, tracks, seen_a, seen_alb, seen_t);
                }
            }
            _ => {}
        }
    }

    walk(
        &root,
        &mut artists,
        &mut albums,
        &mut tracks,
        &mut seen_artists,
        &mut seen_albums,
        &mut seen_tracks,
    );
    MusicSearchPage {
        artists,
        albums,
        tracks,
    }
}

pub(crate) fn parse_album_or_playlist_tracks_json(
    raw_json: &str,
    fallback_artist: &str,
    fallback_album: &str,
    fallback_thumb: Option<&str>,
) -> Vec<SearchResultEntry> {
    let Ok(root) = serde_json::from_str::<Value>(raw_json) else {
        return Vec::new();
    };
    let mut renderers = Vec::new();
    fn collect(val: &Value, out: &mut Vec<Value>) {
        match val {
            Value::Object(obj) => {
                if let Some(item) = obj.get("musicResponsiveListItemRenderer") {
                    out.push(item.clone());
                }
                for c in obj.values() {
                    collect(c, out);
                }
            }
            Value::Array(arr) => {
                for c in arr {
                    collect(c, out);
                }
            }
            _ => {}
        }
    }
    collect(&root, &mut renderers);

    let mut seen = HashSet::new();
    let mut tracks = Vec::new();
    for item in renderers {
        let vid = item
            .get("playlistItemData")
            .and_then(|p| p.get("videoId"))
            .and_then(|s| s.as_str())
            .map(str::trim)
            .unwrap_or("");
        if vid.is_empty() || !seen.insert(vid.to_string()) {
            continue;
        }
        if let Some(tr) =
            parse_music_track_list_item(&item, vid, fallback_artist, fallback_album, fallback_thumb)
        {
            tracks.push(tr);
        }
    }
    tracks
}

pub(crate) fn parse_artist_browse_json(
    raw_json: &str,
    fallback: &MusicArtistSummary,
) -> ParsedArtistBrowse {
    let Ok(root) = serde_json::from_str::<Value>(raw_json) else {
        return ParsedArtistBrowse {
            profile: MusicArtistProfile {
                summary: fallback.clone(),
                description: String::new(),
                popular_tracks: Vec::new(),
                latest_tracks: Vec::new(),
                latest_releases: Vec::new(),
                albums: Vec::new(),
                deezer_fans_text: String::new(),
            },
            top_songs_playlist_id: None,
        };
    };

    let header = root.get("header");
    let header_renderer = header.and_then(|h| {
        h.get("musicImmersiveHeaderRenderer")
            .or_else(|| h.get("musicVisualHeaderRenderer"))
            .or_else(|| h.get("musicHeaderRenderer"))
    });

    let artist_name = extract_runs_or_simple(header_renderer.and_then(|h| h.get("title")));
    let artist_name = if artist_name.is_empty() {
        fallback.name.clone()
    } else {
        artist_name
    };
    let monthly_listeners = extract_runs_or_simple(
        header_renderer.and_then(|h| h.get("monthlyListenerCount")),
    );
    let monthly_listeners = if monthly_listeners.is_empty() {
        fallback.monthly_listeners_text.clone()
    } else {
        monthly_listeners
    };
    let sub_count = extract_runs_or_simple(
        header_renderer
            .and_then(|h| h.get("subscriptionButton"))
            .and_then(|s| s.get("subscribeButtonRenderer"))
            .and_then(|r| r.get("subscriberCountText")),
    );
    let sub_count = if sub_count.is_empty() {
        fallback.subscriber_count_text.clone()
    } else {
        sub_count
    };
    let description = extract_runs_or_simple(header_renderer.and_then(|h| h.get("description")));

    let thumbs = extract_ytm_thumb_list(header_renderer.and_then(|h| h.get("thumbnail")));
    let banner_url = upscale_ytm_image(thumbs.last().map(String::as_str))
        .or_else(|| fallback.banner_url.clone());
    let avatar_url = fallback
        .avatar_url
        .clone()
        .or_else(|| upscale_ytm_image(thumbs.first().map(String::as_str)));

    let mut shelves = Vec::new();
    let mut carousels = Vec::new();
    fn collect_containers(val: &Value, shelves: &mut Vec<Value>, carousels: &mut Vec<Value>) {
        match val {
            Value::Object(obj) => {
                if let Some(s) = obj.get("musicShelfRenderer") {
                    shelves.push(s.clone());
                }
                if let Some(c) = obj.get("musicCarouselShelfRenderer") {
                    carousels.push(c.clone());
                }
                for child in obj.values() {
                    collect_containers(child, shelves, carousels);
                }
            }
            Value::Array(arr) => {
                for child in arr {
                    collect_containers(child, shelves, carousels);
                }
            }
            _ => {}
        }
    }
    collect_containers(&root, &mut shelves, &mut carousels);

    let mut popular_tracks: Vec<SearchResultEntry> = Vec::new();
    let mut top_songs_playlist_id: Option<String> = None;

    for shelf in shelves {
        let shelf_title = extract_runs_or_simple(shelf.get("title")).to_lowercase();
        let is_non_song_shelf = shelf_title.contains("видео")
            || shelf_title.contains("video")
            || shelf_title.contains("подкаст")
            || shelf_title.contains("podcast")
            || shelf_title.contains("плейлист")
            || shelf_title.contains("playlist")
            || shelf_title.contains("сообществ")
            || shelf_title.contains("community")
            || shelf_title.contains("выступлен")
            || shelf_title.contains("live");
        if is_non_song_shelf {
            continue;
        }
        let is_top_songs = shelf_title.contains("топ")
            || shelf_title.contains("top")
            || shelf_title.contains("песн")
            || shelf_title.contains("song");
        if !is_top_songs && !popular_tracks.is_empty() {
            continue;
        }
        if let Some(bid) = shelf
            .get("bottomEndpoint")
            .and_then(|b| b.get("browseEndpoint"))
            .and_then(|e| e.get("browseId"))
            .and_then(|s| s.as_str())
        {
            if bid.starts_with("VL") || bid.starts_with("OLAK") {
                top_songs_playlist_id = Some(bid.to_string());
            }
        }
        if let Some(contents) = shelf.get("contents").and_then(|c| c.as_array()) {
            for c in contents {
                let Some(item) = c.get("musicResponsiveListItemRenderer") else {
                    continue;
                };
                let vid = item
                    .get("playlistItemData")
                    .and_then(|p| p.get("videoId"))
                    .and_then(|s| s.as_str())
                    .map(str::trim)
                    .unwrap_or("");
                if vid.is_empty() {
                    continue;
                }
                if let Some(tr) =
                    parse_music_track_list_item(item, vid, &artist_name, "", None)
                {
                    if !popular_tracks.iter().any(|x| x.id == tr.id) {
                        popular_tracks.push(tr);
                    }
                }
            }
        }
    }

    let mut albums: Vec<MusicAlbumSummary> = Vec::new();
    let mut latest_releases: Vec<MusicAlbumSummary> = Vec::new();
    for carousel in carousels {
        let title_text = extract_runs_or_simple(
            carousel
                .get("header")
                .and_then(|h| h.get("musicCarouselShelfBasicHeaderRenderer"))
                .and_then(|r| r.get("title")),
        )
        .to_lowercase();
        let is_albums = title_text.contains("альбом") || title_text.contains("album");
        let is_singles = title_text.contains("сингл")
            || title_text.contains("single")
            || title_text.contains("выпуск")
            || title_text.contains("ep");
        if !is_albums && !is_singles {
            continue;
        }
        if let Some(contents) = carousel.get("contents").and_then(|c| c.as_array()) {
            for c in contents {
                let Some(two_row) = c.get("musicTwoRowItemRenderer") else {
                    continue;
                };
                let bid = two_row
                    .get("navigationEndpoint")
                    .and_then(|n| n.get("browseEndpoint"))
                    .and_then(|b| b.get("browseId"))
                    .and_then(|s| s.as_str())
                    .unwrap_or("");
                if !bid.starts_with("MPREb_") {
                    continue;
                }
                let Some(parsed) =
                    parse_music_album_two_row(two_row, bid, &artist_name, is_singles)
                else {
                    continue;
                };
                if is_singles {
                    if !latest_releases.iter().any(|x| x.browse_id == parsed.browse_id) {
                        latest_releases.push(parsed);
                    }
                } else if !albums.iter().any(|x| x.browse_id == parsed.browse_id) {
                    albums.push(parsed);
                }
            }
        }
    }

    let summary = MusicArtistSummary {
        id: fallback.id.clone(),
        name: artist_name,
        subtitle: fallback.subtitle.clone(),
        monthly_listeners_text: monthly_listeners,
        subscriber_count_text: sub_count,
        avatar_url,
        banner_url,
        spotify_url: fallback.spotify_url.clone(),
        source: fallback.source.clone(),
    };
    ParsedArtistBrowse {
        profile: MusicArtistProfile {
            summary,
            description,
            popular_tracks,
            latest_tracks: Vec::new(),
            latest_releases,
            albums,
            deezer_fans_text: String::new(),
        },
        top_songs_playlist_id,
    }
}

pub(crate) fn parse_album_browse_json(
    raw_json: &str,
    album: &MusicAlbumSummary,
) -> MusicAlbumProfile {
    let Ok(root) = serde_json::from_str::<Value>(raw_json) else {
        return MusicAlbumProfile {
            summary: album.clone(),
            tracks: Vec::new(),
        };
    };

    fn find_header(val: &Value) -> Option<Value> {
        match val {
            Value::Object(obj) => {
                if let Some(found) = obj
                    .get("musicResponsiveHeaderRenderer")
                    .or_else(|| obj.get("musicDetailHeaderRenderer"))
                {
                    return Some(found.clone());
                }
                for c in obj.values() {
                    if let Some(hit) = find_header(c) {
                        return Some(hit);
                    }
                }
                None
            }
            Value::Array(arr) => {
                for c in arr {
                    if let Some(hit) = find_header(c) {
                        return Some(hit);
                    }
                }
                None
            }
            _ => None,
        }
    }

    let hdr = find_header(&root);
    let h_title = extract_runs_or_simple(hdr.as_ref().and_then(|h| h.get("title")));
    let h_title = if h_title.is_empty() {
        album.title.clone()
    } else {
        h_title
    };
    let h_sub = extract_runs_or_simple(hdr.as_ref().and_then(|h| h.get("subtitle")));
    let h_second = extract_runs_or_simple(hdr.as_ref().and_then(|h| h.get("secondSubtitle")));
    let h_thumb = extract_ytm_thumb(hdr.as_ref().and_then(|h| h.get("thumbnail")))
        .or_else(|| album.thumbnail_url.clone());

    let yre = year_regex();
    let extracted_year = yre
        .find(&h_sub)
        .map(|m| m.as_str().to_string())
        .unwrap_or_else(|| album.year_text.clone());

    let parsed_artist = h_sub
        .split('•')
        .map(clean_spaces)
        .find(|tok| !tok.is_empty() && !yre.is_match(tok) && !is_release_kind_token(tok))
        .unwrap_or_else(|| album.artist.clone());

    let tracks = parse_album_or_playlist_tracks_json(
        raw_json,
        &parsed_artist,
        &h_title,
        h_thumb.as_deref(),
    );
    let track_count_text = if !h_second.is_empty() {
        h_second
    } else if !tracks.is_empty() {
        format!("{} трек.", tracks.len())
    } else {
        album.track_count_text.clone()
    };

    MusicAlbumProfile {
        summary: MusicAlbumSummary {
            id: album.id.clone(),
            browse_id: album.browse_id.clone(),
            title: h_title,
            artist: parsed_artist,
            year_text: extracted_year,
            track_count_text,
            thumbnail_url: h_thumb,
            is_single_or_ep: album.is_single_or_ep,
            url: album.url.clone(),
        },
        tracks,
    }
}

fn tokenize(text: &str) -> HashSet<String> {
    static NON_WORD_RE: OnceLock<Regex> = OnceLock::new();
    let re = NON_WORD_RE.get_or_init(|| Regex::new(r"[^\p{L}\p{N}]+").unwrap());
    re.split(&text.to_lowercase())
        .filter(|s| s.chars().count() >= 2)
        .map(str::to_string)
        .collect()
}

fn tokenize_with_short_fallback(text: &str) -> HashSet<String> {
    let long = tokenize(text);
    if !long.is_empty() {
        return long;
    }
    static NON_WORD_RE: OnceLock<Regex> = OnceLock::new();
    let re = NON_WORD_RE.get_or_init(|| Regex::new(r"[^\p{L}\p{N}]+").unwrap());
    re.split(&text.to_lowercase())
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .collect()
}

pub(crate) fn rank_candidates(
    anchor: &SearchResultEntry,
    pool: &[SearchResultEntry],
    force_keep_anchor: bool,
) -> Vec<(SearchResultEntry, u32)> {
    if pool.is_empty() {
        return Vec::new();
    }
    let anchor_title_tokens = tokenize_with_short_fallback(&anchor.title);
    let anchor_artist_tokens = tokenize_with_short_fallback(&anchor.artist);
    let anchor_low = anchor.title.to_lowercase();
    let junk_kws = [
        "karaoke",
        "караоке",
        "8d",
        "slowed",
        "nightcore",
        "cover",
        "кавер",
        "instrumental",
        "mashup",
    ];

    let mut scored: Vec<(SearchResultEntry, u32)> = Vec::new();
    let mut seen_urls = HashSet::new();

    for cand in pool {
        if force_keep_anchor && cand.url == anchor.url {
            if seen_urls.insert(cand.url.clone()) {
                scored.push((cand.clone(), 100));
            }
            continue;
        }
        let cand_title_toks = tokenize_with_short_fallback(&cand.title);
        let cand_artist_toks = tokenize_with_short_fallback(&cand.artist);
        let cand_all: HashSet<&String> = cand_title_toks.union(&cand_artist_toks).collect();

        let title_hits = anchor_title_tokens
            .iter()
            .filter(|t| cand_all.contains(t))
            .count();
        if !anchor_title_tokens.is_empty() && title_hits == 0 {
            continue;
        }
        let title_score: i32 = if anchor_title_tokens.is_empty() {
            0
        } else {
            ((title_hits * 60) / anchor_title_tokens.len()) as i32
        };

        let artist_hits = anchor_artist_tokens
            .iter()
            .filter(|t| cand_all.contains(t))
            .count();
        let artist_score: i32 = if anchor_artist_tokens.is_empty() {
            20
        } else {
            ((artist_hits * 30) / anchor_artist_tokens.len()) as i32
        };

        let dur_bonus: i32 = if anchor.duration_seconds > 0 && cand.duration_seconds > 0 {
            let diff = anchor.duration_seconds.abs_diff(cand.duration_seconds);
            if diff <= 4 {
                15
            } else if diff <= 15 {
                8
            } else if diff <= 45 {
                0
            } else if diff <= 90 {
                -20
            } else {
                -45
            }
        } else {
            0
        };

        let cand_low = cand.title.to_lowercase();
        let junk_pen = (junk_kws
            .iter()
            .filter(|kw| cand_low.contains(**kw) && !anchor_low.contains(**kw))
            .count() as i32)
            * 25;
        let mix_pen = if (cand_low.contains(" x ")
            || cand_low.contains(" vs ")
            || cand_low.contains("remix"))
            && !anchor_low.contains(" x ")
            && !anchor_low.contains(" vs ")
            && !anchor_low.contains("remix")
        {
            18
        } else {
            0
        };

        let total = (title_score + artist_score + dur_bonus - junk_pen - mix_pen).clamp(0, 100);
        if total >= 45 && seen_urls.insert(cand.url.clone()) {
            scored.push((cand.clone(), total as u32));
        }
    }

    scored.sort_by(|a, b| b.1.cmp(&a.1));
    scored
}

pub(crate) fn pick_best_catalog_metadata(
    anchor: &SearchResultEntry,
    catalog: &[SearchResultEntry],
) -> Option<SearchResultEntry> {
    let anchor_title_tokens = tokenize_with_short_fallback(&anchor.title);
    let anchor_artist_tokens = tokenize_with_short_fallback(&anchor.artist);
    let verified: Vec<SearchResultEntry> = catalog
        .iter()
        .filter(|cand| {
            let c_title = tokenize_with_short_fallback(&cand.title);
            let c_artist = tokenize_with_short_fallback(&cand.artist);
            let title_match = anchor_title_tokens.is_empty()
                || anchor_title_tokens.iter().any(|t| c_title.contains(t));
            let artist_match = anchor_artist_tokens.is_empty()
                || anchor_artist_tokens.iter().any(|t| c_artist.contains(t));
            title_match && artist_match
        })
        .cloned()
        .collect();
    rank_candidates(anchor, &verified, false)
        .into_iter()
        .find(|(_, score)| *score >= 65)
        .map(|(entry, _)| entry)
}

fn build_normalized_track_query(entry: &SearchResultEntry) -> String {
    let title = entry.title.trim();
    let artist = entry.artist.trim();
    if !artist.is_empty() && !title.to_lowercase().contains(&artist.to_lowercase()) {
        format!("{artist} {title}")
    } else {
        title.to_string()
    }
}

fn normalize_dedup_key(title: &str, dur_sec: u64) -> String {
    let mut toks: Vec<String> = tokenize(title).into_iter().collect();
    toks.sort();
    format!("{}_{}", toks.join("_"), dur_sec / 5)
}

fn merge_artists(
    primary: Vec<MusicArtistSummary>,
    secondary: Vec<MusicArtistSummary>,
) -> Vec<MusicArtistSummary> {
    let mut out: Vec<MusicArtistSummary> = Vec::new();
    let mut idx_map: HashMap<String, usize> = HashMap::new();
    for item in primary.into_iter().chain(secondary) {
        if let Some(&pos) = idx_map.get(&item.id) {
            let prev = &mut out[pos];
            if prev.monthly_listeners_text.is_empty() {
                prev.monthly_listeners_text = item.monthly_listeners_text;
            }
            if prev.subscriber_count_text.is_empty() {
                prev.subscriber_count_text = item.subscriber_count_text;
            }
            if prev.avatar_url.is_none() {
                prev.avatar_url = item.avatar_url;
            }
            if prev.banner_url.is_none() {
                prev.banner_url = item.banner_url;
            }
        } else {
            idx_map.insert(item.id.clone(), out.len());
            out.push(item);
        }
    }
    out
}

fn interleave_tracks(a: &[SearchResultEntry], b: &[SearchResultEntry]) -> Vec<SearchResultEntry> {
    let mut out = Vec::new();
    let mut seen_urls = HashSet::new();
    let max_len = a.len().max(b.len());
    for i in 0..max_len {
        if let Some(x) = a.get(i) {
            if seen_urls.insert(x.url.clone()) {
                out.push(x.clone());
            }
        }
        if let Some(y) = b.get(i) {
            if seen_urls.insert(y.url.clone()) {
                out.push(y.clone());
            }
        }
    }
    out
}

fn format_compact_fans_ru(fans: u64) -> String {
    if fans == 0 {
        return String::new();
    }
    if fans >= 1_000_000 {
        format!("{:.1} млн в Deezer", fans as f64 / 1_000_000.0)
    } else if fans >= 1_000 {
        format!("{} тыс. в Deezer", fans / 1_000)
    } else {
        format!("{fans} в Deezer")
    }
}

async fn fetch_deezer_artist_stats(name: &str, proxy: &str) -> Option<DeezerArtistInfo> {
    let cleaned = name.trim();
    if cleaned.is_empty() {
        return None;
    }
    let client = build_http_client(proxy, 6).ok()?;
    let url = format!(
        "https://api.deezer.com/search/artist?q={}&limit=3",
        urlencoding::encode(cleaned)
    );
    let resp = client.get(&url).send().await.ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let root: Value = resp.json().await.ok()?;
    let first = root.get("data")?.as_array()?.first()?;
    let fans = first.get("nb_fan").and_then(|v| v.as_u64()).unwrap_or(0);
    let pic = first
        .get("picture_xl")
        .or_else(|| first.get("picture_big"))
        .or_else(|| first.get("picture_medium"))
        .and_then(|v| v.as_str())
        .map(str::to_string);
    Some(DeezerArtistInfo {
        avatar_url: pic,
        fans_label: format_compact_fans_ru(fans),
    })
}

async fn enrich_top_artist_with_deezer_if_needed(
    mut artists: Vec<MusicArtistSummary>,
    proxy: &str,
) -> Vec<MusicArtistSummary> {
    if let Some(first) = artists.first_mut() {
        if first.monthly_listeners_text.is_empty() || first.avatar_url.is_none() {
            if let Some(dz) = fetch_deezer_artist_stats(&first.name, proxy).await {
                if first.avatar_url.is_none() {
                    first.avatar_url = dz.avatar_url.clone();
                }
                if first.banner_url.is_none() {
                    first.banner_url = dz.avatar_url;
                }
                if first.subscriber_count_text.is_empty() {
                    first.subscriber_count_text = dz.fans_label;
                }
            }
        }
    }
    artists
}

pub async fn search_music_unified(
    query: &str,
    mode: &str,
    proxy: &str,
    cb: &str,
    cf: Option<&str>,
) -> MusicSearchPage {
    let cleaned = query.trim();
    if cleaned.is_empty() {
        return MusicSearchPage::default();
    }
    match mode {
        "music_artists" => {
            let (filtered_raw, top_raw) = tokio::join!(
                post_ytmusic_innertube_with_cookies(
                    "search",
                    json!({ "query": cleaned, "params": YTM_ARTISTS_PARAMS }),
                    proxy,
                    cf
                ),
                post_ytmusic_innertube_with_cookies("search", json!({ "query": cleaned }), proxy, cf),
            );
            let filtered_page = filtered_raw
                .map(|r| parse_unified_music_search_json(&r))
                .unwrap_or_default();
            let top_page = top_raw
                .map(|r| parse_unified_music_search_json(&r))
                .unwrap_or_default();
            let merged = merge_artists(top_page.artists, filtered_page.artists);
            MusicSearchPage {
                artists: enrich_top_artist_with_deezer_if_needed(merged, proxy).await,
                albums: Vec::new(),
                tracks: Vec::new(),
            }
        }
        "music_albums" => {
            let raw = post_ytmusic_innertube_with_cookies(
                "search",
                json!({ "query": cleaned, "params": YTM_ALBUMS_PARAMS }),
                proxy,
                cf,
            )
            .await
            .unwrap_or_default();
            let page = parse_unified_music_search_json(&raw);
            MusicSearchPage {
                artists: Vec::new(),
                albums: page.albums,
                tracks: Vec::new(),
            }
        }
        "music_tracks" => {
            let (ytm_res, sc_res) = tokio::join!(
                search_ytmusic(cleaned, proxy, cb, cf),
                search_soundcloud(cleaned, proxy),
            );
            let tracks = interleave_tracks(&ytm_res.unwrap_or_default(), &sc_res.unwrap_or_default());
            MusicSearchPage {
                artists: Vec::new(),
                albums: Vec::new(),
                tracks,
            }
        }
        _ => {
            // "music_all"
            let (ov_res, ytm_res, sc_res) = tokio::join!(
                post_ytmusic_innertube_with_cookies("search", json!({ "query": cleaned }), proxy, cf),
                search_ytmusic(cleaned, proxy, cb, cf),
                search_soundcloud(cleaned, proxy),
            );
            let overview = ov_res
                .map(|r| parse_unified_music_search_json(&r))
                .unwrap_or_default();
            let artists = enrich_top_artist_with_deezer_if_needed(overview.artists, proxy).await;

            let mut merged_ytm = overview.tracks;
            for t in ytm_res.unwrap_or_default() {
                if !merged_ytm.iter().any(|x| x.id == t.id) {
                    merged_ytm.push(t);
                }
            }
            let merged_tracks = interleave_tracks(&merged_ytm, &sc_res.unwrap_or_default());
            MusicSearchPage {
                artists: artists.into_iter().take(2).collect(),
                albums: overview.albums.into_iter().take(10).collect(),
                tracks: merged_tracks,
            }
        }
    }
}

pub async fn search_artist_from_spotify_url(
    spotify_url: &str,
    proxy: &str,
    cb: &str,
    cf: Option<&str>,
) -> Result<(MusicSearchPage, Option<SpotifyCollection>), String> {
    let col = fetch_spotify_collection(spotify_url, proxy).await?;
    if col.kind != "artist" {
        return Ok((
            MusicSearchPage {
                artists: Vec::new(),
                albums: Vec::new(),
                tracks: col.tracks.clone(),
            },
            Some(col),
        ));
    }

    let artist_name = col.title.trim().to_string();
    if artist_name.is_empty() {
        return Ok((
            MusicSearchPage {
                tracks: col.tracks.clone(),
                ..Default::default()
            },
            Some(col),
        ));
    }
    let ytm_artists = search_music_unified(&artist_name, "music_artists", proxy, cb, cf).await;
    let mut artists: Vec<MusicArtistSummary> = ytm_artists
        .artists
        .into_iter()
        .enumerate()
        .map(|(i, mut a)| {
            if i == 0 {
                if a.avatar_url.is_none() {
                    a.avatar_url = col.cover_url.clone();
                }
                a.spotify_url = Some(spotify_url.to_string());
            }
            a
        })
        .collect();
    if artists.is_empty() {
        artists.push(MusicArtistSummary {
            id: artist_name.clone(),
            name: artist_name.clone(),
            subtitle: if col.subtitle.is_empty() {
                "Артист Spotify".into()
            } else {
                col.subtitle.clone()
            },
            monthly_listeners_text: String::new(),
            subscriber_count_text: String::new(),
            avatar_url: col.cover_url.clone(),
            banner_url: col.cover_url.clone(),
            spotify_url: Some(spotify_url.to_string()),
            source: "spotify".to_string(),
        });
    }
    let enriched = enrich_top_artist_with_deezer_if_needed(artists, proxy).await;
    let fallback_tracks = if col.tracks.is_empty() {
        search_ytmusic(&artist_name, proxy, cb, cf)
            .await
            .unwrap_or_default()
    } else {
        col.tracks.clone()
    };
    Ok((
        MusicSearchPage {
            artists: enriched.into_iter().take(2).collect(),
            albums: Vec::new(),
            tracks: fallback_tracks,
        },
        None,
    ))
}

pub async fn fetch_album_profile(
    album: &MusicAlbumSummary,
    proxy: &str,
) -> Result<MusicAlbumProfile, String> {
    let raw = post_ytmusic_innertube(
        "browse",
        json!({ "browseId": album.browse_id }),
        proxy,
    )
    .await?;
    Ok(parse_album_browse_json(&raw, album))
}

pub async fn fetch_artist_profile(
    summary: &MusicArtistSummary,
    proxy: &str,
) -> Result<MusicArtistProfile, String> {
    let resolved_summary = if !summary.id.starts_with("UC") {
        let search = search_music_unified(&summary.name, "music_artists", proxy, "none", None).await;
        if let Some(mut hit) = search.artists.into_iter().find(|a| a.id.starts_with("UC")) {
            if hit.avatar_url.is_none() {
                hit.avatar_url = summary.avatar_url.clone();
            }
            if hit.spotify_url.is_none() {
                hit.spotify_url = summary.spotify_url.clone();
            }
            hit
        } else {
            return Err(format!("Профиль артиста «{}» не найден на YouTube Music.", summary.name));
        }
    } else {
        summary.clone()
    };

    let raw = post_ytmusic_innertube(
        "browse",
        json!({ "browseId": resolved_summary.id }),
        proxy,
    )
    .await?;
    let parsed = parse_artist_browse_json(&raw, &resolved_summary);

    let top_pl_id = parsed.top_songs_playlist_id.clone();
    let artist_name = parsed.profile.summary.name.clone();
    let latest_rels: Vec<MusicAlbumSummary> = parsed
        .profile
        .latest_releases
        .iter()
        .take(2)
        .cloned()
        .collect();

    let top_fut = async {
        let Some(pid) = top_pl_id else {
            return Vec::new();
        };
        match post_ytmusic_innertube("browse", json!({ "browseId": pid }), proxy).await {
            Ok(pl_raw) => parse_album_or_playlist_tracks_json(&pl_raw, &artist_name, "", None),
            Err(_) => Vec::new(),
        }
    };
    let latest_fut = async {
        let mut collected = Vec::new();
        for rel in latest_rels {
            if let Ok(alb) = fetch_album_profile(&rel, proxy).await {
                for mut tr in alb.tracks {
                    if tr.published_ago == "YT Music" && !rel.year_text.is_empty() {
                        tr.published_ago = rel.year_text.clone();
                    }
                    if !collected.iter().any(|x: &SearchResultEntry| x.id == tr.id) {
                        collected.push(tr);
                    }
                }
            }
        }
        collected
    };
    let dz_fut = fetch_deezer_artist_stats(&artist_name, proxy);

    let (full_top, latest_rel_tracks, dz_opt) = tokio::join!(top_fut, latest_fut, dz_fut);

    let mut plays_map = HashMap::new();
    for tr in &parsed.profile.popular_tracks {
        if !tr.view_count_text.is_empty() {
            plays_map.insert(tr.id.clone(), tr.view_count_text.clone());
        }
    }
    let popular_tracks = if full_top.is_empty() {
        parsed.profile.popular_tracks.clone()
    } else {
        full_top
            .into_iter()
            .map(|mut tr| {
                if tr.view_count_text.is_empty() {
                    if let Some(p) = plays_map.get(&tr.id) {
                        tr.view_count_text = p.clone();
                    }
                }
                tr
            })
            .collect()
    };

    let latest_tracks = if latest_rel_tracks.is_empty() {
        parsed.profile.popular_tracks.iter().take(5).cloned().collect()
    } else {
        latest_rel_tracks
    };

    let mut out_summary = parsed.profile.summary;
    if let Some(ref dz) = dz_opt {
        if out_summary.avatar_url.is_none() {
            out_summary.avatar_url = dz.avatar_url.clone();
        }
    }

    Ok(MusicArtistProfile {
        summary: out_summary,
        description: parsed.profile.description,
        popular_tracks,
        latest_tracks,
        latest_releases: parsed.profile.latest_releases,
        albums: parsed.profile.albums,
        deezer_fans_text: dz_opt.map(|d| d.fans_label).unwrap_or_default(),
    })
}

pub async fn probe_track_sources(
    anchor: &SearchResultEntry,
    proxy: &str,
    cb: &str,
    cf: Option<&str>,
) -> (Vec<VerifiedTrackSource>, Option<SearchResultEntry>) {
    let q = build_normalized_track_query(anchor);

    let ytm_fut = async {
        if anchor.source == "ytmusic" && anchor.url.contains("watch?v=") {
            let extra = search_ytmusic(&q, proxy, cb, cf).await.unwrap_or_default();
            let mut list = vec![anchor.clone()];
            for e in extra {
                if e.id != anchor.id {
                    list.push(e);
                }
            }
            list.truncate(4);
            list
        } else {
            search_ytmusic(&q, proxy, cb, cf)
                .await
                .unwrap_or_default()
                .into_iter()
                .take(6)
                .collect()
        }
    };
    let sc_fut = async {
        if anchor.source == "soundcloud" && anchor.url.starts_with("http") {
            vec![anchor.clone()]
        } else {
            search_soundcloud(&q, proxy)
                .await
                .unwrap_or_default()
                .into_iter()
                .take(6)
                .collect()
        }
    };
    let sp_fut = async {
        if anchor.source == "spotify" {
            Some(anchor.clone())
        } else {
            let catalog = search_spotify_catalog(&q, proxy).await.unwrap_or_default();
            pick_best_catalog_metadata(anchor, &catalog)
        }
    };

    let (ytm_matches, sc_matches, spotify_meta) = tokio::join!(ytm_fut, sc_fut, sp_fut);

    let mut candidates: Vec<VerifiedTrackSource> = Vec::new();
    let mut seen_ytm_keys = HashSet::new();
    for (entry, score) in rank_candidates(anchor, &ytm_matches, anchor.source == "ytmusic") {
        let key = normalize_dedup_key(&entry.title, entry.duration_seconds);
        if seen_ytm_keys.insert(key) {
            candidates.push(VerifiedTrackSource {
                platform: "ytmusic".into(),
                quality_badge: "AAC / Opus / FLAC".into(),
                match_score: score,
                entry,
            });
            if candidates.len() >= 2 {
                break;
            }
        }
    }

    let mut sc_added = 0usize;
    for (entry, score) in rank_candidates(anchor, &sc_matches, anchor.source == "soundcloud") {
        candidates.push(VerifiedTrackSource {
            platform: "soundcloud".into(),
            quality_badge: "MP3 / HQ".into(),
            match_score: score,
            entry,
        });
        sc_added += 1;
        if sc_added >= 2 {
            break;
        }
    }

    if candidates.is_empty() && anchor.source != "spotify" {
        candidates.push(VerifiedTrackSource {
            platform: anchor.source.clone(),
            quality_badge: if anchor.source == "soundcloud" {
                "SoundCloud".into()
            } else {
                "YT Music".into()
            },
            match_score: 100,
            entry: anchor.clone(),
        });
    }

    candidates.sort_by(|a, b| {
        let a_eq = a.entry.url == anchor.url;
        let b_eq = b.entry.url == anchor.url;
        let distance = |d:u64| if d==0 || anchor.duration_seconds==0 {u64::MAX}else{d.abs_diff(anchor.duration_seconds)};
        b.match_score.cmp(&a.match_score)
            .then_with(|| distance(a.entry.duration_seconds).cmp(&distance(b.entry.duration_seconds)))
            .then_with(||b_eq.cmp(&a_eq))
    });

    (candidates, spotify_meta)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk_track(id: &str, title: &str, artist: &str, dur: u64, source: &str) -> SearchResultEntry {
        SearchResultEntry {
            id: id.into(),
            url: format!("https://example.com/{id}"),
            title: title.into(),
            artist: artist.into(),
            album: "Test".into(),
            duration_seconds: dur,
            duration_label: format!("{}:{:02}", dur / 60, dur % 60),
            thumbnail_url: None,
            view_count_text: String::new(),
            published_ago: String::new(),
            is_music: true,
            source: source.into(),
            stream_hint: None,
        }
    }

    #[test]
    fn parses_artist_search_and_browse_payloads() {
        let search_json = r#"{
          "contents": {
            "musicCardShelfRenderer": {
              "onTap": {"browseEndpoint": {"browseId": "UC123456"}},
              "title": {"runs": [{"text": "Miyagi"}]},
              "subtitle": {"runs": [{"text": "Исполнитель • 4,5 млн слушателей за месяц • 296 тыс. подписчиков"}]},
              "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://lh3.googleusercontent.com/a=w120-h120"}]}}}
            },
            "musicResponsiveListItemRenderer": {
              "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_alb1"}},
              "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "YAMAKASI"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Альбом • Miyagi & Andy Panda • 2020"}]}}}
              ]
            }
          }
        }"#;
        let page = parse_unified_music_search_json(search_json);
        assert_eq!(page.artists.len(), 1);
        assert_eq!(page.artists[0].id, "UC123456");
        assert_eq!(page.artists[0].monthly_listeners_text, "4,5 млн слушателей за месяц");
        assert_eq!(page.albums.len(), 1);
        assert_eq!(page.albums[0].browse_id, "MPREb_alb1");
        assert_eq!(page.albums[0].year_text, "2020");

        let browse_json = r#"{
          "header": {
            "musicImmersiveHeaderRenderer": {
              "title": {"runs": [{"text": "Miyagi"}]},
              "monthlyListenerCount": {"runs": [{"text": "4,5 млн слушателей за месяц"}]},
              "subscriptionButton": {"subscribeButtonRenderer": {"subscriberCountText": {"runs": [{"text": "296 тыс."}]}}}
            }
          },
          "contents": {
            "musicShelfRenderer": {
              "title": {"runs": [{"text": "Топ песен"}]},
              "bottomEndpoint": {"browseEndpoint": {"browseId": "VLOLAK5uy_top"}},
              "contents": [{
                "musicResponsiveListItemRenderer": {
                  "playlistItemData": {"videoId": "kx_3XFLkJn0"},
                  "flexColumns": [
                    {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Дом"}]}}},
                    {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Песня • Miyagi • 43 млн прослушиваний • 3:25"}]}}}
                  ]
                }
              }]
            },
            "musicCarouselShelfRenderer": {
              "header": {"musicCarouselShelfBasicHeaderRenderer": {"title": {"runs": [{"text": "Альбомы"}]}}},
              "contents": [{
                "musicTwoRowItemRenderer": {
                  "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_yamakasi"}},
                  "title": {"runs": [{"text": "YAMAKASI"}]},
                  "subtitle": {"runs": [{"text": "Альбом • 2020"}]}
                }
              }]
            }
          }
        }"#;
        let parsed = parse_artist_browse_json(browse_json, &page.artists[0]);
        assert_eq!(parsed.top_songs_playlist_id.as_deref(), Some("VLOLAK5uy_top"));
        assert_eq!(parsed.profile.popular_tracks.len(), 1);
        assert_eq!(parsed.profile.popular_tracks[0].title, "Дом");
        assert_eq!(parsed.profile.popular_tracks[0].artist, "Miyagi");
        assert_eq!(parsed.profile.popular_tracks[0].view_count_text, "43 млн просл.");
        assert_eq!(parsed.profile.albums.len(), 1);
        assert_eq!(parsed.profile.albums[0].title, "YAMAKASI");
    }

    #[test]
    fn strict_catalog_matcher_rejects_mismatched_tracks() {
        let anchor = mk_track("abc", "Captain", "Miyagi", 210, "ytmusic");
        let wrong_itunes = mk_track("bad1", "Kosandra", "FIRSTKLAZ DJ", 205, "spotify");
        let picked = pick_best_catalog_metadata(&anchor, &[wrong_itunes]);
        assert!(picked.is_none());

        let exact = mk_track("ok1", "Captain", "Miyagi", 211, "spotify");
        let picked_ok = pick_best_catalog_metadata(&anchor, &[exact]);
        assert!(picked_ok.is_some());
    }

    #[test]
    fn batch2_rejects_empty_browse_id_skips_non_song_shelves_and_supports_one_char_titles() {
        let empty_item: Value = serde_json::from_str(
            r#"{"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist Name"}]}}}]}"#,
        )
        .unwrap();
        assert!(parse_music_artist_list_item(&empty_item, "").is_none());
        assert!(parse_music_album_list_item(&empty_item, "   ").is_none());
        let two_row: Value = serde_json::from_str(r#"{"title":{"runs":[{"text":"Album"}]}}"#).unwrap();
        assert!(parse_music_album_two_row(&two_row, "", "Artist", false).is_none());

        let artist_json = r#"{
          "contents": {"singleColumnBrowseResultsRenderer": {"tabs": [{"tabRenderer": {"content": {"sectionListRenderer": {"contents": [
            {
              "musicShelfRenderer": {
                "title": {"runs": [{"text": "Видео"}]},
                "contents": [
                  {"musicResponsiveListItemRenderer": {"playlistItemData": {"videoId": "vid12345678"}, "flexColumns": [{"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Music Video Clip"}]}}}]}}
                ]
              }
            },
            {
              "musicShelfRenderer": {
                "title": {"runs": [{"text": "Топ песен"}]},
                "contents": [
                  {"musicResponsiveListItemRenderer": {"playlistItemData": {"videoId": "sng12345678"}, "flexColumns": [{"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Real Song"}]}}}]}}
                ]
              }
            }
          ]}}}}]}}
        }"#;
        assert!(serde_json::from_str::<Value>(artist_json).is_ok(), "mock artist JSON must be valid");
        let fallback = MusicArtistSummary {
            id: "UC1".into(),
            name: "Demo".into(),
            subtitle: String::new(),
            monthly_listeners_text: String::new(),
            subscriber_count_text: String::new(),
            avatar_url: None,
            banner_url: None,
            spotify_url: None,
            source: "ytmusic".into(),
        };
        let parsed = parse_artist_browse_json(artist_json, &fallback);
        assert_eq!(parsed.profile.popular_tracks.len(), 1);
        assert_eq!(parsed.profile.popular_tracks[0].title, "Real Song");

        let mk = |id: &str, title: &str, artist: &str| SearchResultEntry {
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
        let ranked = rank_candidates(&mk("a", "X", "Artist"), &[mk("b", "X", "Artist")], false);
        assert!(!ranked.is_empty(), "1-char title must still match and rank");
    }

    #[tokio::test]
    #[ignore = "requires live internet access"]
    async fn live_artist_and_probe_smoke() {
        let page = search_music_unified("Miyagi", "music_all", "auto", "none", None).await;
        assert!(!page.artists.is_empty(), "Expected YT Music artist results");
        let top_artist = &page.artists[0];
        let profile = fetch_artist_profile(top_artist, "auto")
            .await
            .expect("Failed to load Miyagi artist profile");
        assert!(!profile.popular_tracks.is_empty(), "Expected popular tracks on artist profile");
        println!(
            "[LIVE ARTIST] name='{}' listeners='{}' deezer='{}' popular={} latest={} albums={}",
            profile.summary.name,
            profile.summary.monthly_listeners_text,
            profile.deezer_fans_text,
            profile.popular_tracks.len(),
            profile.latest_tracks.len(),
            profile.albums.len()
        );

        let anchor = profile
            .popular_tracks
            .iter()
            .find(|t| t.title.to_lowercase().contains("дом"))
            .unwrap_or(&profile.popular_tracks[0]);
        let (cands, sp_meta) = probe_track_sources(anchor, "auto", "none", None).await;
        assert!(!cands.is_empty(), "Expected at least one verified candidate");
        for c in &cands {
            println!(
                "  [CAND] platform={} score={} dur={} title='{}' url={}",
                c.platform, c.match_score, c.entry.duration_label, c.entry.title, c.entry.url
            );
        }
        println!(
            "  [SPOTIFY META] {:?}",
            sp_meta.as_ref().map(|m| (&m.artist, &m.title, &m.album))
        );
    }
}
