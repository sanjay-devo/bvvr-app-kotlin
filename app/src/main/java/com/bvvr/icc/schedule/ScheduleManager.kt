package com.bvvr.icc.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Arms AlarmManager for the next auto start / auto stop of each [ScheduleKind]. Each alarm uses a
 * stable request code and is cancelled before it is set again, so re-arming never duplicates.
 * Between alarms nothing runs unless Auto record is armed (see [com.bvvr.icc.autorec.AutoRecord]).
 */
object ScheduleManager {
    const val CHANNEL_ID = "bvvr_schedule"

    fun canExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** Re-arms every schedule (audio and video). Safe to call any number of times. */
    fun reschedule(context: Context) {
        ScheduleKind.entries.forEach { reschedule(context, it) }
    }

    fun reschedule(context: Context, kind: ScheduleKind) {
        val s = ScheduleStore.load(context, kind)
        val now = System.currentTimeMillis()
        arm(context, kind.startAction, kind.startRequestCode, if (s.startEnabled) ScheduleMath.next(now, s.startMinutes, s.days) else null)
        arm(context, kind.stopAction, kind.stopRequestCode, if (s.stopEnabled) ScheduleMath.next(now, s.stopMinutes, s.days) else null)
    }

    private fun alarmIntent(context: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context, code, Intent(context, ScheduleReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun arm(context: Context, action: String, code: Int, at: Long?) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = alarmIntent(context, action, code)
        am.cancel(pi) // cancel-before-set: never two alarms for one schedule
        if (at == null) return
        try {
            if (canExact(context)) {
                // Exact even in Doze; on Android 12+ an exact alarm also lets the receiver start a
                // foreground service (subject to the microphone/camera rules handled in ScheduleReceiver).
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                // No "Alarms & reminders" access: inexact, may be delayed by the system (Doze batching).
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun hasMic(context: Context) = granted(context, Manifest.permission.RECORD_AUDIO)
    fun hasCamera(context: Context) = granted(context, Manifest.permission.CAMERA)

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun cancelStartNotification(context: Context, kind: ScheduleKind = ScheduleKind.AUDIO) {
        context.getSystemService(NotificationManager::class.java).cancel(kind.notificationId)
    }
}
