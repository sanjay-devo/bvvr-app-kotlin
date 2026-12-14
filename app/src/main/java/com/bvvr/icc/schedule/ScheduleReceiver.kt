package com.bvvr.icc.schedule

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.bvvr.icc.autorec.AutoRecPrefs
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.autorec.AutoTrigger

/**
 * Fires a scheduled auto start / auto stop (audio or video), then arms the next occurrence.
 *
 * 1.0.5: the start is handed to [AutoRecord.autoStart], which records inside the pre-armed
 * foreground service when it is running (no notification tap needed), and otherwise posts a clear
 * notification saying why it could not start. The stop goes to [AutoRecord.autoStop].
 */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val (kind, isStart) = ScheduleKind.fromAction(intent.action) ?: return
        val s = ScheduleStore.load(context, kind)
        try {
            if (isStart) {
                if (s.startEnabled) AutoRecord.autoStart(context, kind, AutoTrigger.SCHEDULE)
            } else if (s.stopEnabled) {
                AutoRecord.autoStop(context, kind)
            }
        } finally {
            ScheduleManager.reschedule(context, kind)
        }
    }
}

/**
 * Re-arms schedules after reboot, app update, clock/time-zone change or a change of the
 * "Alarms & reminders" permission. (LOCKED_BOOT_COMPLETED is not used: schedules are stored in
 * credential-encrypted storage, which is not readable before the first unlock; BOOT_COMPLETED
 * arrives right after it.)
 *
 * 1.0.5:
 * - The armed service is restored with [AutoRecord.syncAll]: directly on Android 8–10; on Android
 *   11+ (where a service started from the background gets no microphone/camera access, and 14+
 *   forbids it from BOOT_COMPLETED) a "Tap to re-arm" notification is posted instead.
 * - autoRecBootStart: after boot, start recording (records directly on Android 8–10; on 11+ the
 *   service cannot be armed yet, so a notification with a Start button is posted).
 * - autoRecStartOnSystemEvents: after boot, app update or a clock / time-zone change, resume a
 *   schedule window that is in progress (Auto start passed, its Auto stop not reached yet).
 */
class ScheduleBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val boot = action == Intent.ACTION_BOOT_COMPLETED || action == ACTION_QUICKBOOT
        val systemEvent = boot || action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED
        if (!systemEvent && action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) return

        ScheduleManager.reschedule(context)
        if (boot || action == Intent.ACTION_MY_PACKAGE_REPLACED) AutoRecord.syncAll(context, fromForeground = false)
        if (!systemEvent) return

        val now = System.currentTimeMillis()
        // Audio first, video second: only one recording can use the microphone, so if both ask,
        // video gets the "audio is recording" notification instead of failing silently.
        ScheduleKind.entries.forEach { kind ->
            val o = AutoRecPrefs.load(context, kind)
            val trigger = when {
                boot && o.bootStart -> AutoTrigger.BOOT
                o.systemEvents && ScheduleMath.isInWindow(now, ScheduleStore.load(context, kind)) -> AutoTrigger.SYSTEM_EVENT
                else -> null
            }
            if (trigger != null) AutoRecord.autoStart(context, kind, trigger)
        }
    }

    companion object {
        /** Some OEM ROMs send this instead of BOOT_COMPLETED after a fast reboot. */
        const val ACTION_QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON"
    }
}
