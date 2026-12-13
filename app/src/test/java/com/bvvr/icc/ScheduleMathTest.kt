package com.bvvr.icc

import com.bvvr.icc.schedule.RepeatMode
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ScheduleMathTest {
    private val kolkata = TimeZone.getTimeZone("Asia/Kolkata")
    private val newYork = TimeZone.getTimeZone("America/New_York")

    private fun cal(tz: TimeZone = kolkata) = Calendar.getInstance(tz)

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int, tz: TimeZone = kolkata): Long = cal(tz).apply {
        clear(); set(y, m - 1, d, h, min, 0)
    }.timeInMillis

    private fun next(now: Long, minutes: Int, days: Int, tz: TimeZone = kolkata) =
        ScheduleMath.next(now, minutes, days, cal(tz))

    private fun bit(vararg calendarDays: Int) = calendarDays.fold(0) { acc, d -> acc or (1 shl ScheduleMath.dayIndex(d)) }

    // ---- All days

    @Test fun allDaysLaterToday() {
        // Sunday 13 Dec 2026, 09:00 → 10:00 the same day
        assertEquals(at(2026, 12, 13, 10, 0), next(at(2026, 12, 13, 9, 0), 600, ScheduleMath.ALL_DAYS))
    }

    @Test fun allDaysExactlyNowGoesTomorrow() {
        // "Strictly after now": an alarm firing at 10:00 re-arms for tomorrow, never for itself.
        assertEquals(at(2026, 12, 14, 10, 0), next(at(2026, 12, 13, 10, 0), 600, ScheduleMath.ALL_DAYS))
    }

    @Test fun allDaysAcrossMidnight() {
        // 23:59 with a 00:00 schedule → next calendar day 00:00
        assertEquals(at(2026, 12, 14, 0, 0), next(at(2026, 12, 13, 23, 59), 0, ScheduleMath.ALL_DAYS))
        // 23:30 with a 23:45 schedule → same day
        assertEquals(at(2026, 12, 13, 23, 45), next(at(2026, 12, 13, 23, 30), 23 * 60 + 45, ScheduleMath.ALL_DAYS))
    }

    @Test fun acrossMonthAndYearEnd() {
        assertEquals(at(2027, 1, 1, 8, 0), next(at(2026, 12, 31, 9, 0), 480, ScheduleMath.ALL_DAYS))
    }

    // ---- Weekdays

    @Test fun weekdaysSkipWeekend() {
        // Friday 18 Dec after 10:00 → Monday 21 Dec
        assertEquals(at(2026, 12, 21, 10, 0), next(at(2026, 12, 18, 11, 0), 600, ScheduleMath.WEEKDAYS))
    }

    @Test fun weekdaysFromSaturday() {
        assertEquals(at(2026, 12, 21, 7, 15), next(at(2026, 12, 19, 6, 0), 435, ScheduleMath.WEEKDAYS))
    }

    @Test fun weekdaysFridayNightAcrossMidnight() {
        // Friday 23:50, schedule 00:10 → Saturday is not a weekday → Monday 00:10
        assertEquals(at(2026, 12, 21, 0, 10), next(at(2026, 12, 18, 23, 50), 10, ScheduleMath.WEEKDAYS))
    }

    // ---- Custom

    @Test fun customSundayOnlyWrapsAWeek() {
        val sunday = bit(Calendar.SUNDAY)
        assertEquals(at(2026, 12, 20, 9, 30), next(at(2026, 12, 13, 9, 31), 570, sunday))
    }

    @Test fun customMondayWednesday() {
        val days = bit(Calendar.MONDAY, Calendar.WEDNESDAY)
        // Monday 14 Dec 2026 12:00, schedule 09:00 → Wednesday 16 Dec
        assertEquals(at(2026, 12, 16, 9, 0), next(at(2026, 12, 14, 12, 0), 540, days))
        // Wednesday after the time → next Monday 21 Dec
        assertEquals(at(2026, 12, 21, 9, 0), next(at(2026, 12, 16, 9, 1), 540, days))
    }

    @Test fun noDays() {
        assertNull(next(at(2026, 12, 13, 9, 0), 600, 0))
    }

    @Test fun resultIsAlwaysWithinAWeekAndOnASelectedDay() {
        val start = at(2026, 1, 1, 0, 0)
        var now = start
        for (i in 0 until 500) {
            val days = (i * 37 % 127) + 1
            val minutes = i * 53 % (24 * 60)
            val r = next(now, minutes, days)!!
            assertTrue(r > now)
            assertTrue(r - now <= 8L * 24 * 3600 * 1000)
            val c = cal().apply { timeInMillis = r }
            assertTrue(ScheduleMath.isSelected(days, ScheduleMath.dayIndex(c.get(Calendar.DAY_OF_WEEK))))
            assertEquals(minutes / 60, c.get(Calendar.HOUR_OF_DAY))
            assertEquals(minutes % 60, c.get(Calendar.MINUTE))
            now += 7_919_000L // walk through the year at an odd step
        }
    }

    // ---- DST / time zones (local device time)

    @Test fun dstSpringForwardKeepsWallClock() {
        // New York: 8 Mar 2026 clocks jump 02:00 → 03:00. A 09:00 schedule stays at 09:00 local.
        val r = next(at(2026, 3, 7, 10, 0, newYork), 540, ScheduleMath.ALL_DAYS, newYork)
        assertEquals(at(2026, 3, 8, 9, 0, newYork), r)
        // That day is only 23 hours long: 09:00 → 09:00 is 23 h of real time.
        assertEquals(23L * 3600 * 1000, r!! - at(2026, 3, 7, 9, 0, newYork))
    }

    @Test fun dstSpringForwardNonexistentTimeStillFiresThatDay() {
        // 02:30 does not exist on 8 Mar 2026 in New York → fires at 03:30 local that day.
        val r = next(at(2026, 3, 8, 0, 0, newYork), 150, ScheduleMath.ALL_DAYS, newYork)!!
        val c = cal(newYork).apply { timeInMillis = r }
        assertEquals(8, c.get(Calendar.DAY_OF_MONTH))
        assertEquals(3, c.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, c.get(Calendar.MINUTE))
    }

    @Test fun dstFallBackKeepsWallClock() {
        // New York: 1 Nov 2026 clocks go 02:00 → 01:00. 09:00 schedule stays 09:00 local (25 h day).
        val r = next(at(2026, 10, 31, 10, 0, newYork), 540, ScheduleMath.ALL_DAYS, newYork)!!
        assertEquals(at(2026, 11, 1, 9, 0, newYork), r)
        assertEquals(25L * 3600 * 1000, r - at(2026, 10, 31, 9, 0, newYork))
    }

    @Test fun timeZoneChangeUsesNewLocalTime() {
        // Same instant, different device time zone → next 10:00 *local* differs.
        val now = at(2026, 12, 13, 9, 0, kolkata) // 03:30 UTC
        val inKolkata = next(now, 600, ScheduleMath.ALL_DAYS, kolkata)!!
        val inNewYork = next(now, 600, ScheduleMath.ALL_DAYS, newYork)!!
        assertEquals(at(2026, 12, 13, 10, 0, kolkata), inKolkata)
        assertEquals(at(2026, 12, 13, 10, 0, newYork), inNewYork) // 22:30 Sat in NY → Sunday 10:00 NY
        assertNotEquals(inKolkata, inNewYork)
    }

    @Test fun weekdayIsJudgedInLocalTime() {
        // Monday 14 Dec 2026 01:00 in Kolkata is still Sunday in New York.
        val now = at(2026, 12, 14, 1, 0, kolkata)
        val mondayOnly = bit(Calendar.MONDAY)
        assertEquals(at(2026, 12, 14, 9, 0, kolkata), next(now, 540, mondayOnly, kolkata))
        assertEquals(at(2026, 12, 14, 9, 0, newYork), next(now, 540, mondayOnly, newYork))
    }

    // ---- modes / kinds

    @Test fun modes() {
        assertEquals(RepeatMode.ALL, ScheduleMath.mode(ScheduleMath.ALL_DAYS))
        assertEquals(RepeatMode.WEEKDAYS, ScheduleMath.mode(ScheduleMath.WEEKDAYS))
        assertEquals(RepeatMode.CUSTOM, ScheduleMath.mode(0b0111111))
        assertEquals(0b0111111, ScheduleMath.toggle(ScheduleMath.ALL_DAYS, 6))
        assertEquals(6, ScheduleMath.dayIndex(Calendar.SUNDAY))
        assertEquals(0, ScheduleMath.dayIndex(Calendar.MONDAY))
    }

    @Test fun kindsHaveDistinctStableRequestCodesAndActions() {
        val codes = ScheduleKind.entries.flatMap { listOf(it.startRequestCode, it.stopRequestCode) }
        assertEquals(codes.size, codes.toSet().size)
        assertEquals(listOf(40, 41, 50, 51), codes)
        val actions = ScheduleKind.entries.flatMap { listOf(it.startAction, it.stopAction) }
        assertEquals(actions.size, actions.toSet().size)
        assertEquals(ScheduleKind.AUDIO to true, ScheduleKind.fromAction("com.bvvr.icc.schedule.AUTO_START"))
        assertEquals(ScheduleKind.VIDEO to false, ScheduleKind.fromAction(ScheduleKind.VIDEO.stopAction))
        assertNull(ScheduleKind.fromAction("other"))
        // Audio keeps its 1.0.3 preferences file so saved schedules survive the update.
        assertEquals("bvvr_schedule", ScheduleKind.AUDIO.prefsName)
        assertNotEquals(ScheduleKind.AUDIO.prefsName, ScheduleKind.VIDEO.prefsName)
    }
}
