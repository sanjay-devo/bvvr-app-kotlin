package com.bvvr.icc.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.bvvr.icc.autorec.AutoRecPolicy
import com.bvvr.icc.autorec.AutoRecordActivity
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotificationPrivacy
import com.bvvr.icc.ui.MainActivity

/**
 * Arms AlarmManager for the next auto start / auto stop of each [ScheduleKind]. Each alarm uses a
 * stable request code and is cancelled before it is set again, so re-arming never duplicates.
 * Between alarms nothing runs unless Auto record is armed (see [com.bvvr.icc.autorec.AutoRecord]).
 *
 * 1.0.8: when the armed foreground service may not run (its notification is hidden by a Privacy
 * switch), the auto start is an exact *alarm clock* (setAlarmClock) whose operation opens the
 * invisible [AutoRecordActivity] at the start time. Android lets an alarm-clock alarm bring up an
 * activity, and while that screen is up BVVR is visible, so the microphone / camera foreground
 * service may be started (Android 11-16 while-in-use rules; Android 14+ types are declared in the
 * manifest). It needs the "Alarms & reminders" permission (canScheduleExactAlarms); without it the
 * classic broadcast alarm is used and Android may refuse a background microphone / camera start —
 * that start then fails gracefully (see AutoRecord.autoStart).
 */
object ScheduleManager {
    const val CHANNEL_ID = NotificationPrivacy.CHANNEL_SCHEDULE
    private const val RC_CLOCK_OFFSET = 1000
    private const val RC_SHOW = 990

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
        val wake = AutoRecPolicy.startWake(
            armedServiceAllowed = NotificationPrivacy.load(context).allowsArmedService(kind == ScheduleKind.VIDEO),
            canExact = canExact(context),
            sdk = Build.VERSION.SDK_INT,
        )
        // Cancel both forms first: exactly one start alarm per kind, whichever form it takes.
        cancelClockStart(context, kind)
        if (wake == AutoRecPolicy.Wake.ALARM_CLOCK_ACTIVITY && startAt != null && armClockStart(context, kind, startAt)) {
            arm(context, kind.startAction, kind.startRequestCode, null) // cancel the broadcast form
        } else {
            arm(context, kind.startAction, kind.startRequestCode, startAt)
        }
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
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    private fun clockIntent(context: Context, kind: ScheduleKind, at: Long, flags: Int): PendingIntent? =
        PendingIntent.getActivity(
            context, kind.startRequestCode + RC_CLOCK_OFFSET, AutoRecordActivity.scheduledIntent(context, kind, at),
            PendingIntent.FLAG_IMMUTABLE or flags,
        )

    /** Exact alarm clock that opens the invisible Auto record screen at [at]. False if not permitted. */
    private fun armClockStart(context: Context, kind: ScheduleKind, at: Long): Boolean {
        if (!canExact(context)) return false
        val am = context.getSystemService(AlarmManager::class.java)
        val op = clockIntent(context, kind, at, PendingIntent.FLAG_UPDATE_CURRENT) ?: return false
        val show = PendingIntent.getActivity(
            context, RC_SHOW, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), op)
            true
        } catch (_: SecurityException) {
            false // exact alarms revoked meanwhile: fall back to the broadcast alarm
        }
    }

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
