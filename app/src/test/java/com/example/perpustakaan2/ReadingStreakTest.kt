package com.example.perpustakaan2

import com.example.perpustakaan2.data.model.ReadingStreak
import com.example.perpustakaan2.data.model.readingStreak
import com.example.perpustakaan2.data.model.untilMidnightWib
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingStreakTest {
    private val midnight = 20_000 * 86_400_000L - 7 * 3_600_000L

    @Test fun wibMidnightClearsTodayButKeepsYesterday() {
        assertEquals(1L, untilMidnightWib(midnight - 1))
        assertEquals(86_400_000L, untilMidnightWib(midnight))
        assertEquals(ReadingStreak(5, false), readingStreak(5, midnight - 1, midnight))
        assertEquals(ReadingStreak(6, true), readingStreak(6, midnight, midnight + 86_399_999))
    }

    @Test fun aFullMissedDayResetsBeforeTheNextRead() {
        assertEquals(ReadingStreak(0, false), readingStreak(5, midnight - 1, midnight + 86_400_000))
        assertEquals(ReadingStreak(0, false), readingStreak(0, 0, midnight))
    }
}
