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
import com.bvvr.icc.video.CameraActivity

/**
 * Arms AlarmManager for the next auto start / auto stop of each [ScheduleKind]. Each alarm uses a
 * stable request code and is cancelled before it is set again, so re-arming never duplicates.
 * No service runs between alarms.
 */
object ScheduleManager {
    const val CHANNEL_ID = "bvvr_schedule"

    // Notification PendingIntent request codes (distinct from alarm codes 40/41/50/51).
    private const val RC_AUDIO_OPEN = 42
    private const val RC_AUDIO_START = 43
    private const val RC_VIDEO_OPEN = 52
    private const val RC_VIDEO_START = 53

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

    /** Audio: notification-based start. A tap on the action is a user interaction, which Android allows to start the microphone service. */
    fun notifyStartAction(context: Context, textOverride: Int? = null) {
        ensureChannel(context)
        val hasMic = hasMic(context)
        val open = PendingIntent.getActivity(
            context, RC_AUDIO_OPEN, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = textOverride ?: if (hasMic) R.string.schedule_notif_text else R.string.schedule_notif_mic
        val b = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.schedule_notif_title))
            .setContentText(context.getString(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(60 * 60_000L)
        if (hasMic && textOverride == null) {
            val start = PendingIntent.getForegroundService(
                context, RC_AUDIO_START,
                Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_START),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(R.drawable.ic_mic, context.getString(R.string.start_recording), start)
        }
        post(context, ScheduleKind.AUDIO.notificationId, b)
    }

    /**
     * Video: Android does not let a camera foreground service start from the background, so the
     * scheduled start is a notification whose action opens the camera screen and starts recording
     * from there (a visible activity, after the user's tap).
     */
    fun notifyVideoStartAction(context: Context, textOverride: Int? = null) {
        ensureChannel(context)
        val ready = hasCamera(context) && hasMic(context)
        val open = PendingIntent.getActivity(
            context, RC_VIDEO_OPEN, CameraActivity.intent(context, autoRecord = false).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = textOverride ?: if (ready) R.string.video_schedule_notif_text else R.string.video_schedule_notif_perm
        val b = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_videocam)
            .setContentTitle(context.getString(R.string.video_schedule_notif_title))
            .setContentText(context.getString(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(60 * 60_000L)
        if (textOverride == null) {
            val start = PendingIntent.getActivity(
                context, RC_VIDEO_START, CameraActivity.intent(context, autoRecord = true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(R.drawable.ic_videocam, context.getString(R.string.start_video_recording), start)
        }
        post(context, ScheduleKind.VIDEO.notificationId, b)
    }

    private fun post(context: Context, id: Int, b: NotificationCompat.Builder) {
        try {
            context.getSystemService(NotificationManager::class.java).notify(id, b.build())
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS denied: nothing can be shown.
        }
    }

    fun cancelStartNotification(context: Context, kind: ScheduleKind = ScheduleKind.AUDIO) {
        context.getSystemService(NotificationManager::class.java).cancel(kind.notificationId)
    }

    private fun ensureChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ID, context.getString(R.string.schedule_channel), NotificationManager.IMPORTANCE_HIGH,
        ).apply { description = context.getString(R.string.schedule_channel_desc) }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}
