use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::sync::OnceLock;

use crate::downloader::MetadataOverrides;
use crate::presets::build_http_client;
use crate::soundcloud::search_soundcloud;
use crate::youtube::{format_duration_seconds, search_ytmusic, SearchResultEntry};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SpotifyCollection {
    pub kind: String, // "track" | "album" | "playlist"
    pub title: String,
    pub subtitle: String,
    pub cover_url: Option<String>,
    pub tracks: Vec<SearchResultEntry>,
}

pub fn parse_spotify_target(raw_url: &str) -> Option<(String, String)> {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| {
        Regex::new(r"^https?://(?:open\.)?spotify\.com/(?:intl-[a-zA-Z-]+/)?(?:embed/)?(track|album|playlist|artist)/([a-zA-Z0-9]+)(?:[/?#]|$)").unwrap()
    });
    let cap = re.captures(raw_url.trim())?;
    Some((cap[1].to_string(), cap[2].to_string()))
}

fn extract_cover_from_entity(ent: &Value) -> Option<String> {
    if let Some(sources) = ent
        .get("coverArt")
        .and_then(|c| c.get("sources"))
        .and_then(|s| s.as_array())
    {
        if let Some(u) = sources.last().and_then(|s| s.get("url")).and_then(|u| u.as_str()) {
            return Some(u.to_string());
        }
    }
    if let Some(imgs) = ent
        .get("visualIdentity")
        .and_then(|v| v.get("image"))
        .and_then(|i| i.as_array())
    {
        if let Some(u) = imgs.last().and_then(|s| s.get("url")).and_then(|u| u.as_str()) {
            return Some(u.to_string());
        }
    }
    None
}

pub fn parse_spotify_embed_html(
    kind: &str,
    id: &str,
    html: &str,
    oembed_thumb: Option<String>,
) -> Result<SpotifyCollection, String> {
    static NEXT_RE: OnceLock<Regex> = OnceLock::new();
    let re = NEXT_RE.get_or_init(|| {
        Regex::new(r#"(?s)<script id="__NEXT_DATA__"[^>]*>(.*?)</script>"#).unwrap()
    });
    let cap = re
        .captures(html)
        .ok_or_else(|| "Не удалось прочитать публичные метаданные Spotify.".to_string())?;
    let root: Value =
        serde_json::from_str(&cap[1]).map_err(|e| format!("Spotify JSON parse error: {e}"))?;
    let ent = root
        .get("props")
        .and_then(|p| p.get("pageProps"))
        .and_then(|p| p.get("state"))
        .and_then(|s| s.get("data"))
        .and_then(|d| d.get("entity"))
        .ok_or_else(|| "Пустой ответ Spotify entity.".to_string())?;

    let cover = extract_cover_from_entity(ent).or(oembed_thumb);
    let collection_title = ent
        .get("name")
        .or_else(|| ent.get("title"))
        .and_then(|v| v.as_str())
        .unwrap_or("Spotify")
        .trim()
        .to_string();

    if kind == "track" {
        let artists = ent
            .get("artists")
            .and_then(|a| a.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|x| x.get("name").and_then(|n| n.as_str()))
                    .collect::<Vec<_>>()
                    .join(", ")
            })
            .filter(|s| !s.is_empty())
            .or_else(|| ent.get("subtitle").and_then(|v| v.as_str()).map(str::to_string))
            .unwrap_or_else(|| "Spotify".to_string());
        let dur_ms = ent.get("duration").and_then(|v| v.as_u64()).unwrap_or(0);
        let dur_sec = dur_ms / 1000;
        let preview = ent
            .get("audioPreview")
            .and_then(|p| p.get("url"))
            .and_then(|u| u.as_str())
            .map(str::to_string);
        let album = ent
            .get("albumOfTrack")
            .and_then(|a| a.get("name"))
            .and_then(|s| s.as_str())
            .unwrap_or("Spotify")
            .to_string();
        let item = SearchResultEntry {
            id: format!("sp_{id}"),
            url: format!("https://open.spotify.com/track/{id}"),
            title: collection_title.clone(),
            artist: artists.clone(),
            album,
            duration_seconds: dur_sec,
            duration_label: format_duration_seconds(dur_sec),
            thumbnail_url: cover.clone(),
            view_count_text: "Spotify".into(),
            published_ago: String::new(),
            is_music: true,
            source: "spotify".into(),
            stream_hint: preview,
        };
        return Ok(SpotifyCollection {
            kind: "track".into(),
            title: collection_title,
            subtitle: artists,
            cover_url: cover,
            tracks: vec![item],
        });
    }

    let mut tracks = Vec::new();
    if let Some(list) = ent.get("trackList").and_then(|t| t.as_array()) {
        for (idx, tr) in list.iter().enumerate() {
            let title = tr
                .get("title")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            if title.is_empty() {
                continue;
            }
            let artist = tr
                .get("subtitle")
                .and_then(|v| v.as_str())
                .unwrap_or("Spotify")
                .trim()
                .to_string();
            let dur_sec = tr.get("duration").and_then(|v| v.as_u64()).unwrap_or(0) / 1000;
            let uri = tr.get("uri").and_then(|v| v.as_str()).unwrap_or("");
            let tid = uri.rsplit(':').next().filter(|s| !s.is_empty()).unwrap_or("");
            let track_id = if tid.is_empty() {
                format!("sp_{id}_{idx}")
            } else {
                format!("sp_{tid}")
            };
            let track_url = if tid.is_empty() {
                format!("https://open.spotify.com/{kind}/{id}")
            } else {
                format!("https://open.spotify.com/track/{tid}")
            };
            let preview = tr
                .get("audioPreview")
                .and_then(|p| p.get("url"))
                .and_then(|u| u.as_str())
                .map(str::to_string);
            tracks.push(SearchResultEntry {
                id: track_id,
                url: track_url,
                title,
                artist,
                album: collection_title.clone(),
                duration_seconds: dur_sec,
                duration_label: format_duration_seconds(dur_sec),
                thumbnail_url: cover.clone(),
                view_count_text: "Spotify".into(),
                published_ago: String::new(),
                is_music: true,
                source: "spotify".into(),
                stream_hint: preview,
            });
        }
    }

    let subtitle = ent
        .get("subtitle")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    Ok(SpotifyCollection {
        kind: kind.to_string(),
        title: collection_title,
        subtitle,
        cover_url: cover,
        tracks,
    })
}

async fn resolve_spotify_short_url(raw_url: &str, client: &reqwest::Client) -> String {
    let trimmed = raw_url.trim();
    if parse_spotify_target(trimmed).is_some()
        || crate::presets::classify_url(trimmed) != crate::presets::MediaUrlKind::Spotify
    {
        return trimmed.to_string();
    }
    match client.get(trimmed).send().await {
        Ok(resp) => resp.url().as_str().to_string(),
        Err(_) => trimmed.to_string(),
    }
}

pub async fn fetch_spotify_collection(
    raw_url: &str,
    proxy_setting: &str,
) -> Result<SpotifyCollection, String> {
    let client = build_http_client(proxy_setting, 12)?;
    let resolved_url = resolve_spotify_short_url(raw_url, &client).await;
    let (kind, id) = parse_spotify_target(&resolved_url)
        .ok_or_else(|| "Поддерживаются ссылки Spotify: track, album, playlist или artist.".to_string())?;

    let oembed_url = format!(
        "https://open.spotify.com/oembed?url={}",
        urlencoding::encode(&format!("https://open.spotify.com/{kind}/{id}"))
    );
    let oembed_thumb = match client.get(&oembed_url).send().await {
        Ok(r) if r.status().is_success() => r
            .json::<Value>()
            .await
            .ok()
            .and_then(|v| v.get("thumbnail_url").and_then(|u| u.as_str()).map(str::to_string)),
        _ => None,
    };

    let embed_url = format!("https://open.spotify.com/embed/{kind}/{id}");
    let html = client
        .get(&embed_url)
        .send()
        .await
        .map_err(|e| format!("Ошибка загрузки Spotify: {e}"))?
        .text()
        .await
        .map_err(|e| format!("Ошибка чтения ответа Spotify: {e}"))?;

    parse_spotify_embed_html(&kind, &id, &html, oembed_thumb)
}

pub async fn search_spotify_catalog(
    query: &str,
    proxy_setting: &str,
) -> Result<Vec<SearchResultEntry>, String> {
    let cleaned = query.trim();
    if cleaned.is_empty() {
        return Ok(Vec::new());
    }
    if parse_spotify_target(cleaned).is_some()
        || crate::presets::classify_url(cleaned) == crate::presets::MediaUrlKind::Spotify
    {
        let col = fetch_spotify_collection(cleaned, proxy_setting).await?;
        return Ok(col.tracks);
    }

    // Studio catalog search (Apple iTunes Search public metadata API — crisp covers, official albums)
    let client = build_http_client(proxy_setting, 10)?;
    let url = format!(
        "https://itunes.apple.com/search?term={}&media=music&entity=song&limit=25",
        urlencoding::encode(cleaned)
    );
    let resp = client
        .get(&url)
        .send()
        .await
        .map_err(|e| format!("Catalog search error: {e}"))?;
    let root: Value = resp.json().await.map_err(|e| format!("Catalog JSON error: {e}"))?;
    let mut out = Vec::new();
    if let Some(arr) = root.get("results").and_then(|r| r.as_array()) {
        for item in arr {
            let tid = item.get("trackId").and_then(|v| v.as_u64()).unwrap_or(0);
            let title = item.get("trackName").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
            let artist = item.get("artistName").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
            if tid == 0 || title.is_empty() {
                continue;
            }
            let album = item
                .get("collectionName")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            let dur_sec = item.get("trackTimeMillis").and_then(|v| v.as_u64()).unwrap_or(0) / 1000;
            let cover = item
                .get("artworkUrl100")
                .and_then(|v| v.as_str())
                .map(|s| s.replace("100x100bb", "600x600bb"));
            let preview = item
                .get("previewUrl")
                .and_then(|v| v.as_str())
                .map(str::to_string);
            out.push(SearchResultEntry {
                id: format!("cat_{tid}"),
                url: format!("spotify-match://{}", urlencoding::encode(&format!("{artist} - {title}"))),
                title,
                artist,
                album,
                duration_seconds: dur_sec,
                duration_label: format_duration_seconds(dur_sec),
                thumbnail_url: cover,
                view_count_text: "Spotify / Каталог".into(),
                published_ago: String::new(),
                is_music: true,
                source: "spotify".into(),
                stream_hint: preview,
            });
        }
    }
    Ok(out)
}

pub(crate) fn score_audio_candidate(
    cand: &SearchResultEntry,
    clean_title: &str,
    clean_artist: &str,
    expected_duration_sec: u64,
) -> Option<u64> {
    let tok = |s: &str| -> Vec<String> {
        let low = s.to_lowercase();
        let all: Vec<String> = low
            .split(|c: char| !c.is_alphanumeric())
            .filter(|p| !p.is_empty())
            .map(str::to_string)
            .collect();
        let long: Vec<String> = all.iter().filter(|p| p.chars().count() >= 2).cloned().collect();
        if long.is_empty() { all } else { long }
    };
    let title_toks = tok(clean_title);
    let artist_toks = if clean_artist.eq_ignore_ascii_case("Spotify") {
        Vec::new()
    } else {
        tok(clean_artist)
    };
    let cand_title_low = cand.title.to_lowercase();
    let cand_artist_low = cand.artist.to_lowercase();
    let cand_combined = format!("{cand_artist_low} {cand_title_low}");
    let cand_toks: std::collections::HashSet<String> = tok(&cand_combined).into_iter().collect();

    let title_hits = title_toks
        .iter()
        .filter(|t| cand_toks.contains(*t) || cand_title_low.contains(t.as_str()))
        .count();
    let artist_hits = artist_toks
        .iter()
        .filter(|t| cand_toks.contains(*t) || cand_combined.contains(t.as_str()))
        .count();

    if !title_toks.is_empty() && title_hits == 0 {
        return None;
    }
    if !artist_toks.is_empty() && artist_hits == 0 && title_hits < title_toks.len() {
        return None;
    }

    let title_pen = if title_toks.is_empty() {
        0u64
    } else {
        (((title_toks.len() - title_hits) * 50) / title_toks.len()) as u64
    };
    let artist_pen = if artist_toks.is_empty() {
        0u64
    } else {
        (((artist_toks.len() - artist_hits) * 35) / artist_toks.len()) as u64
    };
    let dur_pen = if expected_duration_sec > 0 && cand.duration_seconds > 0 {
        cand.duration_seconds.abs_diff(expected_duration_sec)
    } else {
        15
    };
    let total = title_pen + artist_pen + dur_pen;
    if total <= 85 {
        Some(total)
    } else {
        None
    }
}

/// Finds the cleanest full-length audio source (YouTube Music primary, SoundCloud fallback)
/// matching a Spotify/Catalog track's title, artist, and duration.
pub async fn resolve_matching_audio_source(
    title: &str,
    artist: &str,
    expected_duration_sec: u64,
    proxy_setting: &str,
    cookies_browser: &str,
    cookies_file: Option<&str>,
) -> Result<(SearchResultEntry, MetadataOverrides), String> {
    let clean_title = title.trim();
    let clean_artist = artist.trim();
    let q = if clean_artist.is_empty() || clean_artist.eq_ignore_ascii_case("Spotify") {
        clean_title.to_string()
    } else {
        format!("{clean_artist} - {clean_title}")
    };

    let pick_best_scored = |cands: &[SearchResultEntry]| -> Option<(SearchResultEntry, u64)> {
        cands
            .iter()
            .filter_map(|c| {
                score_audio_candidate(c, clean_title, clean_artist, expected_duration_sec)
                    .map(|score| (c.clone(), score))
            })
            .min_by_key(|(_, score)| *score)
    };

    let yt_candidates = search_ytmusic(&q, proxy_setting, cookies_browser, cookies_file)
        .await
        .unwrap_or_default();
    let best_yt = pick_best_scored(&yt_candidates);

    let chosen = match best_yt {
        Some((yt_entry, yt_score)) if yt_score <= 25 => yt_entry,
        maybe_yt => {
            let sc_candidates = search_soundcloud(&q, proxy_setting).await.unwrap_or_default();
            let best_sc = pick_best_scored(&sc_candidates);
            match (maybe_yt, best_sc) {
                (Some((yt_entry, yt_score)), Some((sc_entry, sc_score))) => {
                    if sc_score < yt_score { sc_entry } else { yt_entry }
                }
                (Some((yt_entry, _)), None) => yt_entry,
                (None, Some((sc_entry, _))) => sc_entry,
                (None, None) => {
                    return Err(format!(
                        "Не удалось найти полный аудиопоток для «{q}» на YouTube Music / SoundCloud."
                    ));
                }
            }
        }
    };

    let overrides = MetadataOverrides {
        title: Some(clean_title.to_string()),
        artist: if clean_artist.is_empty() {
            None
        } else {
            Some(clean_artist.to_string())
        },
        album: None,
        cover_url: None,
        ..Default::default()
    };
    Ok((chosen, overrides))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_spotify_urls_and_embed_json() {
        assert_eq!(
            parse_spotify_target("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=abc"),
            Some(("track".into(), "4cOdK2wGLETKBW3PvgPWqT".into()))
        );
        assert_eq!(
            parse_spotify_target("https://open.spotify.com/intl-ru/playlist/37i9dQZF1DXcBWIGoYBM5M"),
            Some(("playlist".into(), "37i9dQZF1DXcBWIGoYBM5M".into()))
        );
        assert_eq!(
            parse_spotify_target("https://open.spotify.com/embed/track/4cOdK2wGLETKBW3PvgPWqT"),
            Some(("track".into(), "4cOdK2wGLETKBW3PvgPWqT".into()))
        );
        assert_eq!(
            parse_spotify_target("https://evil.com/open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"),
            None
        );

        let good_cand = SearchResultEntry {
            id: "1".into(),
            url: "https://music.youtube.com/watch?v=abc".into(),
            title: "One More Time".into(),
            artist: "Daft Punk".into(),
            album: String::new(),
            duration_seconds: 320,
            duration_label: String::new(),
            thumbnail_url: None,
            view_count_text: String::new(),
            published_ago: String::new(),
            is_music: true,
            source: "ytmusic".into(),
            stream_hint: None,
        };
        let unrelated_cand = SearchResultEntry {
            id: "2".into(),
            title: "Random Podcast Episode".into(),
            artist: "Someone Else".into(),
            duration_seconds: 1800,
            ..good_cand.clone()
        };
        assert!(score_audio_candidate(&good_cand, "One More Time", "Daft Punk", 320).unwrap() <= 25);
        assert!(score_audio_candidate(&unrelated_cand, "One More Time", "Daft Punk", 320).is_none());

        let html = r#"<html><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"name":"Rick Astley Hit","artists":[{"name":"Rick Astley"}],"duration":213573}}}}}}</script></html>"#;
        let col = parse_spotify_embed_html("track", "4cOdK2wGLETKBW3PvgPWqT", html, Some("https://img/cover.jpg".into())).unwrap();
        assert_eq!(col.tracks.len(), 1);
        assert_eq!(col.tracks[0].title, "Rick Astley Hit");
        assert_eq!(col.tracks[0].artist, "Rick Astley");
        assert_eq!(col.tracks[0].duration_seconds, 213);
        assert_eq!(col.tracks[0].thumbnail_url.as_deref(), Some("https://img/cover.jpg"));
    }

    #[tokio::test]
    #[ignore = "requires live internet access"]
    async fn live_music_sources_smoke() {
        let ytm = search_ytmusic("Daft Punk Get Lucky", "auto", "none", None)
            .await
            .expect("YT Music search failed");
        assert!(!ytm.is_empty(), "YT Music returned 0 results");
        println!(
            "[LIVE YTM] count={} top='{} - {}' ({})",
            ytm.len(),
            ytm[0].artist,
            ytm[0].title,
            ytm[0].duration_label
        );

        let sc = crate::soundcloud::search_soundcloud("Daft Punk", "auto")
            .await
            .expect("SoundCloud search failed");
        assert!(!sc.is_empty(), "SoundCloud returned 0 results");
        let sc_pick = sc
            .iter()
            .find(|e| e.stream_hint.as_deref().unwrap_or("").starts_with("sc_transcoding:"))
            .unwrap_or(&sc[0]);
        let sc_stream = crate::soundcloud::resolve_soundcloud_stream(
            &sc_pick.url,
            &sc_pick.id,
            sc_pick.stream_hint.as_deref(),
            "auto",
            "none",
            None,
        )
        .await
        .expect("SoundCloud stream resolve failed");
        assert!(sc_stream.stream_url.starts_with("http"), "Invalid SoundCloud stream URL");
        println!(
            "[LIVE SC] count={} top='{} - {}' stream_ok=true",
            sc.len(),
            sc_pick.artist,
            sc_pick.title
        );

        let cat = search_spotify_catalog("Daft Punk", "auto")
            .await
            .expect("Spotify catalog search failed");
        assert!(!cat.is_empty(), "Spotify catalog returned 0 results");
        println!(
            "[LIVE SPOTIFY CAT] count={} top='{} - {}'",
            cat.len(),
            cat[0].artist,
            cat[0].title
        );

        let sp = fetch_spotify_collection(
            "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT",
            "auto",
        )
        .await
        .expect("Spotify track embed fetch failed");
        assert_eq!(sp.tracks.len(), 1);
        let (matched, overrides) = resolve_matching_audio_source(
            &sp.tracks[0].title,
            &sp.tracks[0].artist,
            sp.tracks[0].duration_seconds,
            "auto",
            "none",
            None,
        )
        .await
        .expect("Spotify->YT Music audio match failed");
        println!(
            "[LIVE SPOTIFY LINK] '{}' -> matched '{}' ({}) [override={:?}]",
            sp.tracks[0].title, matched.title, matched.source, overrides.title
        );
    }
}
