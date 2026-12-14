package com.bvvr.icc.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.bvvr.icc.autorec.AutoRecordActivity
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotificationPrivacy

/**
 * Arms AlarmManager for the next auto start / auto stop of each [ScheduleKind]. Each alarm uses a
 * stable request code and is cancelled before it is set again, so re-arming never duplicates.
 * Between alarms nothing runs unless Auto record is armed (see [com.bvvr.icc.autorec.AutoRecord]).
 *
 * 1.0.9: the auto start is ALWAYS the exact broadcast alarm below, handled in process by the armed
 * Auto record service (which keeps running — with a minimal notification — while the Privacy switch
 * is ON). 1.0.8 used setAlarmClock() with an activity PendingIntent for hidden schedules; Android
 * 13-16 deliver alarm operations with background activity launches denied (AlarmManagerService
 * mActivityOptsRestrictBal / mOptsWithFgsForAlarmClock → setPendingIntentBackgroundActivityLaunchAllowed
 * (false)), so that activity never opened and nothing recorded. The alarm-clock form is now only
 * cancelled (cleans up alarms left by 1.0.8, and its alarm icon in the status bar).
 */
object ScheduleManager {
    const val CHANNEL_ID = NotificationPrivacy.CHANNEL_SCHEDULE
    private const val RC_CLOCK_OFFSET = 1000
    private const val TAG = "BVVR-Auto"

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
        val startAt = if (s.startEnabled) ScheduleMath.next(now, s.startMinutes, s.days) else null
        // Legacy 1.0.8 alarm-clock start (blocked by Android 13+): always removed.
        cancelClockStart(context, kind)
        arm(context, kind.startAction, kind.startRequestCode, startAt)
        if (startAt != null) Log.i(TAG, "start alarm $kind at $startAt exact=${canExact(context)}")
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
                // foreground service (subject to the microphone/camera rules handled in AutoRecord).
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                // No "Alarms & reminders" access: inexact, may be delayed by the system (Doze batching).
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "exact alarm refused, using inexact", e)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** The 1.0.8 alarm-clock operation (same request code / intent filter), only to cancel it. */
    private fun clockIntent(context: Context, kind: ScheduleKind, at: Long, flags: Int): PendingIntent? =
        PendingIntent.getActivity(
            context, kind.startRequestCode + RC_CLOCK_OFFSET, AutoRecordActivity.scheduledIntent(context, kind, at),
            PendingIntent.FLAG_IMMUTABLE or flags,
        )

    private fun cancelClockStart(context: Context, kind: ScheduleKind) {
        val pi = clockIntent(context, kind, 0L, PendingIntent.FLAG_NO_CREATE) ?: return
        context.getSystemService(AlarmManager::class.java).cancel(pi)
        pi.cancel()
    }

    fun hasMic(context: Context) = granted(context, Manifest.permission.RECORD_AUDIO)
    fun hasCamera(context: Context) = granted(context, Manifest.permission.CAMERA)

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Removes the kind's scheduled / failure alert (one stable id per kind). */
    fun cancelStartNotification(context: Context, kind: ScheduleKind = ScheduleKind.AUDIO) {
        NotificationPrivacy.cancel(context, NotifKind.scheduled(kind == ScheduleKind.VIDEO))
    }
}
