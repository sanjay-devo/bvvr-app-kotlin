package com.bvvr.icc.schedule

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.Calendar

/** Auto start / auto stop settings. Days are a bit mask: bit 0 = Monday … bit 6 = Sunday. */
data class ScheduleSettings(
    val startEnabled: Boolean = false,
    val startMinutes: Int = 10 * 60,
    val stopEnabled: Boolean = false,
    val stopMinutes: Int = 18 * 60,
    val days: Int = ScheduleMath.ALL_DAYS,
) {
    val anyEnabled: Boolean get() = startEnabled || stopEnabled
}

enum class RepeatMode { ALL, WEEKDAYS, CUSTOM }

/**
 * Audio and video each have their own schedule, with their own alarms (stable request codes) and
 * their own notification, sharing one scheduling engine.
 */
enum class ScheduleKind(
    val prefsName: String,
    val startAction: String,
    val stopAction: String,
    val startRequestCode: Int,
    val stopRequestCode: Int,
    val notificationId: Int,
) {
    AUDIO(
        prefsName = "bvvr_schedule", // unchanged since 1.0.3 so saved audio schedules survive the update
        startAction = "com.bvvr.icc.schedule.AUTO_START",
        stopAction = "com.bvvr.icc.schedule.AUTO_STOP",
        startRequestCode = 40,
        stopRequestCode = 41,
        notificationId = 3003,
    ),
    VIDEO(
        prefsName = "bvvr_video_schedule",
        startAction = "com.bvvr.icc.schedule.VIDEO_AUTO_START",
        stopAction = "com.bvvr.icc.schedule.VIDEO_AUTO_STOP",
        startRequestCode = 50,
        stopRequestCode = 51,
        notificationId = 3004,
    );

    companion object {
        fun fromAction(action: String?): Pair<ScheduleKind, Boolean>? {
            for (k in entries) {
                if (action == k.startAction) return k to true
                if (action == k.stopAction) return k to false
            }
            return null
        }
    }
}

object ScheduleMath {
    const val ALL_DAYS = 0b1111111
    const val WEEKDAYS = 0b0011111

    /** Calendar.DAY_OF_WEEK → bit index (Monday = 0 … Sunday = 6). */
    fun dayIndex(calendarDay: Int): Int = (calendarDay + 5) % 7

    fun mode(days: Int): RepeatMode = when (days and ALL_DAYS) {
        ALL_DAYS -> RepeatMode.ALL
        WEEKDAYS -> RepeatMode.WEEKDAYS
        else -> RepeatMode.CUSTOM
    }

    fun toggle(days: Int, index: Int): Int = days xor (1 shl index)

    fun isSelected(days: Int, index: Int): Boolean = days and (1 shl index) != 0

    /**
     * Next time (epoch ms) strictly after [now] at [minutes] past local midnight on a selected day;
     * null if no day is selected. Uses the device's local time zone (via [calendar]); the wall-clock
     * time is kept across DST changes. A time that does not exist on a DST "spring forward" day is
     * moved forward by the lenient Calendar (e.g. 02:30 → 03:30), so the schedule still fires that day.
     */
    fun next(now: Long, minutes: Int, days: Int, calendar: Calendar = Calendar.getInstance()): Long? {
        if (days and ALL_DAYS == 0) return null
        val m = minutes.coerceIn(0, 24 * 60 - 1)
        val day = calendar.clone() as Calendar
        day.timeInMillis = now
        // Walk calendar days (date fields only, so DST never shifts the date) for up to 8 days.
        for (i in 0..7) {
            val candidate = calendar.clone() as Calendar
            candidate.clear()
            candidate.set(day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH), m / 60, m % 60, 0)
            val at = candidate.timeInMillis
            if (at > now && isSelected(days, dayIndex(day.get(Calendar.DAY_OF_WEEK)))) return at
            day.add(Calendar.DAY_OF_MONTH, 1)
        }
        return null
    }

    /** Most recent time (epoch ms) at or before [now] at [minutes] on a selected day, within the last 8 days. */
    fun previous(now: Long, minutes: Int, days: Int, calendar: Calendar = Calendar.getInstance()): Long? {
        if (days and ALL_DAYS == 0) return null
        val m = minutes.coerceIn(0, 24 * 60 - 1)
        val day = calendar.clone() as Calendar
        day.timeInMillis = now
        for (i in 0..7) {
            val candidate = calendar.clone() as Calendar
            candidate.clear()
            candidate.set(day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH), m / 60, m % 60, 0)
            val at = candidate.timeInMillis
            if (at <= now && isSelected(days, dayIndex(day.get(Calendar.DAY_OF_WEEK)))) return at
            day.add(Calendar.DAY_OF_MONTH, -1)
        }
        return null
    }

    /**
     * True when a schedule window is in progress: Auto start and Auto stop are both on, the last start
     * time has passed and the Auto stop that follows it (on a selected day, as armed) has not happened yet.
     * Used by "Start on system events" to resume a window after boot / update / clock changes.
     */
    fun isInWindow(now: Long, s: ScheduleSettings, calendar: Calendar = Calendar.getInstance()): Boolean {
        if (!s.startEnabled || !s.stopEnabled) return false
        val lastStart = previous(now, s.startMinutes, s.days, calendar) ?: return false
        val stopAfterStart = next(lastStart, s.stopMinutes, s.days, calendar) ?: return false
        return now < stopAfterStart
    }
}

/** Local persistence (SharedPreferences); survives app restarts and updates. */
object ScheduleStore {

    private fun prefs(context: Context, kind: ScheduleKind): SharedPreferences =
        context.getSharedPreferences(kind.prefsName, Context.MODE_PRIVATE)

    fun load(context: Context, kind: ScheduleKind = ScheduleKind.AUDIO): ScheduleSettings = read(prefs(context, kind))

    fun save(context: Context, s: ScheduleSettings, kind: ScheduleKind = ScheduleKind.AUDIO) = write(prefs(context, kind), s)

    /** Pure SharedPreferences mapping (unit tested with an in-memory SharedPreferences). */
    fun read(p: SharedPreferences): ScheduleSettings {
        val d = ScheduleSettings()
        return ScheduleSettings(
            startEnabled = p.getBoolean("start_enabled", d.startEnabled),
            startMinutes = p.getInt("start_minutes", d.startMinutes).coerceIn(0, 24 * 60 - 1),
            stopEnabled = p.getBoolean("stop_enabled", d.stopEnabled),
            stopMinutes = p.getInt("stop_minutes", d.stopMinutes).coerceIn(0, 24 * 60 - 1),
            days = (p.getInt("days", d.days) and ScheduleMath.ALL_DAYS).takeIf { it != 0 } ?: ScheduleMath.ALL_DAYS,
        )
    }

    fun write(p: SharedPreferences, s: ScheduleSettings) {
        p.edit(commit = true) {
            putBoolean("start_enabled", s.startEnabled)
            putInt("start_minutes", s.startMinutes)
            putBoolean("stop_enabled", s.stopEnabled)
            putInt("stop_minutes", s.stopMinutes)
            putInt("days", s.days)
        }
    }
}
