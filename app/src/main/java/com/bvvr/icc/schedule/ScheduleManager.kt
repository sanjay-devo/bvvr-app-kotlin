package com.bvvr.icc.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.bvvr.icc.R
import com.bvvr.icc.recorder.RecordingService
import com.bvvr.icc.ui.MainActivity

/** Arms AlarmManager for the next auto start / auto stop. Each works independently. */
object ScheduleManager {
    const val ACTION_AUTO_START = "com.bvvr.icc.schedule.AUTO_START"
    const val ACTION_AUTO_STOP = "com.bvvr.icc.schedule.AUTO_STOP"
    const val CHANNEL_ID = "bvvr_schedule"
    const val NOTIFICATION_ID = 3003
    private const val WINDOW_MS = 5 * 60_000L

    fun canExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun reschedule(context: Context) {
        val s = ScheduleStore.load(context)
        val now = System.currentTimeMillis()
        arm(context, ACTION_AUTO_START, 40, if (s.startEnabled) ScheduleMath.next(now, s.startMinutes, s.days) else null)
        arm(context, ACTION_AUTO_STOP, 41, if (s.stopEnabled) ScheduleMath.next(now, s.stopMinutes, s.days) else null)
    }

    private fun arm(context: Context, action: String, code: Int, at: Long?) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, code, Intent(context, ScheduleReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        am.cancel(pi)
        if (at == null) return
        try {
            if (canExact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setWindow(AlarmManager.RTC_WAKEUP, at, WINDOW_MS, pi)
        } catch (_: SecurityException) {
            am.setWindow(AlarmManager.RTC_WAKEUP, at, WINDOW_MS, pi)
        }
    }

    fun hasMic(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Notification-based start: a user tap is always allowed to start the microphone service. */
    fun notifyStartAction(context: Context) {
        ensureChannel(context)
        val hasMic = hasMic(context)
        val open = PendingIntent.getActivity(
            context, 42, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.schedule_notif_title))
            .setContentText(context.getString(if (hasMic) R.string.schedule_notif_text else R.string.schedule_notif_mic))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(60 * 60_000L)
        if (hasMic) {
            val start = PendingIntent.getForegroundService(
                context, 43, Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_START),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(R.drawable.ic_notif_play, context.getString(R.string.start_recording), start)
        }
        try {
            context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, b.build())
        } catch (_: SecurityException) {
        }
    }

    fun cancelStartNotification(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun ensureChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ID, context.getString(R.string.schedule_channel), NotificationManager.IMPORTANCE_HIGH,
        ).apply { description = context.getString(R.string.schedule_channel_desc) }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}
