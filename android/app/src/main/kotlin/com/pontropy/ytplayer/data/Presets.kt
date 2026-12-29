package com.pontropy.ytplayer.data

import java.net.URI

enum class AppSection(val id: String, val title: String) {
    VIDEO("video", "ВИДЕО"),
    MUSIC("music", "МУЗЫКА");

    companion object {
        fun fromId(id: String?): AppSection =
            entries.firstOrNull { it.id == id } ?: VIDEO
    }
}

enum class MediaPlatform(val id: String, val label: String, val badge: String) {
    YOUTUBE("youtube", "YouTube", "YouTube"),
    YOUTUBE_MUSIC("ytmusic", "YouTube Music", "YT Music"),
    SOUNDCLOUD("soundcloud", "SoundCloud", "SoundCloud"),
    SPOTIFY("spotify", "Spotify", "Spotify");

    companion object {
        fun fromId(id: String?): MediaPlatform =
            entries.firstOrNull { it.id == id } ?: YOUTUBE
    }
}

enum class UrlKind {
    YOUTUBE,
    YOUTUBE_MUSIC,
    SOUNDCLOUD,
    SPOTIFY,
    OTHER_HTTP,
}

enum class QualityPreset(
    val id: String,
    val label: String,
    val shortLabel: String,
    val description: String,
    val isAudioOnly: Boolean,
) {
    VIDEO_360P(
        id = "360p",
        label = "Видео 360p (.mp4)",
        shortLabel = "360p",
        description = "Компактное видео до 360p (.mp4)",
        isAudioOnly = false,
    ),
    VIDEO_720P(
        id = "720p",
        label = "Видео 720p HD (.mp4)",
        shortLabel = "720p",
        description = "HD видео до 720p (.mp4)",
        isAudioOnly = false,
    ),
    VIDEO_1080P(
        id = "1080p",
        label = "Видео 1080p FullHD (.mp4)",
        shortLabel = "1080p",
        description = "FullHD до 1080p (.mp4)",
        isAudioOnly = false,
    ),
    VIDEO_1440P(
        id = "1440p",
        label = "Видео 2K 1440p (.mp4)",
        shortLabel = "2K 1440p",
        description = "2K QHD до 1440p (.mp4)",
        isAudioOnly = false,
    ),
    VIDEO_2160P(
        id = "2160p",
        label = "Видео 4K 2160p (.mp4)",
        shortLabel = "4K 2160p",
        description = "4K UltraHD до 2160p (.mp4)",
        isAudioOnly = false,
    ),
    VIDEO_MAX(
        id = "max",
        label = "Видео максимум (.mp4)",
        shortLabel = "Макс MP4",
        description = "Лучшее доступное видео без ограничения разрешения (.mp4)",
        isAudioOnly = false,
    ),
    VIDEO_H264_30("h264_30", "H.264 · ≤30 FPS", "H.264 · ≤30 FPS", "Максимальное разрешение · H.264 · ≤30 FPS", false),
    VIDEO_H264_60("h264_60", "H.264 · 48–60 FPS", "H.264 · 48–60 FPS", "Максимальное разрешение · H.264 · 48–60 FPS", false),
    VIDEO_VP9_30("vp9_30", "VP9 · ≤30 FPS", "VP9 · ≤30 FPS", "Максимальное разрешение · VP9 · ≤30 FPS", false),
    VIDEO_VP9_60("vp9_60", "VP9 · 48–60 FPS", "VP9 · 48–60 FPS", "Максимальное разрешение · VP9 · 48–60 FPS", false),
    VIDEO_AV1_30("av1_30", "AV1 · ≤30 FPS", "AV1 · ≤30 FPS", "Максимальное разрешение · AV1 · ≤30 FPS", false),
    VIDEO_AV1_60("av1_60", "AV1 · 48–60 FPS", "AV1 · 48–60 FPS", "Максимальное разрешение · AV1 · 48–60 FPS", false),
    AUDIO_SOURCE("audio_source", "Исходный звук", "Исходный", "Исходный кодек, когда он поддерживается", true),
    AUDIO_MP3(
        id = "audio_mp3",
        label = "Аудио MP3 (YT Music)",
        shortLabel = "MP3",
        description = "Только звук: лучший VBR (~V0), обложка и теги",
        isAudioOnly = true,
    ),
    AUDIO_FLAC(
        id = "audio_flac",
        label = "Аудио FLAC (YT Music)",
        shortLabel = "FLAC",
        description = "Перекодирование из лучшего потока во FLAC + обложка и теги",
        isAudioOnly = true,
    ),
    AUDIO_M4A(
        id = "audio_m4a",
        label = "Аудио M4A / AAC (YT Music)",
        shortLabel = "M4A",
        description = "Лучший поток AAC (.m4a) + обложка и теги",
        isAudioOnly = true,
    ),
    AUDIO_OPUS(
        id = "audio_opus",
        label = "Аудио OPUS (YT Music)",
        shortLabel = "OPUS",
        description = "Максимальное качество OPUS + обложка и теги",
        isAudioOnly = true,
    );

    companion object {
        val codecModes = mapOf(
            VIDEO_H264_30 to ("avc" to 30),
            VIDEO_H264_60 to ("avc" to 60),
            VIDEO_VP9_30 to ("vp9" to 30),
            VIDEO_VP9_60 to ("vp9" to 60),
            VIDEO_AV1_30 to ("av01" to 30),
            VIDEO_AV1_60 to ("av01" to 60),
        )

        val videoEntries: List<QualityPreset>
            get() = entries.filterNot { it.isAudioOnly }

        val musicEntries: List<QualityPreset>
            get() = entries.filter { it.isAudioOnly }

        fun fromId(id: String?): QualityPreset =
            entries.firstOrNull { it.id == id } ?: VIDEO_MAX

        fun fromIdOrNull(id: String?): QualityPreset? =
            entries.firstOrNull { it.id == id }
    }
}

enum class AudioTrackMode(
    val id: String,
    val label: String,
    val shortLabel: String,
) {
    ORIGINAL(
        id = "original",
        label = "Оригинал (без AI-дубляжа)",
        shortLabel = "Оригинал",
    ),
    RUSSIAN(
        id = "ru",
        label = "Русская озвучка",
        shortLabel = "Русская",
    );

    companion object {
        fun fromId(id: String?): AudioTrackMode =
            entries.firstOrNull { it.id == id } ?: ORIGINAL
    }
}

data class AudioTrackOption(
    val code: String,
    val label: String,
    val isOriginal: Boolean = false,
)

object AudioLanguages {
    const val ORIGINAL = "original"
    const val RUSSIAN = "ru"

    private val langRegex = Regex("^[a-z]{2,3}(?:-[a-z0-9]{2,8})?$")

    private val displayNames = mapOf(
        "ru" to "Русский",
        "en" to "English",
        "uk" to "Українська",
        "es" to "Español",
        "de" to "Deutsch",
        "fr" to "Français",
        "ja" to "日本語",
        "ko" to "한국어",
        "zh" to "中文",
        "pt" to "Português",
        "it" to "Italiano",
        "tr" to "Türkçe",
        "pl" to "Polski",
        "ar" to "العربية",
        "hi" to "हिन्दी",
    )

    val commonCodes: List<String> = listOf(ORIGINAL, RUSSIAN, "en", "uk", "es", "de", "fr", "ja")

    fun normalizeCode(raw: String?): String {
        val cleaned = raw?.trim()?.lowercase().orEmpty()
        if (cleaned == ORIGINAL) return ORIGINAL
        if (langRegex.matches(cleaned)) return cleaned
        return ORIGINAL
    }

    fun isValidCodeOrNull(raw: String?): String? {
        val cleaned = raw?.trim()?.lowercase().orEmpty()
        if (cleaned == ORIGINAL) return ORIGINAL
        return if (langRegex.matches(cleaned)) cleaned else null
    }

    fun formatLabel(code: String, note: String = ""): String {
        val norm = normalizeCode(code)
        if (norm == ORIGINAL) return AudioTrackMode.ORIGINAL.label
        val base = norm.substringBefore('-')
        val name = displayNames[norm] ?: displayNames[base] ?: norm.uppercase()
        val low = note.lowercase()
        val qualifier = when {
            "original" in low -> ", оригинал"
            "dub" in low -> ", дубляж"
            else -> ""
        }
        return "$name ($norm$qualifier)"
    }

    fun shortLabel(code: String): String {
        val norm = normalizeCode(code)
        return when (norm) {
            ORIGINAL -> AudioTrackMode.ORIGINAL.shortLabel
            RUSSIAN -> AudioTrackMode.RUSSIAN.shortLabel
            else -> norm.uppercase()
        }
    }
}

enum class AppThemeMode(
    val id: String,
    val label: String,
    val isDark: Boolean,
) {
    NOTHING_OS("nothing-os", "Nothing OS", true),
    TOKYO_NIGHT("tokyo-night", "Tokyo Night", true),
    CRIMSON_BLACK("crimson-black", "Красно-чёрная", true),
    MATERIAL_3_DARK("material-3", "Material Design 3 (Dark)", true),
    MATERIAL_3_DYNAMIC("material-you", "Material You (Динамическая)", true),
    MATERIAL_3_LIGHT("material-3-light", "Material Design 3 (Light)", false),
    MATRIX("matrix-cyber", "Matrix (чёрно-зелёная)", true);

    companion object {
        fun fromId(id: String?): AppThemeMode =
            entries.firstOrNull { it.id == id } ?: NOTHING_OS
    }
}

object PresetFlagBuilder {

    const val ORIGINAL_AUDIO_SELECTOR =
        "(ba[language^=und]/ba[format_note*=original]/ba[format_note*=Original]/ba[format_note!*=dub]/ba)"

    private val allowedSponsorBlockCategories = linkedSetOf(
        "sponsor",
        "selfpromo",
        "interaction",
        "intro",
        "outro",
        "preview",
        "filler",
        "music_offtopic",
    )

    fun normalizeSponsorBlockCategories(categories: List<String>): List<String> =
        categories.map { it.trim().lowercase() }
            .filter { it in allowedSponsorBlockCategories }
            .distinct()

    fun buildArgs(quality: QualityPreset, audio: AudioTrackMode): List<Pair<String, String?>> {
        return buildArgs(quality, audio.id, downloadSubtitles = false)
    }

    /**
     * Build the exact yt-dlp CLI flag pairs for quality preset, audio language, subtitles, SponsorBlock, chapters, and PO token.
     */
    fun buildArgs(
        quality: QualityPreset,
        audioCode: String,
        downloadSubtitles: Boolean = false,
        sponsorBlockRemoveSponsor: Boolean = false,
        sponsorBlockCategories: List<String> = emptyList(),
        embedChapters: Boolean = false,
        splitChapters: Boolean = false,
        poToken: String = "",
    ): List<Pair<String, String?>> {
        val normAudio = AudioLanguages.normalizeCode(audioCode)
        val audioSelector = if (normAudio == AudioLanguages.ORIGINAL) {
            ORIGINAL_AUDIO_SELECTOR
        } else {
            "(ba[language^=$normAudio]/ba)"
        }

        val baseArgs: List<Pair<String, String?>> = when (quality) {
            QualityPreset.VIDEO_360P -> listOf(
                "-f" to "bv[height<=360][vcodec!*=av01]+$audioSelector/bv[height<=360]+$audioSelector/b[height<=360]",
                "--merge-output-format" to "mp4",
            )

            QualityPreset.VIDEO_720P -> listOf(
                "-f" to "bv[height<=720]+$audioSelector/b[height<=720]",
                "-S" to "vcodec:h264,acodec:aac",
                "--merge-output-format" to "mp4",
            )

            QualityPreset.VIDEO_1080P -> listOf(
                "-f" to "bv[height<=1080][vcodec!*=av01]+$audioSelector/bv[height<=1080]+$audioSelector/b[height<=1080]",
                "--merge-output-format" to "mp4",
            )

            QualityPreset.VIDEO_1440P -> listOf(
                "-f" to "bv[height<=1440][vcodec!*=av01]+$audioSelector/bv[height<=1440]+$audioSelector/b[height<=1440]",
                "--merge-output-format" to "mp4",
            )

            QualityPreset.VIDEO_2160P -> listOf(
                "-f" to "bv[height<=2160][vcodec!*=av01]+$audioSelector/bv[height<=2160]+$audioSelector/b[height<=2160]",
                "--merge-output-format" to "mp4",
            )

            QualityPreset.VIDEO_MAX -> listOf(
                "-f" to "bv*[vcodec!*=av01]+$audioSelector/bv*+$audioSelector/b",
                "--merge-output-format" to "mp4",
            )

            QualityPreset.VIDEO_H264_30,
            QualityPreset.VIDEO_H264_60,
            QualityPreset.VIDEO_VP9_30,
            QualityPreset.VIDEO_VP9_60,
            QualityPreset.VIDEO_AV1_30,
            QualityPreset.VIDEO_AV1_60 -> {
                val (codec, fps) = QualityPreset.codecModes.getValue(quality)
                val range = if (fps == 30) "[fps<=30]" else "[fps>=48][fps<=60]"
                val limits = "[vcodec^=$codec]$range"
                listOf("-f" to "bv$limits+$audioSelector/b$limits", "--merge-output-format" to "mp4")
            }

            QualityPreset.AUDIO_SOURCE -> listOf(
                "-f" to "$audioSelector/b", "-x" to null, "--audio-format" to "best",
                "--embed-metadata" to null,
            )

            QualityPreset.AUDIO_MP3 -> listOf(
                "-f" to "$audioSelector/b",
                "-x" to null,
                "--audio-format" to "mp3",
                "--audio-quality" to "0",
                "--embed-metadata" to null,
                "--embed-thumbnail" to null,
            )

            QualityPreset.AUDIO_FLAC -> listOf(
                "-f" to "$audioSelector/b",
                "-x" to null,
                "--audio-format" to "flac",
                "--embed-metadata" to null,
                "--embed-thumbnail" to null,
            )

            QualityPreset.AUDIO_M4A -> listOf(
                "-f" to "$audioSelector/b",
                "-x" to null,
                "--audio-format" to "m4a",
                "--audio-quality" to "0",
                "--embed-metadata" to null,
                "--embed-thumbnail" to null,
            )

            QualityPreset.AUDIO_OPUS -> listOf(
                "-f" to "$audioSelector/b",
                "-x" to null,
                "--audio-format" to "opus",
                "--audio-quality" to "0",
                "--embed-metadata" to null,
                "--embed-thumbnail" to null,
            )
        }

        val subArgs = if (!downloadSubtitles || quality.isAudioOnly) {
            emptyList()
        } else {
            val subLangs = if (normAudio != AudioLanguages.ORIGINAL && normAudio != AudioLanguages.RUSSIAN) {
                "$normAudio,ru,en"
            } else {
                "ru,en"
            }
            listOf(
                "--write-subs" to null,
                "--write-auto-subs" to null,
                "--sub-langs" to subLangs,
                "--convert-subs" to "srt",
            )
        }

        val sponsorCats = normalizeSponsorBlockCategories(sponsorBlockCategories)
        val sponsorArgs = if (sponsorBlockRemoveSponsor && !quality.isAudioOnly) {
            listOf("--sponsorblock-remove" to (sponsorCats.ifEmpty { listOf("sponsor") }).joinToString(","))
        } else if (sponsorBlockRemoveSponsor && quality.isAudioOnly && "music_offtopic" in sponsorCats) {
            listOf("--sponsorblock-remove" to "music_offtopic")
        } else {
            emptyList()
        }

        val chapterArgs = buildList {
            if (embedChapters) add("--embed-chapters" to null)
            if (splitChapters) add("--split-chapters" to null)
        }

        val cleanedPo = poToken.trim()
        val poArgs = if (cleanedPo.isNotEmpty()) {
            listOf("--extractor-args" to "youtube:po_token=$cleanedPo")
        } else {
            emptyList()
        }

        return baseArgs + subArgs + sponsorArgs + chapterArgs + poArgs
    }
}

object CookiesParser {
    private val blockedAccountCookieNames = setOf(
        "LSID",
        "ACCOUNT_CHOOSER",
        "__Host-GAPS",
        "__Host-1PLSID",
        "__Host-3PLSID",
        "SMSV",
        "OSID",
        "__Host-OSID",
        "GAPS",
    )

    fun parseNetscapeCookiesHeader(rawText: String): String {
        if (rawText.isBlank()) return ""
        val nowEpoch = System.currentTimeMillis() / 1000L
        val pairs = linkedMapOf<String, String>()
        val bestRank = hashMapOf<String, Pair<Int, Boolean>>()
        rawText.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            val effective = when {
                trimmed.startsWith("#HttpOnly_", ignoreCase = true) -> trimmed.substring("#HttpOnly_".length)
                trimmed.startsWith("#") -> return@forEach
                else -> trimmed
            }
            val cols = effective.split('\t')
            if (cols.size >= 7) {
                val domain = cols[0].trim().lowercase()
                val priority = when {
                    domain == "music.youtube.com" || domain == ".music.youtube.com" -> 3
                    domain == "www.youtube.com" || domain == "youtube.com" || domain == ".youtube.com" ||
                        domain == "youtu.be" || domain == ".youtu.be" -> 2
                    domain == "google.com" || domain == ".google.com" -> 1
                    else -> 0
                }
                if (priority == 0) return@forEach
                val path = cols[2].trim()
                val isRootPath = path.isEmpty() || path == "/"
                val exp = cols[4].trim().toLongOrNull()
                if (exp != null && exp > 0L && exp < nowEpoch) return@forEach
                val name = cols[5].trim()
                val value = cols[6].trim()
                if (name in blockedAccountCookieNames) return@forEach
                if (name.startsWith("__Host-") && domain != "music.youtube.com") return@forEach
                if (name.isNotEmpty() && !name.contains(';') && !name.contains('=') && value.isNotEmpty()) {
                    val prev = bestRank[name]
                    val shouldReplace = prev == null ||
                        priority > prev.first ||
                        (priority == prev.first && (isRootPath || !prev.second))
                    if (shouldReplace) {
                        bestRank[name] = priority to isRootPath
                        pairs[name] = value
                    }
                }
            }
        }
        return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun parseNetscapeCookiesHeader(file: java.io.File): String {
        if (!file.isFile || file.length() <= 0L) return ""
        return runCatching { parseNetscapeCookiesHeader(file.readText(Charsets.UTF_8)) }.getOrDefault("")
    }
}

object UrlValidator {
    private val youtubeHosts = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "www.youtu.be",
    )

    private val spotifyUriRegex = Regex("""^spotify:(track|album|playlist):([A-Za-z0-9]+)$""", RegexOption.IGNORE_CASE)
    private val urlExtractRegex = Regex("""(?:https?://[^\s]+|spotify:(?:track|album|playlist):[A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)

    fun normalizeSpotifyUriToUrl(raw: String): String {
        val m = spotifyUriRegex.matchEntire(raw.trim()) ?: return raw.trim()
        val kind = m.groupValues[1].lowercase()
        val id = m.groupValues[2]
        return "https://open.spotify.com/$kind/$id"
    }

    fun isValidHttpUrl(rawUrl: String): Boolean {
        val url = normalizeSpotifyUriToUrl(rawUrl)
        if (url.isEmpty() || url.any { it.isWhitespace() }) return false
        return try {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase()
            (scheme == "http" || scheme == "https" || scheme == "spotify-match") &&
                (!uri.host.isNullOrBlank() || scheme == "spotify-match")
        } catch (_: Exception) {
            false
        }
    }

    fun isYouTubeUrl(rawUrl: String): Boolean {
        val url = rawUrl.trim()
        if (!isValidHttpUrl(url)) return false
        return try {
            val host = URI(url).host?.lowercase() ?: return false
            host in youtubeHosts
        } catch (_: Exception) {
            false
        }
    }

    fun isSpotifyUrl(rawUrl: String): Boolean {
        val url = normalizeSpotifyUriToUrl(rawUrl)
        if (url.startsWith("spotify-match://", ignoreCase = true)) return true
        if (!isValidHttpUrl(url)) return false
        return try {
            val host = URI(url).host?.lowercase()?.removePrefix("www.") ?: return false
            host == "open.spotify.com" || host == "play.spotify.com" || host == "spotify.link"
        } catch (_: Exception) {
            false
        }
    }

    fun isSoundCloudUrl(rawUrl: String): Boolean {
        val url = rawUrl.trim()
        if (!isValidHttpUrl(url)) return false
        return try {
            val host = URI(url).host?.lowercase()?.removePrefix("www.") ?: return false
            host == "soundcloud.com" || host == "m.soundcloud.com" || host == "on.soundcloud.com" || host == "snd.sc"
        } catch (_: Exception) {
            false
        }
    }

    fun classifyUrl(rawUrl: String): UrlKind {
        val url = normalizeSpotifyUriToUrl(rawUrl)
        if (isSpotifyUrl(url)) return UrlKind.SPOTIFY
        if (isSoundCloudUrl(url)) return UrlKind.SOUNDCLOUD
        return try {
            val host = URI(url).host?.lowercase() ?: return UrlKind.OTHER_HTTP
            when {
                host == "music.youtube.com" -> UrlKind.YOUTUBE_MUSIC
                host in youtubeHosts -> UrlKind.YOUTUBE
                else -> UrlKind.OTHER_HTTP
            }
        } catch (_: Exception) {
            UrlKind.OTHER_HTTP
        }
    }

    fun isMusicSectionUrl(rawUrl: String): Boolean =
        when (classifyUrl(rawUrl)) {
            UrlKind.YOUTUBE_MUSIC, UrlKind.SOUNDCLOUD, UrlKind.SPOTIFY -> true
            UrlKind.YOUTUBE, UrlKind.OTHER_HTTP -> false
        }

    fun isPlaylistUrl(rawUrl: String): Boolean {
        val url = normalizeSpotifyUriToUrl(rawUrl)
        if (isSpotifyUrl(url)) {
            val low = url.lowercase()
            return "/album/" in low || "/playlist/" in low
        }
        if (!isValidHttpUrl(url)) return false
        return try {
            val uri = URI(url)
            val query = uri.rawQuery.orEmpty()
            val path = uri.path.orEmpty().lowercase()
            if (isSoundCloudUrl(url) && ("/sets/" in path || path.endsWith("/likes"))) return true
            path.contains("/playlist") || query.split("&").any { it.startsWith("list=") && it.length > 5 }
        } catch (_: Exception) {
            false
        }
    }

    fun isPurePlaylistUrl(rawUrl: String): Boolean {
        val url = normalizeSpotifyUriToUrl(rawUrl)
        if (isSpotifyUrl(url)) {
            val low = url.lowercase()
            return "/album/" in low || "/playlist/" in low
        }
        if (!isValidHttpUrl(url)) return false
        return try {
            val uri = URI(url)
            val params = uri.rawQuery.orEmpty().split("&")
            val hasList = params.any { it.startsWith("list=") && it.length > 5 }
            val hasVideo = params.any { it.startsWith("v=") && it.length > 2 }
            val path = uri.path.orEmpty().lowercase()
            if (isSoundCloudUrl(url) && "/sets/" in path) return true
            path.contains("/playlist") || (hasList && !hasVideo)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Extract one or more URLs from pasted or shared text.
     */
    fun parseUrls(rawText: String): List<String> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()
        val tokens = trimmed.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (tokens.isNotEmpty() && tokens.all { isValidHttpUrl(it) }) {
            return tokens.map(::normalizeSpotifyUriToUrl)
        }
        return urlExtractRegex.findAll(trimmed)
            .map { normalizeSpotifyUriToUrl(it.value.trimEnd('.', ',', ';', ')', ']')) }
            .filter { isValidHttpUrl(it) }
            .distinct()
            .toList()
    }
}
