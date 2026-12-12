package com.pontropy.ytplayer.data

data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/** Parses `.srt` and `.vtt` subtitle tracks into chronological cues for synchronized display and seek. */
object SubtitleParser {

    private val timingLineRegex = Regex(
        """^\s*(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.](\d{1,3})\s*-->\s*(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.](\d{1,3})"""
    )
    private val htmlTagRegex = Regex("<[^>]+>")
    private val assTagRegex = Regex("""\{\\[^}]+\}""")

    fun parse(rawContent: String): List<SubtitleCue> {
        val normalized = rawContent
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        if (normalized.isBlank()) return emptyList()

        val blocks = normalized.split(Regex("\n\\s*\n"))
        val cues = ArrayList<SubtitleCue>(blocks.size)

        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            val headerFirst = lines.first().trim()
            if (headerFirst.startsWith("WEBVTT", ignoreCase = true) ||
                headerFirst.startsWith("NOTE", ignoreCase = true) ||
                headerFirst.startsWith("STYLE", ignoreCase = true)
            ) {
                continue
            }

            var timingIdx = -1
            var match: MatchResult? = null
            for (i in lines.indices) {
                val found = timingLineRegex.find(lines[i])
                if (found != null) {
                    timingIdx = i
                    match = found
                    break
                }
            }
            if (timingIdx < 0 || match == null) continue

            val startMs = groupsToMs(
                hours = match.groupValues[1],
                minutes = match.groupValues[2],
                seconds = match.groupValues[3],
                millis = match.groupValues[4],
            )
            val endMs = groupsToMs(
                hours = match.groupValues[5],
                minutes = match.groupValues[6],
                seconds = match.groupValues[7],
                millis = match.groupValues[8],
            ).coerceAtLeast(startMs + 500L)

            val rawText = lines.drop(timingIdx + 1)
                .joinToString("\n")
                .replace(htmlTagRegex, "")
                .replace(assTagRegex, "")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .trim()
            if (rawText.isBlank()) continue

            // YouTube auto-subs frequently repeat the previous line as rolling overlap; merge cleanly.
            val prev = cues.lastOrNull()
            if (prev != null && prev.text == rawText && startMs <= prev.endMs + 250L) {
                cues[cues.lastIndex] = prev.copy(endMs = maxOf(prev.endMs, endMs))
            } else {
                cues.add(SubtitleCue(startMs = startMs, endMs = endMs, text = rawText))
            }
        }
        cues.sortBy { it.startMs }
        return cues
    }

    fun findActiveCueIndex(cues: List<SubtitleCue>, positionMs: Long): Int {
        if (cues.isEmpty()) return -1
        for (i in cues.indices) {
            val cue = cues[i]
            if (positionMs in cue.startMs..cue.endMs) return i
        }
        // Highlight most recent past cue when paused between lines so lyrics scroll feels natural.
        var lastPassed = -1
        for (i in cues.indices) {
            if (cues[i].startMs <= positionMs) {
                lastPassed = i
            } else {
                break
            }
        }
        return lastPassed
    }

    private fun groupsToMs(hours: String, minutes: String, seconds: String, millis: String): Long {
        val h = hours.toLongOrNull() ?: 0L
        val m = minutes.toLongOrNull() ?: 0L
        val s = seconds.toLongOrNull() ?: 0L
        val ms = millis.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return (h * 3600L + m * 60L + s) * 1000L + ms
    }
}
