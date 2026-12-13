package com.bvvr.icc.schedule

import android.content.Context
import androidx.core.content.edit
import java.util.Calendar

/** Auto start / auto stop settings. Days are a bit mask: bit 0 = Monday … bit 6 = Sunday. */
data class ScheduleSettings(
    val startEnabled: Boolean = false,
    val startMinutes: Int = 10 * 60,
    val stopEnabled: Boolean = false,
    val stopMinutes: Int = 18 * 60,
    val days: Int = ScheduleMath.ALL_DAYS,
)

enum class RepeatMode { ALL, WEEKDAYS, CUSTOM }

object ScheduleMath {
    const val ALL_DAYS = 0b1111111
    const val WEEKDAYS = 0b0011111

    /** Calendar.DAY_OF_WEEK → bit index (Monday = 0 … Sunday = 6). */
    fun dayIndex(calendarDay: Int): Int = (calendarDay + 5) % 7

    fun mode(days: Int): RepeatMode = when (days) {
        ALL_DAYS -> RepeatMode.ALL
        WEEKDAYS -> RepeatMode.WEEKDAYS
        else -> RepeatMode.CUSTOM
    }

    fun toggle(days: Int, index: Int): Int = days xor (1 shl index)

    fun isSelected(days: Int, index: Int): Boolean = days and (1 shl index) != 0

    /** Next time (epoch ms) strictly after [now] at [minutes] past midnight on a selected day; null if no day. */
    fun next(now: Long, minutes: Int, days: Int, calendar: Calendar = Calendar.getInstance()): Long? {
        if (days and ALL_DAYS == 0) return null
        val cal = calendar.clone() as Calendar
        cal.timeInMillis = now
        cal.set(Calendar.HOUR_OF_DAY, minutes / 60)
        cal.set(Calendar.MINUTE, minutes % 60)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        repeat(8) {
            if (cal.timeInMillis > now && isSelected(days, dayIndex(cal.get(Calendar.DAY_OF_WEEK)))) {
                return cal.timeInMillis
            }
            cal.add(Calendar.DAY_OF_YEAR, 1)
            cal.set(Calendar.HOUR_OF_DAY, minutes / 60) // keeps wall-clock time across DST changes
            cal.set(Calendar.MINUTE, minutes % 60)
        }
        return null
    }
}

/** Local persistence (SharedPreferences); survives app restarts. */
object ScheduleStore {
    private const val PREFS = "bvvr_schedule"

    fun load(context: Context): ScheduleSettings {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = ScheduleSettings()
        return ScheduleSettings(
            startEnabled = p.getBoolean("start_enabled", d.startEnabled),
            startMinutes = p.getInt("start_minutes", d.startMinutes),
            stopEnabled = p.getBoolean("stop_enabled", d.stopEnabled),
            stopMinutes = p.getInt("stop_minutes", d.stopMinutes),
            days = p.getInt("days", d.days).takeIf { it and ScheduleMath.ALL_DAYS != 0 } ?: ScheduleMath.ALL_DAYS,
        )
    }

    fun save(context: Context, s: ScheduleSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) {
            putBoolean("start_enabled", s.startEnabled)
            putInt("start_minutes", s.startMinutes)
            putBoolean("stop_enabled", s.stopEnabled)
            putInt("stop_minutes", s.stopMinutes)
            putInt("days", s.days)
        }
    }
}
