package com.pontropy.ytplayer.data

import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToInt

/** Formats YouTube upload timestamps and relative strings into rounded Russian labels (days, weeks, months, years). */
object RelativeDateFormatter {

    private val numberUnitRegex = Regex(
        """(?<![\p{L}\p{N}])(\d+)\s*((?i:months?|mos?|minutes?|mins?|seconds?|secs?|hours?|hrs?|days?|weeks?|wks?|years?|yrs?|секунд\p{L}*|сек|минут\p{L}*|мин|час\p{L}*|дн\p{L}*|день|дня|недел\p{L}*|нед|месяц\p{L}*|мес|год\p{L}*|лет)|[smhdwyч])(?![\p{L}\p{N}])""",
    )

    private val relativeWordRegex = Regex(
        """(?:^|[\s\u00A0])(ago|назад|streamed|premiered|just now|только что|live|эфир)(?:$|[\s\u00A0.,])""",
        RegexOption.IGNORE_CASE,
    )

    fun looksLikeRelativeDate(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        val low = trimmed.lowercase(Locale.ROOT)
        if (low.isBlank()) return false
        if ("view" in low || "просмотр" in low || "subscriber" in low || "подписчик" in low) {
            return false
        }
        return relativeWordRegex.containsMatchIn(low) || numberUnitRegex.containsMatchIn(trimmed)
    }

    fun formatFromRaw(
        publishedText: String? = null,
        timestampSeconds: Long? = null,
        uploadDateYyyyMmDd: String? = null,
        releaseYear: Int? = null,
        isLive: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
    ): String {
        if (isLive) return "В эфире"

        if (!publishedText.isNullOrBlank()) {
            val formatted = normalizePublishedText(publishedText)
            if (formatted.isNotBlank()) return formatted
        }

        val epochMillis = when {
            timestampSeconds != null && timestampSeconds > 0L -> timestampSeconds * 1000L
            !uploadDateYyyyMmDd.isNullOrBlank() -> parseYyyyMmDdToEpochMillis(uploadDateYyyyMmDd)
            else -> null
        }
        if (epochMillis != null && epochMillis > 0L) {
            return formatElapsedMillis((nowMillis - epochMillis).coerceAtLeast(0L))
        }

        if (releaseYear != null && releaseYear in 1990..2100) {
            val currentYear = java.time.Instant.ofEpochMilli(nowMillis)
                .atZone(ZoneOffset.UTC)
                .year
            val diffYears = (currentYear - releaseYear).coerceAtLeast(0)
            return if (diffYears == 0) "в этом году" else formatYearsAgo(diffYears)
        }

        return ""
    }

    fun normalizePublishedText(raw: String): String {
        val text = raw.trim()
        if (text.isBlank()) return ""
        val lower = text.lowercase(Locale.ROOT)
        if ("live" in lower || "эфир" in lower || "watching" in lower) {
            return "В эфире"
        }
        if ("just now" in lower || "только что" in lower) {
            return "только что"
        }

        val match = numberUnitRegex.find(text) ?: return text
        val value = match.groupValues[1].toDoubleOrNull()?.roundToInt() ?: return text
        val unit = match.groupValues[2].lowercase(Locale.ROOT)

        return when {
            unit.startsWith("s") || unit.startsWith("сек") -> "только что"
            unit == "m" || unit.startsWith("min") || unit.startsWith("мин") ->
                "${value.coerceAtLeast(1)} мин. назад"
            unit.startsWith("h") || unit.startsWith("ч") ->
                "${value.coerceAtLeast(1)} ч. назад"
            unit.startsWith("d") || unit.startsWith("д") -> formatDaysRounded(value)
            unit.startsWith("w") || unit.startsWith("нед") -> formatWeeksRounded(value)
            unit.startsWith("mo") || unit.startsWith("мес") -> formatMonthsRounded(value)
            unit.startsWith("y") || unit.startsWith("г") || unit.startsWith("л") ->
                formatYearsAgo(value.coerceAtLeast(1))
            else -> text
        }
    }

    fun formatElapsedMillis(elapsedMs: Long): String {
        val totalMinutes = elapsedMs / 60_000L
        if (totalMinutes < 1L) return "только что"
        if (totalMinutes < 60L) return "$totalMinutes мин. назад"
        val totalHours = totalMinutes / 60L
        if (totalHours < 24L) return "$totalHours ч. назад"
        val totalDays = (totalHours / 24L).toInt()
        return formatDaysRounded(totalDays)
    }

    private fun formatDaysRounded(days: Int): String {
        if (days <= 0) return "сегодня"
        if (days < 7) return "$days дн. назад"
        if (days < 30) {
            val weeks = (days / 7.0).roundToInt().coerceIn(1, 4)
            return "$weeks нед. назад"
        }
        val months = (days / 30.4375).roundToInt().coerceAtLeast(1)
        return formatMonthsRounded(months)
    }

    private fun formatWeeksRounded(weeks: Int): String {
        if (weeks <= 0) return "на этой неделе"
        if (weeks <= 4) return "$weeks нед. назад"
        val months = (weeks / 4.345).roundToInt().coerceAtLeast(1)
        return formatMonthsRounded(months)
    }

    private fun formatMonthsRounded(months: Int): String {
        if (months <= 0) return "в этом месяце"
        if (months < 12) return "$months мес. назад"
        val years = (months / 12.0).roundToInt().coerceAtLeast(1)
        return formatYearsAgo(years)
    }

    private fun formatYearsAgo(years: Int): String {
        val mod100 = years % 100
        val mod10 = years % 10
        val word = when {
            mod100 in 11..14 -> "лет"
            mod10 == 1 -> "год"
            mod10 in 2..4 -> "года"
            else -> "лет"
        }
        return "$years $word назад"
    }

    fun parseDurationText(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        val parts = raw.trim().split(':').mapNotNull { it.trim().toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }

    fun formatViewCountLabel(rawViewsText: String?): String {
        if (rawViewsText.isNullOrBlank()) return ""
        val trimmed = rawViewsText.trim()
        val low = trimmed.lowercase(Locale.ROOT)
        if ("watching" in low || "смотрят" in low) {
            val compact = trimmed.replace(Regex("watching", RegexOption.IGNORE_CASE), "").trim()
            return if (compact.isNotEmpty()) "$compact смотрят" else "В эфире"
        }
        if ("просмотр" in low) return trimmed
        val compactNum = trimmed
            .replace(Regex("views?", RegexOption.IGNORE_CASE), "")
            .trim()
        return if (compactNum.isNotEmpty()) "$compactNum просмотров" else ""
    }

    fun formatSubscribersLabel(rawSubsText: String?): String {
        if (rawSubsText.isNullOrBlank()) return ""
        val trimmed = rawSubsText.trim()
        val low = trimmed.lowercase(Locale.ROOT)
        if ("подписч" in low) return trimmed
        val numPart = trimmed
            .replace(Regex("subscribers?", RegexOption.IGNORE_CASE), "")
            .trim()
        return if (numPart.isNotEmpty()) "$numPart подписчиков" else trimmed
    }

    fun formatVideosCountLabel(rawVideosText: String?): String {
        if (rawVideosText.isNullOrBlank()) return ""
        val trimmed = rawVideosText.trim()
        val low = trimmed.lowercase(Locale.ROOT)
        if ("видео" in low) return trimmed
        val numPart = trimmed
            .replace(Regex("videos?", RegexOption.IGNORE_CASE), "")
            .trim()
        return if (numPart.isNotEmpty()) "$numPart видео" else trimmed
    }

    fun normalizeYouTubeImageUrl(url: String?): String? {
        val trimmed = url?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
    }

    private fun parseYyyyMmDdToEpochMillis(raw: String): Long? {
        val digits = raw.trim()
        if (digits.length != 8) return null
        return runCatching {
            val y = digits.substring(0, 4).toInt()
            val m = digits.substring(4, 6).toInt()
            val d = digits.substring(6, 8).toInt()
            LocalDate.of(y, m, d).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrNull()
    }
}
