"""YouTube InnerTube search, channel profile, stream resolution, and GitHub OTA helpers."""

from __future__ import annotations

import json
import re
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any

from yt_tui.downloader import (
    _clean_subprocess_env,
    _decode_subprocess_bytes,
    _win_no_window_kwargs,
    append_net_and_runtime_args,
)
from yt_tui.presets import resolve_effective_proxy

CHANNEL_SEARCH_PARAMS = "EgIQAg=="
CHANNEL_SEARCH_SP = "EgIQAg%3D%3D"
DEFAULT_CHANNEL_VIDEOS_PARAMS = "EgZ2aWRlb3PyBgQKAjoA"
DEFAULT_DESKTOP_REPO_SLUG = "Pontropy/yt-downloader-desktop"

YOUTUBE_WEB_USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)

_NUMBER_UNIT_RE = re.compile(
    r"(\d+(?:[.,]\d+)?)\s*"
    r"(months?|mos?|minutes?|mins?|seconds?|secs?|hours?|hrs?|days?|weeks?|wks?|years?|yrs?|"
    r"секунд[^\W\d_]*|сек|минут[^\W\d_]*|мин|час[^\W\d_]*|дн[^\W\d_]*|день|дня|"
    r"недел[^\W\d_]*|нед|месяц[^\W\d_]*|мес|год[^\W\d_]*|лет|[smhdwyч])",
    re.IGNORECASE,
)
_RELATIVE_WORD_RE = re.compile(
    r"(?:^|[\s\u00a0])(ago|назад|streamed|premiered|just now|только что|live|эфир)(?:$|[\s\u00a0.,])",
    re.IGNORECASE,
)
_PLAIN_NUMERIC_RE = re.compile(r"^\d[\d.,]*[KkMmBb]?\s*$")
_INITIAL_DATA_RE = re.compile(r"ytInitialData\s*=\s*\{")


@dataclass(slots=True)
class SearchResultEntry:
    """Single YouTube or YT Music search item."""

    id: str
    url: str
    title: str
    artist: str = ""
    duration_seconds: int = 0
    thumbnail_url: str | None = None
    view_count_text: str = ""
    published_ago: str = ""
    is_music: bool = False

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "url": self.url,
            "title": self.title,
            "artist": self.artist,
            "duration_seconds": self.duration_seconds,
            "duration_label": format_duration_seconds(self.duration_seconds),
            "thumbnail_url": self.thumbnail_url,
            "view_count_text": self.view_count_text,
            "published_ago": self.published_ago,
            "is_music": self.is_music,
        }


@dataclass(slots=True)
class ChannelSearchEntry:
    """YouTube creator card shown in search results and channel header."""

    channel_id: str
    title: str
    handle: str = ""
    subscriber_count_text: str = ""
    description: str = ""
    avatar_url: str | None = None
    banner_url: str | None = None
    is_verified: bool = False

    def to_dict(self) -> dict[str, Any]:
        return {
            "channel_id": self.channel_id,
            "title": self.title,
            "handle": self.handle,
            "subscriber_count_text": self.subscriber_count_text,
            "description": self.description,
            "avatar_url": self.avatar_url,
            "banner_url": self.banner_url,
            "is_verified": self.is_verified,
        }


@dataclass(slots=True)
class ChannelProfile:
    """Loaded creator profile with Latest and Popular video lists."""

    channel_id: str
    title: str
    handle: str = ""
    subscriber_count_text: str = ""
    video_count_text: str = ""
    description: str = ""
    avatar_url: str | None = None
    banner_url: str | None = None
    is_verified: bool = False
    latest_videos: list[SearchResultEntry] = field(default_factory=list)
    popular_token: str | None = None
    videos_tab_params: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "channel_id": self.channel_id,
            "title": self.title,
            "handle": self.handle,
            "subscriber_count_text": self.subscriber_count_text,
            "video_count_text": self.video_count_text,
            "description": self.description,
            "avatar_url": self.avatar_url,
            "banner_url": self.banner_url,
            "is_verified": self.is_verified,
            "latest_videos": [v.to_dict() for v in self.latest_videos],
            "popular_token": self.popular_token,
            "videos_tab_params": self.videos_tab_params,
        }


@dataclass(slots=True)
class YoutubeSearchPage:
    """Combined video and creator search response."""

    videos: list[SearchResultEntry] = field(default_factory=list)
    channels: list[ChannelSearchEntry] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return {
            "videos": [v.to_dict() for v in self.videos],
            "channels": [c.to_dict() for c in self.channels],
        }


@dataclass(slots=True)
class ResolvedStreamBundle:
    """Resolved media stream URLs plus upstream User-Agent for smooth proxy playback."""

    stream_url: str
    audio_stream_url: str | None = None
    user_agent: str | None = None
    height: int | None = None
    fps: float | None = None
    headers: dict[str, str] = field(default_factory=dict)
    audio_headers: dict[str, str] = field(default_factory=dict)

    def to_dict(self) -> dict[str, Any]:
        return {
            "stream_url": self.stream_url,
            "audio_stream_url": self.audio_stream_url,
            "user_agent": self.user_agent,
            "height": self.height,
            "fps": self.fps,
        }


@dataclass(slots=True)
class ReleaseUpdateInfo:
    """Metadata describing the latest GitHub release."""

    tag_name: str
    release_name: str
    notes: str
    html_url: str
    asset_url: str | None = None
    asset_name: str | None = None
    asset_size_bytes: int = 0
    is_newer_than_current: bool = False

    def to_dict(self) -> dict[str, Any]:
        return {
            "tag_name": self.tag_name,
            "release_name": self.release_name,
            "notes": self.notes,
            "html_url": self.html_url,
            "asset_url": self.asset_url,
            "asset_name": self.asset_name,
            "asset_size_bytes": self.asset_size_bytes,
            "is_newer_than_current": self.is_newer_than_current,
        }


def format_duration_seconds(seconds: int) -> str:
    """Format duration in seconds to M:SS or H:MM:SS."""
    total = max(0, int(seconds))
    if total <= 0:
        return ""
    hrs, rem = divmod(total, 3600)
    mins, secs = divmod(rem, 60)
    if hrs > 0:
        return f"{hrs}:{mins:02d}:{secs:02d}"
    return f"{mins}:{secs:02d}"


def normalize_youtube_image_url(url: str | None) -> str | None:
    """Normalize protocol-relative YouTube CDN image URLs."""
    cleaned = str(url or "").strip()
    if not cleaned:
        return None
    return f"https:{cleaned}" if cleaned.startswith("//") else cleaned


def looks_like_relative_date(raw: str | None) -> bool:
    """Return True if a YouTube metadata badge represents upload age rather than view counts."""
    low = str(raw or "").strip().lower()
    if not low:
        return False
    if any(tok in low for tok in ("view", "просмотр", "subscriber", "подписчик")):
        return False
    return bool(_RELATIVE_WORD_RE.search(low) or _NUMBER_UNIT_RE.search(low))


def _format_years_ago(years: int) -> str:
    years = max(1, int(years))
    mod100 = years % 100
    mod10 = years % 10
    if 11 <= mod100 <= 14:
        word = "лет"
    elif mod10 == 1:
        word = "год"
    elif 2 <= mod10 <= 4:
        word = "года"
    else:
        word = "лет"
    return f"{years} {word} назад"


def _format_months_rounded(months: int) -> str:
    if months <= 0:
        return "в этом месяце"
    if months < 12:
        return f"{months} мес. назад"
    return _format_years_ago(max(1, round(months / 12.0)))


def _format_weeks_rounded(weeks: int) -> str:
    if weeks <= 0:
        return "на этой неделе"
    if weeks <= 4:
        return f"{weeks} нед. назад"
    return _format_months_rounded(max(1, round(weeks / 4.345)))


def _format_days_rounded(days: int) -> str:
    if days <= 0:
        return "сегодня"
    if days < 7:
        return f"{days} дн. назад"
    if days < 30:
        weeks = max(1, min(4, round(days / 7.0)))
        return f"{weeks} нед. назад"
    return _format_months_rounded(max(1, round(days / 30.4375)))


def format_elapsed_seconds(elapsed_seconds: float) -> str:
    """Convert elapsed seconds into YouTube-style rounded Russian relative time."""
    total_minutes = int(max(0.0, elapsed_seconds) // 60)
    if total_minutes < 1:
        return "только что"
    if total_minutes < 60:
        return f"{total_minutes} мин. назад"
    total_hours = total_minutes // 60
    if total_hours < 24:
        return f"{total_hours} ч. назад"
    return _format_days_rounded(total_hours // 24)


def normalize_published_text(raw: str) -> str:
    """Normalize English or Russian relative publish badges into rounded Russian labels."""
    text = raw.strip()
    if not text:
        return ""
    lower = text.lower()
    if any(tok in lower for tok in ("live", "эфир", "watching")):
        return "В эфире"
    if "just now" in lower or "только что" in lower:
        return "только что"

    match = _NUMBER_UNIT_RE.search(lower)
    if not match:
        return text
    try:
        value = round(float(match.group(1).replace(",", ".")))
    except ValueError:
        return text
    unit = match.group(2).lower()

    if unit.startswith(("s", "сек")):
        return "только что"
    if unit == "m" or unit.startswith(("min", "мин")):
        return f"{max(1, value)} мин. назад"
    if unit.startswith(("h", "ч")):
        return f"{max(1, value)} ч. назад"
    if unit.startswith(("d", "д")):
        return _format_days_rounded(value)
    if unit.startswith(("w", "нед")):
        return _format_weeks_rounded(value)
    if unit.startswith(("mo", "мес")):
        return _format_months_rounded(value)
    if unit.startswith(("y", "г", "л")):
        return _format_years_ago(max(1, value))
    return text


def _parse_yyyymmdd_to_epoch(raw: str) -> float | None:
    digits = raw.strip()
    if len(digits) != 8 or not digits.isdigit():
        return None
    try:
        dt = datetime(
            int(digits[0:4]),
            int(digits[4:6]),
            int(digits[6:8]),
            tzinfo=timezone.utc,
        )
        return dt.timestamp()
    except ValueError:
        return None


def format_relative_upload_date(
    *,
    published_text: str | None = None,
    timestamp_seconds: float | None = None,
    upload_date_yyyymmdd: str | None = None,
    release_year: int | None = None,
    is_live: bool = False,
    now_epoch: float | None = None,
) -> str:
    """Format YouTube upload timestamps or badges into rounded Russian upload dates."""
    if is_live:
        return "В эфире"

    if published_text and published_text.strip():
        normalized = normalize_published_text(published_text)
        if normalized:
            return normalized

    current = time.time() if now_epoch is None else float(now_epoch)
    epoch = None
    if timestamp_seconds is not None and timestamp_seconds > 0:
        epoch = float(timestamp_seconds)
    elif upload_date_yyyymmdd:
        epoch = _parse_yyyymmdd_to_epoch(upload_date_yyyymmdd)

    if epoch is not None and epoch > 0:
        return format_elapsed_seconds(max(0.0, current - epoch))

    if release_year is not None and 1990 <= int(release_year) <= 2100:
        current_year = datetime.fromtimestamp(current, tz=timezone.utc).year
        diff_years = max(0, current_year - int(release_year))
        return "в этом году" if diff_years == 0 else _format_years_ago(diff_years)

    return ""


def parse_duration_text(raw: str | None) -> int:
    """Parse M:SS or H:MM:SS text into total seconds."""
    cleaned = str(raw or "").strip()
    if not cleaned:
        return 0
    parts: list[int] = []
    for piece in cleaned.split(":"):
        piece = piece.strip()
        if not piece.isdigit():
            return 0
        parts.append(int(piece))
    if len(parts) == 2:
        return parts[0] * 60 + parts[1]
    if len(parts) == 3:
        return parts[0] * 3600 + parts[1] * 60 + parts[2]
    return 0


def format_view_count_label(raw_views: str | None) -> str:
    """Convert raw YouTube view count or watching count into clean Russian label."""
    trimmed = str(raw_views or "").strip()
    if not trimmed:
        return ""
    low = trimmed.lower()
    if "watching" in low or "смотрят" in low:
        compact = re.sub(r"watching", "", trimmed, flags=re.IGNORECASE).strip()
        return f"{compact} смотрят" if compact else "В эфире"
    if "просмотр" in low:
        return trimmed
    compact_num = re.sub(r"views?", "", trimmed, flags=re.IGNORECASE).strip()
    return f"{compact_num} просмотров" if compact_num else ""


def format_compact_views(views: int | float | None) -> str:
    """Format numeric view count compactly (e.g. 1.2M просмотров)."""
    if views is None:
        return ""
    try:
        n = int(views)
    except (TypeError, ValueError):
        return ""
    if n <= 0:
        return ""
    if n >= 1_000_000_000:
        return f"{n / 1_000_000_000:.1f}B просмотров"
    if n >= 1_000_000:
        return f"{n / 1_000_000:.1f}M просмотров"
    if n >= 1_000:
        return f"{n // 1_000}K просмотров"
    return f"{n} просмотров"


def format_subscribers_label(raw_subs: str | None) -> str:
    """Format subscriber string cleanly in Russian."""
    trimmed = str(raw_subs or "").strip()
    if not trimmed:
        return ""
    if "подписч" in trimmed.lower():
        return trimmed
    num_part = re.sub(r"subscribers?", "", trimmed, flags=re.IGNORECASE).strip()
    return f"{num_part} подписчиков" if num_part else trimmed


def format_videos_count_label(raw_videos: str | None) -> str:
    """Format channel videos count cleanly in Russian."""
    trimmed = str(raw_videos or "").strip()
    if not trimmed:
        return ""
    if "видео" in trimmed.lower():
        return trimmed
    num_part = re.sub(r"videos?", "", trimmed, flags=re.IGNORECASE).strip()
    return f"{num_part} видео" if num_part else trimmed


def _extract_runs_or_simple_text(elem: Any) -> str:
    if not isinstance(elem, dict):
        return ""
    simple = elem.get("simpleText")
    if isinstance(simple, str):
        return simple
    runs = elem.get("runs")
    if isinstance(runs, list):
        return "".join(
            item.get("text", "") for item in runs if isinstance(item, dict) and isinstance(item.get("text"), str)
        )
    return ""


def _extract_overlay_length_text(overlays: Any) -> str:
    if not isinstance(overlays, list):
        return ""
    for item in overlays:
        if not isinstance(item, dict):
            continue
        time_obj = item.get("thumbnailOverlayTimeStatusRenderer")
        if isinstance(time_obj, dict):
            text = _extract_runs_or_simple_text(time_obj.get("text")).strip()
            if text:
                return text
    return ""


def _last_thumb_url(thumbs: Any) -> str | None:
    if not isinstance(thumbs, list) or not thumbs:
        return None
    for item in reversed(thumbs):
        if isinstance(item, dict) and isinstance(item.get("url"), str) and item["url"].strip():
            return normalize_youtube_image_url(item["url"])
    return None


def _parse_channel_renderer_node(
    cr: dict[str, Any], seen_ids: set[str]
) -> ChannelSearchEntry | None:
    cid = str(cr.get("channelId") or "").strip()
    title = _extract_runs_or_simple_text(cr.get("title")).strip()
    if not cid or not title or cid in seen_ids:
        return None
    seen_ids.add(cid)

    sub_raw = _extract_runs_or_simple_text(cr.get("subscriberCountText")).strip()
    vid_raw = _extract_runs_or_simple_text(cr.get("videoCountText")).strip()
    nav = cr.get("navigationEndpoint") or {}
    canonical = ""
    if isinstance(nav, dict):
        browse = nav.get("browseEndpoint") or {}
        if isinstance(browse, dict):
            cb = str(browse.get("canonicalBaseUrl") or "").strip()
            if cb.startswith("/@"):
                canonical = cb[1:]

    handle = next((val for val in (sub_raw, vid_raw, canonical) if val.startswith("@")), "")
    subs_raw = next(
        (val for val in (vid_raw, sub_raw) if "subscriber" in val.lower() or "подписч" in val.lower()),
        "",
    )
    subs_text = format_subscribers_label(subs_raw)
    desc = _extract_runs_or_simple_text(cr.get("descriptionSnippet")).strip()
    thumbs = (cr.get("thumbnail") or {}).get("thumbnails") if isinstance(cr.get("thumbnail"), dict) else None
    avatar = _last_thumb_url(thumbs)
    is_verified = "VERIFIED" in json.dumps(cr.get("ownerBadges", ""), ensure_ascii=False).upper()

    return ChannelSearchEntry(
        channel_id=cid,
        title=title,
        handle=handle,
        subscriber_count_text=subs_text,
        description=desc,
        avatar_url=avatar,
        is_verified=is_verified,
    )


def _parse_lockup_channel_node(
    lv: dict[str, Any], seen_ids: set[str]
) -> ChannelSearchEntry | None:
    cid = str(lv.get("contentId") or "").strip()
    if not cid:
        return None
    meta = lv.get("metadata")
    lockup_meta = meta.get("lockupMetadataViewModel") if isinstance(meta, dict) else None
    if not isinstance(lockup_meta, dict):
        return None

    title_obj = lockup_meta.get("title")
    title = ""
    if isinstance(title_obj, dict):
        title = str(title_obj.get("content") or _extract_runs_or_simple_text(title_obj)).strip()
    if not title or cid in seen_ids:
        return None
    seen_ids.add(cid)

    is_verified = (
        isinstance(title_obj, dict)
        and "CHECK_CIRCLE" in json.dumps(title_obj.get("attachmentRuns", ""), ensure_ascii=False).upper()
    )
    avatar = None
    try:
        sources = lv["contentImage"]["decoratedAvatarViewModel"]["avatar"]["avatarViewModel"]["image"]["sources"]
        avatar = _last_thumb_url(sources)
    except (KeyError, TypeError):
        avatar = None

    handle = ""
    subs = ""
    desc = ""
    rows = (
        ((lockup_meta.get("metadata") or {}).get("contentMetadataViewModel") or {}).get("metadataRows")
        if isinstance(lockup_meta.get("metadata"), dict)
        else None
    )
    if isinstance(rows, list):
        for row in rows:
            if not isinstance(row, dict):
                continue
            ext_type = str((row.get("lockupContentMetadataRowExtension") or {}).get("contentType") or "")
            parts = row.get("metadataParts")
            if not isinstance(parts, list):
                continue
            for part in parts:
                text = str(((part or {}).get("text") or {}).get("content") or "").strip() if isinstance(part, dict) else ""
                if not text:
                    continue
                low = text.lower()
                if ext_type == "METADATA_ROW_CONTENT_TYPE_DESCRIPTION":
                    if not desc:
                        desc = text
                elif text.startswith("@"):
                    if not handle:
                        handle = text
                elif "subscriber" in low or "подписч" in low:
                    if not subs:
                        subs = format_subscribers_label(text)

    return ChannelSearchEntry(
        channel_id=cid,
        title=title,
        handle=handle,
        subscriber_count_text=subs,
        description=desc,
        avatar_url=avatar,
        is_verified=is_verified,
    )


def _parse_video_renderer_node(
    vr: dict[str, Any],
    seen_ids: set[str],
    default_artist: str = "",
) -> SearchResultEntry | None:
    vid = str(vr.get("videoId") or "").strip()
    title = _extract_runs_or_simple_text(vr.get("title")).strip()
    if len(vid) != 11 or not title or vid in seen_ids:
        return None
    seen_ids.add(vid)

    artist = (
        _extract_runs_or_simple_text(vr.get("ownerText"))
        or _extract_runs_or_simple_text(vr.get("longBylineText"))
        or _extract_runs_or_simple_text(vr.get("shortBylineText"))
        or default_artist
    ).strip()

    length_raw = _extract_runs_or_simple_text(vr.get("lengthText")) or _extract_overlay_length_text(
        vr.get("thumbnailOverlays")
    )
    duration_seconds = parse_duration_text(length_raw)

    raw_pub = _extract_runs_or_simple_text(vr.get("publishedTimeText")).strip()
    view_raw_full = _extract_runs_or_simple_text(vr.get("viewCountText"))
    is_live = not raw_pub and duration_seconds == 0 and (
        "watching" in view_raw_full.lower()
        or "LIVE" in json.dumps(vr.get("badges", ""), ensure_ascii=False).upper()
        or "LIVE" in json.dumps(vr.get("thumbnailOverlays", ""), ensure_ascii=False).upper()
    )
    published_ago = format_relative_upload_date(published_text=raw_pub, is_live=is_live)

    raw_views = _extract_runs_or_simple_text(vr.get("shortViewCountText")) or view_raw_full
    view_text = format_view_count_label(raw_views)

    thumbs = (vr.get("thumbnail") or {}).get("thumbnails") if isinstance(vr.get("thumbnail"), dict) else None
    thumb = _last_thumb_url(thumbs) or f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"

    return SearchResultEntry(
        id=vid,
        url=f"https://www.youtube.com/watch?v={vid}",
        title=title,
        artist=artist,
        duration_seconds=duration_seconds,
        thumbnail_url=thumb,
        view_count_text=view_text,
        published_ago=published_ago,
        is_music=False,
    )


def _parse_lockup_video_node(
    lv: dict[str, Any],
    seen_ids: set[str],
    default_artist: str = "",
) -> SearchResultEntry | None:
    vid = str(lv.get("contentId") or "").strip()
    if len(vid) != 11:
        return None
    ctype = str(lv.get("contentType") or "")
    if ctype and ctype != "LOCKUP_CONTENT_TYPE_VIDEO":
        return None
    if not ctype and "watch?v=" not in json.dumps(lv.get("rendererContext", ""), ensure_ascii=False).lower():
        return None

    lockup_meta = (lv.get("metadata") or {}).get("lockupMetadataViewModel")
    if not isinstance(lockup_meta, dict):
        return None
    title = str((lockup_meta.get("title") or {}).get("content") or "").strip()
    if not title or vid in seen_ids:
        return None
    seen_ids.add(vid)

    thumb_vm = (lv.get("contentImage") or {}).get("thumbnailViewModel")
    thumb = None
    duration_seconds = 0
    is_live = False
    if isinstance(thumb_vm, dict):
        thumb = _last_thumb_url((thumb_vm.get("image") or {}).get("sources"))
        for overlay in thumb_vm.get("overlays") or []:
            if not isinstance(overlay, dict):
                continue
            bottom = overlay.get("thumbnailBottomOverlayViewModel")
            if not isinstance(bottom, dict):
                continue
            for badge in bottom.get("badges") or []:
                tb = (badge or {}).get("thumbnailBadgeViewModel") if isinstance(badge, dict) else None
                if not isinstance(tb, dict):
                    continue
                btext = str(tb.get("text") or "").strip()
                bstyle = str(tb.get("badgeStyle") or "")
                if btext.upper() == "LIVE" or "LIVE" in bstyle.upper():
                    is_live = True
                elif duration_seconds == 0 and btext:
                    parsed = parse_duration_text(btext)
                    if parsed > 0:
                        duration_seconds = parsed
    if not thumb:
        thumb = f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"

    artist = ""
    view_text = ""
    raw_pub = ""
    rows = ((lockup_meta.get("metadata") or {}).get("contentMetadataViewModel") or {}).get("metadataRows")
    if isinstance(rows, list):
        for row in rows:
            if not isinstance(row, dict) or row.get("isSpacerRow") is True:
                continue
            ext_type = str((row.get("lockupContentMetadataRowExtension") or {}).get("contentType") or "")
            if ext_type == "METADATA_ROW_CONTENT_TYPE_DESCRIPTION":
                continue
            parts = row.get("metadataParts")
            if not isinstance(parts, list):
                continue
            for idx, part in enumerate(parts):
                if not isinstance(part, dict):
                    continue
                text_obj = part.get("text") if isinstance(part.get("text"), dict) else None
                avatar_stack = part.get("avatarStack") if isinstance(part.get("avatarStack"), dict) else None
                avatar_text_obj = (
                    (avatar_stack.get("avatarStackViewModel") or {}).get("text")
                    if isinstance(avatar_stack, dict)
                    else None
                )
                text_content = str(
                    (text_obj.get("content") if text_obj else None)
                    or (avatar_text_obj.get("content") if isinstance(avatar_text_obj, dict) else None)
                    or ""
                ).strip()
                a11y = str(part.get("accessibilityLabel") or "").strip()
                hint = a11y or text_content
                if not hint:
                    continue
                low_hint = hint.lower()
                has_channel_link = avatar_stack is not None or (
                    isinstance(text_obj, dict)
                    and "WEB_PAGE_TYPE_CHANNEL" in json.dumps(text_obj.get("commandRuns", ""), ensure_ascii=False)
                )
                icon_name = str((part.get("leadingIcon") or {}).get("name") or "")

                if has_channel_link:
                    if not artist and text_content:
                        artist = text_content
                elif "watching" in low_hint or "смотрят" in low_hint:
                    is_live = True
                    if not view_text:
                        view_text = format_view_count_label(text_content or hint)
                elif icon_name == "PLAY_ARROW_OUTLINED" or "view" in low_hint or "просмотр" in low_hint:
                    if not view_text:
                        view_text = format_view_count_label(text_content or hint)
                elif looks_like_relative_date(text_content) or looks_like_relative_date(a11y):
                    if not raw_pub:
                        raw_pub = text_content or a11y
                elif (
                    not artist
                    and idx == 0
                    and text_content
                    and not _PLAIN_NUMERIC_RE.match(text_content)
                ):
                    artist = text_content

    published_ago = format_relative_upload_date(published_text=raw_pub, is_live=is_live)
    return SearchResultEntry(
        id=vid,
        url=f"https://www.youtube.com/watch?v={vid}",
        title=title,
        artist=artist or default_artist,
        duration_seconds=duration_seconds,
        thumbnail_url=thumb,
        view_count_text=view_text,
        published_ago=published_ago,
        is_music=False,
    )


def _collect_nodes(elem: Any, out: list[tuple[str, dict[str, Any]]]) -> None:
    if isinstance(elem, dict):
        for key in ("videoRenderer", "gridVideoRenderer", "lockupViewModel", "channelRenderer"):
            val = elem.get(key)
            if isinstance(val, dict):
                out.append((key, val))
        for child in elem.values():
            _collect_nodes(child, out)
    elif isinstance(elem, list):
        for item in elem:
            _collect_nodes(item, out)


def extract_initial_data_json(html: str) -> str | None:
    """Extract balanced ytInitialData JSON object from YouTube HTML page."""
    for match in _INITIAL_DATA_RE.finditer(html):
        start = match.end() - 1
        depth = 0
        in_string = False
        escaped = False
        for i in range(start, len(html)):
            ch = html[i]
            if escaped:
                escaped = False
            elif ch == "\\" and in_string:
                escaped = True
            elif ch == '"':
                in_string = not in_string
            elif not in_string:
                if ch == "{":
                    depth += 1
                elif ch == "}":
                    depth -= 1
                    if depth == 0:
                        return html[start : i + 1]
    return None


def parse_youtube_search_payload(
    payload: str | dict[str, Any] | list[Any],
    *,
    default_artist: str = "",
    video_limit: int = 24,
) -> YoutubeSearchPage:
    """Parse InnerTube search or browse JSON into videos and channels."""
    if isinstance(payload, str):
        try:
            root = json.loads(payload)
        except Exception:
            return YoutubeSearchPage()
    else:
        root = payload

    nodes: list[tuple[str, dict[str, Any]]] = []
    _collect_nodes(root, nodes)

    seen_videos: set[str] = set()
    seen_channels: set[str] = set()
    videos: list[SearchResultEntry] = []
    channels: list[ChannelSearchEntry] = []

    for kind, obj in nodes:
        if kind in {"videoRenderer", "gridVideoRenderer"}:
            if len(videos) < video_limit:
                item = _parse_video_renderer_node(obj, seen_videos, default_artist=default_artist)
                if item is not None:
                    videos.append(item)
        elif kind == "lockupViewModel":
            if str(obj.get("contentType") or "") == "LOCKUP_CONTENT_TYPE_CHANNEL":
                if len(channels) < 20:
                    ch = _parse_lockup_channel_node(obj, seen_channels)
                    if ch is not None:
                        channels.append(ch)
            elif len(videos) < video_limit:
                item = _parse_lockup_video_node(obj, seen_videos, default_artist=default_artist)
                if item is not None:
                    videos.append(item)
        elif kind == "channelRenderer" and len(channels) < 20:
            ch = _parse_channel_renderer_node(obj, seen_channels)
            if ch is not None:
                channels.append(ch)

    return YoutubeSearchPage(videos=videos, channels=channels)


def parse_youtube_search_html(html: str, *, default_artist: str = "") -> YoutubeSearchPage:
    """Parse YouTube web search HTML containing ytInitialData."""
    blob = extract_initial_data_json(html)
    if not blob:
        return YoutubeSearchPage()
    return parse_youtube_search_payload(blob, default_artist=default_artist)


def _find_first_object_named(root: Any, key: str) -> dict[str, Any] | None:
    if isinstance(root, dict):
        candidate = root.get(key)
        if isinstance(candidate, dict):
            return candidate
        for child in root.values():
            found = _find_first_object_named(child, key)
            if found is not None:
                return found
    elif isinstance(root, list):
        for item in root:
            found = _find_first_object_named(item, key)
            if found is not None:
                return found
    return None


def _extract_popular_continuation_token(root: Any) -> str | None:
    modern_chips: list[dict[str, Any]] = []
    legacy_chips: list[dict[str, Any]] = []

    def _walk(elem: Any) -> None:
        if isinstance(elem, dict):
            if isinstance(elem.get("chipViewModel"), dict):
                modern_chips.append(elem["chipViewModel"])
            if isinstance(elem.get("chipCloudChipRenderer"), dict):
                legacy_chips.append(elem["chipCloudChipRenderer"])
            for v in elem.values():
                _walk(v)
        elif isinstance(elem, list):
            for item in elem:
                _walk(item)

    _walk(root)

    matched_modern = next(
        (c for c in modern_chips if str(c.get("text") or "").strip().lower() in {"popular", "популярные"}),
        modern_chips[1] if len(modern_chips) > 1 else None,
    )
    if matched_modern:
        token = (
            ((matched_modern.get("tapCommand") or {}).get("innertubeCommand") or {})
            .get("continuationCommand", {})
            .get("token")
        )
        if isinstance(token, str) and token.strip():
            return token.strip()

    matched_legacy = next(
        (
            c
            for c in legacy_chips
            if _extract_runs_or_simple_text(c.get("text")).strip().lower() in {"popular", "популярные"}
        ),
        legacy_chips[1] if len(legacy_chips) > 1 else None,
    )
    if matched_legacy:
        token = ((matched_legacy.get("navigationEndpoint") or {}).get("continuationCommand") or {}).get("token")
        if isinstance(token, str) and token.strip():
            return token.strip()
    return None


def _extract_videos_tab_params(root: Any) -> str | None:
    tabs: list[dict[str, Any]] = []

    def _walk(elem: Any) -> None:
        if isinstance(elem, dict):
            if isinstance(elem.get("tabRenderer"), dict):
                tabs.append(elem["tabRenderer"])
            for v in elem.values():
                _walk(v)
        elif isinstance(elem, list):
            for item in elem:
                _walk(item)

    _walk(root)
    vid_tab = next(
        (t for t in tabs if str(t.get("title") or "").strip().lower() in {"videos", "видео"}),
        None,
    )
    if not vid_tab:
        return None
    params = ((vid_tab.get("endpoint") or {}).get("browseEndpoint") or {}).get("params")
    return str(params).strip() if isinstance(params, str) and params.strip() else None


def parse_channel_browse_payload(
    payload: str | dict[str, Any], fallback: ChannelSearchEntry
) -> ChannelProfile | None:
    """Parse InnerTube channel browse payload into ChannelProfile."""
    if isinstance(payload, str):
        try:
            root = json.loads(payload)
        except Exception:
            return None
    else:
        root = payload

    ph_vm = _find_first_object_named(root, "pageHeaderViewModel")
    c4 = _find_first_object_named(root, "c4TabbedHeaderRenderer") if ph_vm is None else None

    title = fallback.title
    handle = fallback.handle
    subs = fallback.subscriber_count_text
    videos_count = ""
    description = fallback.description
    avatar_url = fallback.avatar_url
    banner_url = fallback.banner_url
    is_verified = fallback.is_verified

    if ph_vm is not None:
        title_obj = ((ph_vm.get("title") or {}).get("dynamicTextViewModel") or {}).get("text")
        if isinstance(title_obj, dict):
            cand = str(title_obj.get("content") or "").strip()
            if cand:
                title = cand
            if "CHECK_CIRCLE" in json.dumps(title_obj.get("attachmentRuns", ""), ensure_ascii=False).upper():
                is_verified = True

        banner_sources = ((ph_vm.get("banner") or {}).get("imageBannerViewModel") or {}).get("image", {}).get("sources")
        if isinstance(banner_sources, list) and banner_sources:
            picked = (banner_sources[2] if len(banner_sources) > 2 else banner_sources[-1])
            if isinstance(picked, dict):
                banner_url = normalize_youtube_image_url(picked.get("url")) or banner_url

        try:
            avatar_sources = ph_vm["image"]["decoratedAvatarViewModel"]["avatar"]["avatarViewModel"]["image"]["sources"]
            avatar_url = _last_thumb_url(avatar_sources) or avatar_url
        except (KeyError, TypeError):
            pass

        rows = ((ph_vm.get("metadata") or {}).get("contentMetadataViewModel") or {}).get("metadataRows")
        if isinstance(rows, list):
            for row in rows:
                if not isinstance(row, dict):
                    continue
                for part in row.get("metadataParts") or []:
                    text = str(((part or {}).get("text") or {}).get("content") or "").strip() if isinstance(part, dict) else ""
                    if not text:
                        continue
                    low = text.lower()
                    if text.startswith("@"):
                        handle = text
                    elif "subscriber" in low or "подписч" in low:
                        subs = format_subscribers_label(text)
                    elif "video" in low or "видео" in low:
                        videos_count = format_videos_count_label(text)

        desc_cand = str(
            (((ph_vm.get("description") or {}).get("descriptionPreviewViewModel") or {}).get("description") or {}).get("content")
            or ""
        ).strip()
        if desc_cand:
            description = desc_cand
    elif c4 is not None:
        c4_title = str(c4.get("title") or "").strip()
        if c4_title:
            title = c4_title
        h = _extract_runs_or_simple_text(c4.get("channelHandleText")).strip()
        if h:
            handle = h
        s = _extract_runs_or_simple_text(c4.get("subscriberCountText")).strip()
        if s:
            subs = format_subscribers_label(s)
        vc = _extract_runs_or_simple_text(c4.get("videosCountText")).strip()
        if vc:
            videos_count = format_videos_count_label(vc)
        banner_url = _last_thumb_url((c4.get("banner") or {}).get("thumbnails")) or banner_url
        avatar_url = _last_thumb_url((c4.get("avatar") or {}).get("thumbnails")) or avatar_url

    latest_page = parse_youtube_search_payload(root, default_artist=title, video_limit=30)
    popular_token = _extract_popular_continuation_token(root)
    videos_tab_params = _extract_videos_tab_params(root)

    return ChannelProfile(
        channel_id=fallback.channel_id,
        title=title,
        handle=handle,
        subscriber_count_text=subs,
        video_count_text=videos_count,
        description=description,
        avatar_url=avatar_url,
        banner_url=banner_url,
        is_verified=is_verified,
        latest_videos=latest_page.videos,
        popular_token=popular_token,
        videos_tab_params=videos_tab_params,
    )


def parse_channel_browse_html(html: str, fallback: ChannelSearchEntry) -> ChannelProfile | None:
    """Parse channel /videos HTML containing ytInitialData."""
    blob = extract_initial_data_json(html)
    if not blob:
        return None
    return parse_channel_browse_payload(blob, fallback)


def _build_urllib_opener(proxy_setting: str = "auto") -> urllib.request.OpenerDirector:
    eff_proxy = resolve_effective_proxy(proxy_setting)
    handlers: list[urllib.request.BaseHandler] = []
    if eff_proxy == "":
        handlers.append(urllib.request.ProxyHandler({}))
    elif eff_proxy:
        handlers.append(urllib.request.ProxyHandler({"http": eff_proxy, "https": eff_proxy}))
    return urllib.request.build_opener(*handlers)


def _post_innertube(
    endpoint: str, payload: dict[str, Any], *, proxy_setting: str = "auto", timeout: float = 10.0
) -> str:
    url = f"https://www.youtube.com/youtubei/v1/{endpoint}?prettyPrint=false"
    body = {
        "context": {
            "client": {
                "clientName": "WEB",
                "clientVersion": "2.20261125.00.00",
                "hl": "en",
                "gl": "US",
            }
        },
        **payload,
    }
    data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=data,
        method="POST",
        headers={
            "Content-Type": "application/json; charset=UTF-8",
            "User-Agent": YOUTUBE_WEB_USER_AGENT,
            "Cookie": "SOCS=CAI",
        },
    )
    opener = _build_urllib_opener(proxy_setting)
    with opener.open(req, timeout=timeout) as resp:
        return resp.read().decode("utf-8", errors="replace")


def _fetch_http_text(
    url: str,
    *,
    proxy_setting: str = "auto",
    headers: dict[str, str] | None = None,
    timeout: float = 10.0,
) -> str:
    req_headers = {
        "User-Agent": YOUTUBE_WEB_USER_AGENT,
        "Accept-Language": "en-US,en;q=0.9",
        "Cookie": "SOCS=CAI",
    }
    if headers:
        req_headers.update(headers)
    req = urllib.request.Request(url, headers=req_headers, method="GET")
    opener = _build_urllib_opener(proxy_setting)
    with opener.open(req, timeout=timeout) as resp:
        return resp.read().decode("utf-8", errors="replace")


def parse_ytdlp_search_json(raw_json: str, *, is_music: bool = False) -> list[SearchResultEntry]:
    """Parse yt-dlp --flat-playlist --dump-single-json output into SearchResultEntry list."""
    try:
        root = json.loads(raw_json)
    except Exception:
        return []
    entries = root.get("entries")
    if not isinstance(entries, list):
        return []

    out: list[SearchResultEntry] = []
    for item in entries:
        if not isinstance(item, dict):
            continue
        if str(item.get("ie_key") or "").lower() == "youtubetab":
            continue
        vid = str(item.get("id") or "").strip()
        raw_url = str(item.get("webpage_url") or item.get("url") or "").strip()
        if any(marker in raw_url.lower() for marker in ("/browse/", "/channel/", "/@")):
            continue
        if raw_url.lower().startswith("http"):
            entry_url = raw_url
        elif len(vid) >= 6:
            host = "https://music.youtube.com" if is_music else "https://www.youtube.com"
            entry_url = f"{host}/watch?v={vid}"
        else:
            continue

        title = str(item.get("title") or "").strip()
        if not title or title in {"[Private video]", "[Deleted video]", "[Unavailable video]"}:
            continue

        artist = str(item.get("uploader") or item.get("channel") or item.get("artist") or "").strip()
        try:
            duration = int(float(item.get("duration") or 0))
        except (TypeError, ValueError):
            duration = 0

        thumb = normalize_youtube_image_url(item.get("thumbnail"))
        if not thumb:
            thumb = _last_thumb_url(item.get("thumbnails"))
        if not thumb and len(vid) == 11:
            thumb = f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"

        view_text = format_compact_views(item.get("view_count"))
        is_live = "is_live" in str(item.get("live_status") or "").lower()
        ts = item.get("timestamp")
        try:
            ts_val = float(ts) if ts is not None else None
        except (TypeError, ValueError):
            ts_val = None
        rel_year = item.get("release_year")
        try:
            year_val = int(rel_year) if rel_year is not None else None
        except (TypeError, ValueError):
            year_val = None

        published_ago = format_relative_upload_date(
            published_text=item.get("published_time"),
            timestamp_seconds=ts_val,
            upload_date_yyyymmdd=item.get("upload_date"),
            release_year=year_val,
            is_live=is_live,
        )

        out.append(
            SearchResultEntry(
                id=vid or entry_url,
                url=entry_url,
                title=title,
                artist=artist,
                duration_seconds=duration,
                thumbnail_url=thumb,
                view_count_text=view_text,
                published_ago=published_ago,
                is_music=is_music,
            )
        )
    return out


def parse_ytmusic_search_payload(raw_json: str, *, limit: int = 20) -> list[SearchResultEntry]:
    """Parse music.youtube.com WEB_REMIX search JSON into SearchResultEntry list."""
    try:
        root = json.loads(raw_json)
    except Exception:
        return []

    items: list[dict[str, Any]] = []

    def _walk(elem: Any) -> None:
        if isinstance(elem, dict):
            item = elem.get("musicResponsiveListItemRenderer")
            if isinstance(item, dict):
                items.append(item)
            for v in elem.values():
                _walk(v)
        elif isinstance(elem, list):
            for child in elem:
                _walk(child)

    _walk(root)
    results: list[SearchResultEntry] = []
    seen: set[str] = set()
    for item in items:
        vid = str((item.get("playlistItemData") or {}).get("videoId") or "").strip()
        if not vid or vid in seen:
            continue
        cols = item.get("flexColumns") or []
        col_texts: list[str] = []
        for col in cols:
            if not isinstance(col, dict):
                continue
            runs = ((col.get("musicResponsiveListItemFlexColumnRenderer") or {}).get("text") or {}).get("runs") or []
            col_texts.append("".join(str(r.get("text") or "") for r in runs if isinstance(r, dict)).strip())
        title = col_texts[0] if col_texts else ""
        if not title:
            continue
        seen.add(vid)

        meta_line = col_texts[1] if len(col_texts) > 1 else ""
        parts = [p.strip() for p in meta_line.split("•") if p.strip()]
        duration_seconds = 0
        artist_parts: list[str] = []
        for p in parts:
            dur = parse_duration_text(p)
            if dur > 0 and duration_seconds == 0:
                duration_seconds = dur
            elif not artist_parts:
                artist_parts.append(p)
        artist = artist_parts[0] if artist_parts else ""
        plays_raw = col_texts[2] if len(col_texts) > 2 else ""
        view_text = plays_raw.replace("plays", "прослушиваний").strip() if plays_raw else ""

        thumbs = (((item.get("thumbnail") or {}).get("musicThumbnailRenderer") or {}).get("thumbnail") or {}).get("thumbnails")
        thumb = _last_thumb_url(thumbs) or f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"

        results.append(
            SearchResultEntry(
                id=vid,
                url=f"https://music.youtube.com/watch?v={vid}",
                title=title,
                artist=artist,
                duration_seconds=duration_seconds,
                thumbnail_url=thumb,
                view_count_text=view_text,
                published_ago="",
                is_music=True,
            )
        )
        if len(results) >= limit:
            break
    return results


def _search_ytmusic_innertube(query: str, *, proxy_setting: str = "auto") -> list[SearchResultEntry]:
    body = json.dumps(
        {
            "context": {
                "client": {
                    "clientName": "WEB_REMIX",
                    "clientVersion": "1.20261125.01.00",
                    "hl": "en",
                    "gl": "US",
                }
            },
            "query": query,
            "params": "EgWKAQIIAWoMEAMQBBAJEAoQBRAV",
        }
    ).encode("utf-8")
    req = urllib.request.Request(
        "https://music.youtube.com/youtubei/v1/search?prettyPrint=false",
        data=body,
        method="POST",
        headers={
            "Content-Type": "application/json; charset=UTF-8",
            "User-Agent": YOUTUBE_WEB_USER_AGENT,
            "Origin": "https://music.youtube.com",
            "Cookie": "SOCS=CAI",
        },
    )
    opener = _build_urllib_opener(proxy_setting)
    with opener.open(req, timeout=10.0) as resp:
        raw_json = resp.read().decode("utf-8", errors="replace")
    return parse_ytmusic_search_payload(raw_json)


def _run_ytdlp_flat_search(
    yt_dlp_bin: str,
    target: str,
    *,
    is_music: bool = False,
    proxy_setting: str = "auto",
    cookies_browser: str = "none",
    cookies_file: str | None = None,
    timeout: float = 20.0,
) -> list[SearchResultEntry]:
    cmd = [yt_dlp_bin, "--dump-single-json", "--flat-playlist", "--no-warnings", "--no-check-certificates"]
    append_net_and_runtime_args(
        cmd,
        proxy_setting=proxy_setting,
        cookies_browser=cookies_browser,
        cookies_file=cookies_file,
    )
    cmd.append(target)
    proc = subprocess.run(
        cmd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        env=_clean_subprocess_env(),
        timeout=timeout,
        **_win_no_window_kwargs(),
    )
    if proc.returncode != 0:
        return []
    raw_json = _decode_subprocess_bytes(proc.stdout)
    return parse_ytdlp_search_json(raw_json, is_music=is_music)


def search_youtube(
    query: str,
    *,
    mode: str = "youtube",
    yt_dlp_bin: str = "yt-dlp",
    proxy_setting: str = "auto",
    cookies_browser: str = "none",
    cookies_file: str | None = None,
) -> YoutubeSearchPage:
    """Search YouTube videos, YouTube Music tracks, or creator channels."""
    cleaned = query.strip()
    if not cleaned:
        return YoutubeSearchPage()

    norm_mode = (mode or "youtube").strip().lower()
    if norm_mode == "authors":
        try:
            raw = _post_innertube(
                "search",
                {"query": cleaned, "params": CHANNEL_SEARCH_PARAMS},
                proxy_setting=proxy_setting,
            )
            page = parse_youtube_search_payload(raw)
            if page.channels or page.videos:
                return YoutubeSearchPage(videos=[], channels=page.channels)
        except Exception:
            pass
        try:
            encoded = urllib.parse.quote_plus(cleaned)
            html = _fetch_http_text(
                f"https://www.youtube.com/results?search_query={encoded}&hl=en&sp={CHANNEL_SEARCH_SP}",
                proxy_setting=proxy_setting,
            )
            page = parse_youtube_search_html(html)
            return YoutubeSearchPage(videos=[], channels=page.channels)
        except Exception:
            return YoutubeSearchPage()

    if norm_mode == "music":
        try:
            items = _search_ytmusic_innertube(cleaned, proxy_setting=proxy_setting)
            if items:
                return YoutubeSearchPage(videos=items, channels=[])
        except Exception:
            pass
        encoded = urllib.parse.quote_plus(cleaned)
        items = _run_ytdlp_flat_search(
            yt_dlp_bin,
            f"https://music.youtube.com/search?q={encoded}",
            is_music=True,
            proxy_setting=proxy_setting,
            cookies_browser=cookies_browser,
            cookies_file=cookies_file,
        )
        if not items:
            items = _run_ytdlp_flat_search(
                yt_dlp_bin,
                f"ytsearch15:{cleaned}",
                is_music=True,
                proxy_setting=proxy_setting,
                cookies_browser=cookies_browser,
                cookies_file=cookies_file,
            )
        return YoutubeSearchPage(videos=items, channels=[])

    # Default YouTube search: InnerTube returns both dated videos and creator cards.
    try:
        raw = _post_innertube("search", {"query": cleaned}, proxy_setting=proxy_setting)
        page = parse_youtube_search_payload(raw)
        if page.videos or page.channels:
            return page
    except Exception:
        pass
    try:
        encoded = urllib.parse.quote_plus(cleaned)
        html = _fetch_http_text(
            f"https://www.youtube.com/results?search_query={encoded}&hl=en",
            proxy_setting=proxy_setting,
        )
        page = parse_youtube_search_html(html)
        if page.videos or page.channels:
            return page
    except Exception:
        pass

    fallback_videos = _run_ytdlp_flat_search(
        yt_dlp_bin,
        f"ytsearch15:{cleaned}",
        is_music=False,
        proxy_setting=proxy_setting,
        cookies_browser=cookies_browser,
        cookies_file=cookies_file,
    )
    return YoutubeSearchPage(videos=fallback_videos, channels=[])


def fetch_channel_profile(
    channel: ChannelSearchEntry, *, proxy_setting: str = "auto"
) -> ChannelProfile:
    """Fetch full channel header + latest videos list (+ popular continuation token)."""
    profile: ChannelProfile | None = None
    try:
        raw = _post_innertube(
            "browse",
            {"browseId": channel.channel_id, "params": DEFAULT_CHANNEL_VIDEOS_PARAMS},
            proxy_setting=proxy_setting,
        )
        if raw.strip():
            profile = parse_channel_browse_payload(raw, channel)
    except Exception:
        profile = None

    if profile is None or (not profile.latest_videos and profile.videos_tab_params):
        alt_params = profile.videos_tab_params if profile else None
        if alt_params and alt_params != DEFAULT_CHANNEL_VIDEOS_PARAMS:
            try:
                raw_alt = _post_innertube(
                    "browse",
                    {"browseId": channel.channel_id, "params": alt_params},
                    proxy_setting=proxy_setting,
                )
                if raw_alt.strip():
                    parsed_alt = parse_channel_browse_payload(raw_alt, channel)
                    if parsed_alt is not None:
                        profile = parsed_alt
            except Exception:
                pass

    if profile is None:
        html = _fetch_http_text(
            f"https://www.youtube.com/channel/{channel.channel_id}/videos?hl=en",
            proxy_setting=proxy_setting,
        )
        if html.strip():
            profile = parse_channel_browse_html(html, channel)

    if profile is None:
        raise RuntimeError("Не удалось загрузить профиль автора.")
    return profile


def fetch_channel_popular(
    token: str, channel_title: str = "", *, proxy_setting: str = "auto"
) -> list[SearchResultEntry]:
    """Load popular uploads for a channel via its continuation token."""
    raw = _post_innertube(
        "browse",
        {"continuation": token},
        proxy_setting=proxy_setting,
    )
    if not raw.strip():
        return []
    return parse_youtube_search_payload(raw, default_artist=channel_title, video_limit=30).videos


def find_new_videos_since(
    latest_videos: list[SearchResultEntry],
    last_seen_video_id: str | None,
    max_items: int = 3,
) -> list[SearchResultEntry]:
    """Return newly published videos preceding last_seen_video_id."""
    if not latest_videos or not last_seen_video_id:
        return []
    collected: list[SearchResultEntry] = []
    for video in latest_videos:
        if video.id == last_seen_video_id:
            break
        collected.append(video)
        if len(collected) >= max_items:
            break
    return collected


def _extract_http_headers(obj: Any, fallback: dict[str, str] | None = None) -> dict[str, str]:
    merged: dict[str, str] = dict(fallback or {})
    if isinstance(obj, dict):
        hdrs = obj.get("http_headers")
        if isinstance(hdrs, dict):
            for k, v in hdrs.items():
                ks = str(k or "").strip()
                vs = str(v or "").strip()
                if ks and vs and ks.lower() not in {"host", "connection", "range", "content-length"}:
                    merged[ks] = vs
    return merged


def _extract_user_agent(obj: Any) -> str | None:
    if not isinstance(obj, dict):
        return None
    headers = obj.get("http_headers")
    if not isinstance(headers, dict):
        return None
    ua = headers.get("User-Agent") or headers.get("user-agent")
    cleaned = str(ua or "").strip()
    return cleaned or None


def _is_playable_http(url: Any) -> str | None:
    cleaned = str(url or "").strip()
    return cleaned if cleaned.lower().startswith("http") else None


def parse_direct_stream_bundle(
    raw_json: str, *, is_audio_only: bool = False
) -> ResolvedStreamBundle | None:
    """Extract highest smoothness playable URL pair (up to 1080p60 DASH or progressive)."""
    try:
        root = json.loads(raw_json)
    except Exception:
        return None
    if not isinstance(root, dict):
        return None

    root_ua = _extract_user_agent(root)
    root_headers = _extract_http_headers(root)
    req_formats = [item for item in (root.get("requested_formats") or []) if isinstance(item, dict)]

    if req_formats:
        if is_audio_only:
            audio_fmt = next(
                (
                    f
                    for f in reversed(req_formats)
                    if _is_playable_http(f.get("url"))
                    and str(f.get("acodec") or "") not in {"", "none"}
                ),
                next((f for f in reversed(req_formats) if _is_playable_http(f.get("url"))), None),
            )
            if audio_fmt:
                return ResolvedStreamBundle(
                    stream_url=str(audio_fmt["url"]).strip(),
                    audio_stream_url=None,
                    user_agent=_extract_user_agent(audio_fmt) or root_ua,
                    headers=_extract_http_headers(audio_fmt, root_headers),
                )
        else:
            video_fmt = next(
                (
                    f
                    for f in req_formats
                    if _is_playable_http(f.get("url"))
                    and str(f.get("vcodec") or "") not in {"", "none"}
                ),
                None,
            )
            video_url = str(video_fmt["url"]).strip() if video_fmt else ""
            audio_fmt = next(
                (
                    f
                    for f in req_formats
                    if _is_playable_http(f.get("url"))
                    and str(f.get("acodec") or "") not in {"", "none"}
                    and (
                        str(f.get("vcodec") or "") in {"", "none"}
                        or str(f.get("url") or "").strip() != video_url
                    )
                ),
                None,
            )
            if video_url:
                audio_url = str(audio_fmt["url"]).strip() if audio_fmt else None
                if audio_url == video_url:
                    audio_url = None
                return ResolvedStreamBundle(
                    stream_url=video_url,
                    audio_stream_url=audio_url,
                    user_agent=_extract_user_agent(video_fmt) or _extract_user_agent(audio_fmt) or root_ua,
                    height=video_fmt.get("height"),
                    fps=video_fmt.get("fps"),
                    headers=_extract_http_headers(video_fmt, root_headers),
                    audio_headers=_extract_http_headers(audio_fmt, root_headers) if audio_url else {},
                )

    top_url = _is_playable_http(root.get("url"))
    if top_url:
        return ResolvedStreamBundle(
            stream_url=top_url,
            audio_stream_url=None,
            user_agent=root_ua,
            height=root.get("height"),
            fps=root.get("fps"),
            headers=root_headers,
        )

    formats = [f for f in (root.get("formats") or []) if isinstance(f, dict)]
    if is_audio_only:
        audio_only = [
            f
            for f in formats
            if _is_playable_http(f.get("url"))
            and str(f.get("acodec") or "") not in {"", "none"}
            and str(f.get("vcodec") or "") in {"", "none"}
            and "m3u8" not in str(f.get("protocol") or "").lower()
        ]
        if audio_only:
            picked = audio_only[-1]
            return ResolvedStreamBundle(
                stream_url=str(picked["url"]).strip(),
                audio_stream_url=None,
                user_agent=_extract_user_agent(picked) or root_ua,
                headers=_extract_http_headers(picked, root_headers),
            )
    else:
        video_candidates = [
            f
            for f in formats
            if _is_playable_http(f.get("url"))
            and str(f.get("vcodec") or "") not in {"", "none"}
            and not str(f.get("vcodec") or "").startswith("av01")
            and "m3u8" not in str(f.get("protocol") or "").lower()
            and int(f.get("height") or 0) <= 1080
        ]
        audio_candidates = [
            f
            for f in formats
            if _is_playable_http(f.get("url"))
            and str(f.get("acodec") or "") not in {"", "none"}
            and str(f.get("vcodec") or "") in {"", "none"}
            and "m3u8" not in str(f.get("protocol") or "").lower()
        ]
        if video_candidates and audio_candidates:
            best_v = max(
                video_candidates,
                key=lambda f: (
                    1 if str(f.get("vcodec") or "").startswith("avc1") else 0,
                    int(f.get("height") or 0),
                    float(f.get("fps") or 0.0),
                ),
            )
            best_a = max(
                audio_candidates,
                key=lambda f: (1 if str(f.get("ext") or "") == "m4a" else 0, float(f.get("abr") or 0.0)),
            )
            return ResolvedStreamBundle(
                stream_url=str(best_v["url"]).strip(),
                audio_stream_url=str(best_a["url"]).strip(),
                user_agent=_extract_user_agent(best_v) or _extract_user_agent(best_a) or root_ua,
                height=best_v.get("height"),
                fps=best_v.get("fps"),
                headers=_extract_http_headers(best_v, root_headers),
                audio_headers=_extract_http_headers(best_a, root_headers),
            )

        progressive = [
            f
            for f in formats
            if _is_playable_http(f.get("url"))
            and str(f.get("vcodec") or "") not in {"", "none"}
            and str(f.get("acodec") or "") not in {"", "none"}
            and int(f.get("height") or 0) <= 1080
        ]
        if progressive:
            picked = max(progressive, key=lambda f: int(f.get("height") or 0))
            return ResolvedStreamBundle(
                stream_url=str(picked["url"]).strip(),
                audio_stream_url=None,
                user_agent=_extract_user_agent(picked) or root_ua,
                height=picked.get("height"),
                fps=picked.get("fps"),
                headers=_extract_http_headers(picked, root_headers),
            )

    return None


def resolve_online_streams(
    yt_dlp_bin: str,
    url: str,
    *,
    is_audio_only: bool = False,
    proxy_setting: str = "auto",
    cookies_browser: str = "none",
    cookies_file: str | None = None,
    timeout: float = 25.0,
) -> ResolvedStreamBundle:
    """Resolve direct 1080p60 video+audio or audio-only URLs via yt-dlp -J."""
    fmt_selector = (
        "bestaudio[ext=m4a]/bestaudio/best"
        if is_audio_only
        else (
            "bestvideo[height<=1080][vcodec^=avc1]+bestaudio[ext=m4a]/"
            "bestvideo[height<=1080][vcodec!*=av01]+bestaudio/"
            "best[height<=1080]/best"
        )
    )
    cmd = [
        yt_dlp_bin,
        "--dump-single-json",
        "--no-playlist",
        "--no-warnings",
        "-f",
        fmt_selector,
    ]
    append_net_and_runtime_args(
        cmd,
        proxy_setting=proxy_setting,
        cookies_browser=cookies_browser,
        cookies_file=cookies_file,
    )
    cmd.append(url)
    proc = subprocess.run(
        cmd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        env=_clean_subprocess_env(),
        timeout=timeout,
        **_win_no_window_kwargs(),
    )
    if proc.returncode != 0:
        err = _decode_subprocess_bytes(proc.stderr).strip()
        raise RuntimeError(err or "Не удалось получить поток для воспроизведения.")
    bundle = parse_direct_stream_bundle(
        _decode_subprocess_bytes(proc.stdout),
        is_audio_only=is_audio_only,
    )
    if bundle is None:
        raise RuntimeError("Не найден совместимый поток для онлайн-проигрывания.")
    return bundle


def parse_semver(raw: str) -> tuple[int, int, int, bool, str]:
    """Parse semver tag string into comparable tuple."""
    cleaned = raw.strip().lstrip("vV")
    if cleaned.endswith("-demo"):
        cleaned = cleaned[: -len("-demo")]
    core, _, pre = cleaned.partition("-")
    parts: list[int] = []
    for piece in core.split("."):
        try:
            parts.append(int(piece))
        except ValueError:
            parts.append(0)
    while len(parts) < 3:
        parts.append(0)
    return (parts[0], parts[1], parts[2], bool(pre.strip()), pre.strip().lower())


def is_remote_newer(current_version: str, remote_tag: str) -> bool:
    """Return True if remote_tag is strictly newer than current_version."""
    cur_maj, cur_min, cur_pat, cur_pre, cur_lbl = parse_semver(current_version)
    rem_maj, rem_min, rem_pat, rem_pre, rem_lbl = parse_semver(remote_tag)
    if (rem_maj, rem_min, rem_pat) != (cur_maj, cur_min, cur_pat):
        return (rem_maj, rem_min, rem_pat) > (cur_maj, cur_min, cur_pat)
    if cur_pre != rem_pre:
        return not rem_pre
    return rem_lbl > cur_lbl


def _pick_desktop_release_asset(assets: list[Any]) -> dict[str, Any] | None:
    dict_assets = [a for a in assets if isinstance(a, dict)]
    for ext in (".exe", ".zip"):
        matched = next(
            (a for a in dict_assets if str(a.get("name") or "").lower().endswith(ext)),
            None,
        )
        if matched is not None:
            return matched
    return dict_assets[0] if dict_assets else None


def parse_github_release_json(raw_json: str, current_version: str) -> ReleaseUpdateInfo | None:
    """Parse GitHub releases/latest JSON response into ReleaseUpdateInfo."""
    try:
        root = json.loads(raw_json)
    except Exception:
        return None
    if not isinstance(root, dict):
        return None
    tag_name = str(root.get("tag_name") or "").strip()
    if not tag_name:
        return None
    release_name = str(root.get("name") or "").strip() or tag_name
    notes = str(root.get("body") or "").strip()
    html_url = str(root.get("html_url") or "").strip()
    asset = _pick_desktop_release_asset(root.get("assets") or [])
    return ReleaseUpdateInfo(
        tag_name=tag_name,
        release_name=release_name,
        notes=notes,
        html_url=html_url,
        asset_url=asset.get("browser_download_url") if asset else None,
        asset_name=asset.get("name") if asset else None,
        asset_size_bytes=int(asset.get("size") or 0) if asset else 0,
        is_newer_than_current=is_remote_newer(current_version, tag_name),
    )


def check_latest_github_release(
    current_version: str,
    repo_slug: str = DEFAULT_DESKTOP_REPO_SLUG,
    *,
    proxy_setting: str = "auto",
) -> ReleaseUpdateInfo:
    """Check latest GitHub release for the desktop app (API with web fallback)."""
    try:
        raw = _fetch_http_text(
            f"https://api.github.com/repos/{repo_slug}/releases/latest",
            proxy_setting=proxy_setting,
            headers={
                "Accept": "application/vnd.github+json",
                "X-GitHub-Api-Version": "2022-11-28",
            },
        )
        info = parse_github_release_json(raw, current_version)
        if info is not None:
            return info
    except urllib.error.HTTPError:
        pass

    opener = _build_urllib_opener(proxy_setting)
    req = urllib.request.Request(
        f"https://github.com/{repo_slug}/releases/latest",
        headers={"User-Agent": YOUTUBE_WEB_USER_AGENT},
        method="GET",
    )
    with opener.open(req, timeout=10.0) as resp:
        final_url = resp.geturl()
    marker = "/releases/tag/"
    idx = final_url.lower().find(marker)
    if idx < 0:
        raise RuntimeError("Не удалось определить последний релиз на GitHub.")
    tag = final_url[idx + len(marker) :].split("?", 1)[0].split("#", 1)[0].strip("/")
    if not tag:
        raise RuntimeError("Не найден тег последнего релиза на GitHub.")
    return ReleaseUpdateInfo(
        tag_name=tag,
        release_name=f"Release {tag}",
        notes="",
        html_url=final_url,
        is_newer_than_current=is_remote_newer(current_version, tag),
    )
