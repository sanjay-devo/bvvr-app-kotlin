package com.bvvr.icc

import com.bvvr.icc.schedule.RepeatMode
import com.bvvr.icc.schedule.ScheduleMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ScheduleMathTest {
    private val tz = TimeZone.getTimeZone("Asia/Kolkata")
    private fun cal() = Calendar.getInstance(tz)

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int): Long = cal().apply {
        clear(); set(y, m - 1, d, h, min, 0)
    }.timeInMillis

    @Test fun laterToday() {
        // Sunday 13 Dec 2026, 09:00 → 10:00 the same day
        assertEquals(at(2026, 12, 13, 10, 0), ScheduleMath.next(at(2026, 12, 13, 9, 0), 600, ScheduleMath.ALL_DAYS, cal()))
    }

    @Test fun passedTodayGoesTomorrow() {
        assertEquals(at(2026, 12, 14, 10, 0), ScheduleMath.next(at(2026, 12, 13, 10, 0), 600, ScheduleMath.ALL_DAYS, cal()))
    }

    @Test fun weekdaysSkipWeekend() {
        // Friday 18 Dec after 10:00 → Monday 21 Dec
        assertEquals(at(2026, 12, 21, 10, 0), ScheduleMath.next(at(2026, 12, 18, 11, 0), 600, ScheduleMath.WEEKDAYS, cal()))
    }

    @Test fun sundayOnlyWrapsAWeek() {
        val sunday = 1 shl 6
        assertEquals(at(2026, 12, 20, 9, 30), ScheduleMath.next(at(2026, 12, 13, 9, 31), 570, sunday, cal()))
    }

    @Test fun noDays() {
        assertNull(ScheduleMath.next(at(2026, 12, 13, 9, 0), 600, 0, cal()))
    }

    @Test fun modes() {
        assertEquals(RepeatMode.ALL, ScheduleMath.mode(ScheduleMath.ALL_DAYS))
        assertEquals(RepeatMode.WEEKDAYS, ScheduleMath.mode(ScheduleMath.WEEKDAYS))
        assertEquals(RepeatMode.CUSTOM, ScheduleMath.mode(0b0111111))
        assertEquals(0b0111111, ScheduleMath.toggle(ScheduleMath.ALL_DAYS, 6))
        assertEquals(6, ScheduleMath.dayIndex(Calendar.SUNDAY))
        assertEquals(0, ScheduleMath.dayIndex(Calendar.MONDAY))
    }
}
