package com.example.perpustakaan2.data.model

private const val DAY = 86_400_000L
private const val WIB_OFFSET = 7 * 3_600_000L

internal data class ReadingStreak(val days: Int, val readToday: Boolean)

internal fun readingStreak(stored: Int, lastRead: Long, now: Long): ReadingStreak {
    if (lastRead <= 0) return ReadingStreak(0, false)
    val gap = (now + WIB_OFFSET) / DAY - (lastRead + WIB_OFFSET) / DAY
    return when (gap) {
        0L -> ReadingStreak(stored.coerceAtLeast(1), true)
        1L -> ReadingStreak(stored.coerceAtLeast(1), false)
        else -> ReadingStreak(0, false)
    }
}

internal fun untilMidnightWib(now: Long): Long = DAY - (now + WIB_OFFSET) % DAY
