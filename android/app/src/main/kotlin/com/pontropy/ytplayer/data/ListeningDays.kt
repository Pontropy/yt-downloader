package com.pontropy.ytplayer.data

internal object ListeningDays {
    // UTC days contain [play starts, elapsed seconds]. Lifetime totals stay in PlayStatEntry.
    fun record(days: Map<Long,List<Long>>, today: Long, started: Boolean, seconds: Long): Map<Long,List<Long>> {
        val prev = days[today].orEmpty()
        val next = listOf((prev.getOrNull(0) ?: 0L) + (if (started) 1L else 0L),
            (prev.getOrNull(1) ?: 0L) + seconds.coerceAtLeast(0))
        return days.filterKeys { it in (today - 364)..today } + (today to next)
    }

    fun totals(days: Map<Long,List<Long>>, today: Long, span: Int): Pair<Long,Long> {
        val rows = days.filterKeys { it in (today - span + 1)..today }.values
        return rows.sumOf { it.getOrNull(0) ?: 0L } to rows.sumOf { it.getOrNull(1) ?: 0L }
    }
}
