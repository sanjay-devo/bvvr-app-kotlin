package com.bvvr.icc.autorec

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationCompat
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotificationPrivacy
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.bvvr.icc.R
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.recorder.RecordingService
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.schedule.ScheduleMath
import com.bvvr.icc.schedule.ScheduleStore
import com.bvvr.icc.ui.AudioSettingsActivity
import com.bvvr.icc.ui.MainActivity
import com.bvvr.icc.ui.VideoSettingsActivity
import com.bvvr.icc.video.CameraActivity
import com.bvvr.icc.video.VideoRecorderController
import com.bvvr.icc.video.VideoRecordingService
import java.util.Calendar

/**
 * 1.0.5 armed foreground-service architecture for automatic recording.
 *
 * Root cause of 1.0.4's "tap the notification" fallback: Android 11+ only gives microphone/camera
 * access to a foreground service that was started while the app was visible, and Android 14+ refuses
 * to start such a service from the background at all. An alarm firing with BVVR closed therefore
 * could not record.
 *
 * Fix: when the user enables Auto start (or "start when charging") on a visible screen, BVVR starts
 * the recording service right away in an idle "armed" state — a foreground service of type
 * microphone (audio) or camera|microphone (video) with a quiet "Auto record armed — next at HH:MM"
 * notification. It opens no microphone or camera and holds no wake lock while idle. Because it was
 * started from the foreground it keeps while-in-use access, so when the alarm fires the receiver
 * hands the start to the running service *in process* (no new service start, no new
 * startForeground) and it records directly — app closed, screen off, Doze.
 *
 * When the armed service is not running (killed by the system, force-stopped, after a reboot or app
 * update), an automatic start can not record on Android 11+: a clear notification says so and its
 * Start button / tap re-arms from a visible (invisible-window) screen. Nothing is faked.
 */
object AutoRecord {
    private const val TAG = "BVVR-AutoRec"
    const val CHANNEL_ARMED = "bvvr_autorec_armed"
    private const val RC_BASE = 300
    private const val NOTIF_STARTED_AUDIO = 3111
    private const val NOTIF_STARTED_VIDEO = 3112
    const val NOTIF_REARM = 3120

    fun appVisible(): Boolean = try {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    } catch (_: Exception) {
        false
    }

    fun armedRunning(kind: ScheduleKind): Boolean = when (kind) {
        ScheduleKind.AUDIO -> RecordingService.armedInstance != null
        ScheduleKind.VIDEO -> VideoRecordingService.armedInstance != null
    }

    /** The running armed service of a kind, as the shared [ArmedService] surface. */
    private fun armed(kind: ScheduleKind): ArmedService? = when (kind) {
        ScheduleKind.AUDIO -> RecordingService.armedInstance
        ScheduleKind.VIDEO -> VideoRecordingService.armedInstance
    }

    fun shouldArm(context: Context, kind: ScheduleKind): Boolean =
        AutoRecPolicy.shouldArm(ScheduleStore.load(context, kind), AutoRecPrefs.load(context, kind))

    // ---------------------------------------------------------------- arming

    fun syncAll(context: Context, fromForeground: Boolean) {
        ScheduleKind.entries.forEach { sync(context, it, fromForeground) }
    }

    /**
     * Brings the armed service in line with the settings. [fromForeground] = called from a visible
     * screen (settings change, app opened, re-arm tap): only then can a disarmed service be armed
     * with real microphone/camera access on Android 11+.
     */
    fun sync(context: Context, kind: ScheduleKind, fromForeground: Boolean) {
        val want = shouldArm(context, kind)
        val running = armedRunning(kind)
        try {
            when {
                // In-process calls: never re-start or re-promote the armed service (that could drop its access).
                want && running -> armed(kind)?.refreshArmed()
                // Missing microphone/camera permission: the settings screen is asking for it right now
                // (and syncs again with the answer); from the background, say what is missing.
                want && !hasPermissions(context, kind) -> if (!fromForeground) notifyFailure(context, kind, AutoFailure.PERMISSION)
                want && (fromForeground || AutoRecPolicy.canArmFromBackground(Build.VERSION.SDK_INT)) ->
                    ContextCompat.startForegroundService(
                        context, serviceIntent(context, kind, ACTION_ARM).putExtra(EXTRA_FG_REQUIRED, true),
                    )
                want -> notifyRearm(context)
                running -> armed(kind)?.disarm()
            }
            if (!want || running || fromForeground) cancelRearmIfNotNeeded(context)
        } catch (e: Exception) {
            Log.w(TAG, "sync $kind failed", e)
            if (want) notifyFailure(context, kind, AutoFailure.START_BLOCKED)
        }
    }

    private fun hasPermissions(context: Context, kind: ScheduleKind): Boolean =
        if (kind == ScheduleKind.AUDIO) ScheduleManager.hasMic(context) else ScheduleManager.hasCamera(context)

    private fun serviceIntent(context: Context, kind: ScheduleKind, action: String): Intent = when (kind) {
        ScheduleKind.AUDIO -> Intent(context, RecordingService::class.java)
        ScheduleKind.VIDEO -> Intent(context, VideoRecordingService::class.java)
    }.setAction(action)

    // ---------------------------------------------------------------- automatic start / stop

    /**
     * Starts an automatic recording the best way Android allows. Returns true when a recording is
     * running or was handed to a running service; false when a notification was posted instead.
     */
    fun autoStart(context: Context, kind: ScheduleKind, trigger: AutoTrigger): Boolean {
        val audio = RecorderController.state.value.isActive
        val video = VideoRecorderController.state.value.isActive
        if (kind == ScheduleKind.AUDIO && audio || kind == ScheduleKind.VIDEO && video) return true
        if (audio || video) { // one recording uses the microphone at a time
            notifyFailure(context, kind, AutoFailure.MIC_BUSY)
            return false
        }
        if (!hasPermissions(context, kind)) {
            notifyFailure(context, kind, AutoFailure.PERMISSION)
            return false
        }
        val path = AutoRecPolicy.startPath(
            Build.VERSION.SDK_INT, video = kind == ScheduleKind.VIDEO, armedRunning = armedRunning(kind), appVisible = appVisible(),
        )
        Log.i(TAG, "autoStart $kind trigger=$trigger path=$path")
        return when (path) {
            AutoRecPolicy.StartPath.ARMED_SERVICE -> armed(kind)?.startAuto(trigger) ?: false
            AutoRecPolicy.StartPath.DIRECT -> try {
                ContextCompat.startForegroundService(
                    context,
                    serviceIntent(context, kind, if (kind == ScheduleKind.AUDIO) RecordingService.ACTION_START else VideoRecordingService.ACTION_START)
                        .putExtra(EXTRA_FG_REQUIRED, true)
                        .putExtra(EXTRA_TRIGGER, trigger.name),
                )
                true
            } catch (e: Exception) {
                Log.w(TAG, "direct start refused", e)
                notifyFailure(context, kind, AutoFailure.START_BLOCKED)
                false
            }
            AutoRecPolicy.StartPath.NOTIFY -> {
                notifyFailure(context, kind, AutoFailure.NOT_ARMED)
                false
            }
        }
    }

    fun autoStop(context: Context, kind: ScheduleKind) {
        ScheduleManager.cancelStartNotification(context, kind)
        try {
            when (kind) {
                ScheduleKind.AUDIO -> RecorderController.stop(context)
                ScheduleKind.VIDEO -> VideoRecorderController.stop(context)
            }
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- notifications

    /** Called by a service once an automatic recording really started. */
    fun onAutoStarted(context: Context, kind: ScheduleKind) {
        ScheduleManager.cancelStartNotification(context, kind)
        if (!AutoRecPrefs.load(context, kind).launchActivity) return
        val open = openIntent(context, kind)
        if (appVisible()) {
            // Visible already: bringing BVVR forward is allowed.
            try { context.startActivity(open); return } catch (_: Exception) {}
        }
        // Background activity starts are blocked (and a full-screen intent is reserved for calls and
        // alarms), so a high-priority tap-to-open notification is the honest equivalent.
        ensureStatusChannel(context)
        val b = NotificationCompat.Builder(context, ScheduleManager.CHANNEL_ID)
            .setSmallIcon(if (kind == ScheduleKind.AUDIO) R.drawable.ic_notification else R.drawable.ic_videocam)
            .setContentTitle(context.getString(if (kind == ScheduleKind.AUDIO) R.string.autorec_started_audio else R.string.autorec_started_video))
            .setContentText(context.getString(R.string.autorec_started_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(PendingIntent.getActivity(context, RC_BASE + 1 + kind.ordinal, open, FLAGS))
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
        post(
            context, if (kind == ScheduleKind.AUDIO) NOTIF_STARTED_AUDIO else NOTIF_STARTED_VIDEO, b.build(),
            if (kind == ScheduleKind.AUDIO) NotifKind.AUDIO_AUTO_STARTED else NotifKind.VIDEO_AUTO_STARTED,
        )
    }

    private fun openIntent(context: Context, kind: ScheduleKind): Intent = when (kind) {
        ScheduleKind.AUDIO -> Intent(context, MainActivity::class.java)
        ScheduleKind.VIDEO -> CameraActivity.intent(context, autoRecord = false)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** A clear notification for an automatic start that did not happen. Tap / Start re-arms and starts. */
    fun notifyFailure(context: Context, kind: ScheduleKind, failure: AutoFailure) {
        ensureStatusChannel(context)
        val video = kind == ScheduleKind.VIDEO
        val text = when (failure) {
            AutoFailure.NOT_ARMED -> R.string.autorec_fail_not_armed
            AutoFailure.PERMISSION -> if (video) R.string.autorec_fail_permission_video else R.string.autorec_fail_permission_audio
            AutoFailure.MIC_BUSY -> if (video) R.string.schedule_skipped_audio_active else R.string.schedule_skipped_video_active
            AutoFailure.CAMERA_IN_USE -> R.string.autorec_fail_camera_in_use
            AutoFailure.STORAGE_LOW -> R.string.autorec_fail_storage
            AutoFailure.START_BLOCKED -> R.string.autorec_fail_blocked
        }
        val tap = when (failure) {
            // Permissions can only be granted in the app.
            AutoFailure.PERMISSION -> PendingIntent.getActivity(context, RC_BASE + 10 + kind.ordinal, openIntent(context, kind), FLAGS)
            else -> PendingIntent.getActivity(context, RC_BASE + 20 + kind.ordinal, AutoRecordActivity.intent(context, kind, start = false), FLAGS)
        }
        val b = NotificationCompat.Builder(context, ScheduleManager.CHANNEL_ID)
            .setSmallIcon(if (video) R.drawable.ic_videocam else R.drawable.ic_notification)
            .setContentTitle(context.getString(if (video) R.string.video_schedule_notif_title else R.string.schedule_notif_title))
            .setContentText(context.getString(text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(text)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setTimeoutAfter(60 * 60_000L)
        if (failure == AutoFailure.NOT_ARMED || failure == AutoFailure.START_BLOCKED || failure == AutoFailure.CAMERA_IN_USE) {
            val start = PendingIntent.getActivity(context, RC_BASE + 30 + kind.ordinal, AutoRecordActivity.intent(context, kind, start = true), FLAGS)
            b.addAction(
                if (video) R.drawable.ic_videocam else R.drawable.ic_mic,
                context.getString(if (video) R.string.start_video_recording else R.string.start_recording),
                start,
            )
        }
        post(context, kind.notificationId, b.build(), if (video) NotifKind.VIDEO_SCHEDULE_ALERT else NotifKind.AUDIO_SCHEDULE_ALERT)
    }

    /** Auto record should be armed but cannot be from the background (reboot, update, killed). */
    fun notifyRearm(context: Context) {
        ensureStatusChannel(context)
        val tap = PendingIntent.getActivity(context, RC_BASE + 40, AutoRecordActivity.intent(context, null, start = false), FLAGS)
        val b = NotificationCompat.Builder(context, ScheduleManager.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.autorec_rearm_title))
            .setContentText(context.getString(R.string.autorec_rearm_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.autorec_rearm_text)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .addAction(R.drawable.ic_notification, context.getString(R.string.autorec_rearm_action), tap)
        post(context, NOTIF_REARM, b.build(), NotifKind.REARM)
    }

    private fun cancelRearmIfNotNeeded(context: Context) {
        val stillNeeded = ScheduleKind.entries.any { shouldArm(context, it) && !armedRunning(it) }
        if (!stillNeeded) context.getSystemService(NotificationManager::class.java).cancel(NOTIF_REARM)
    }

    /** The armed service's own (low-priority, silent) foreground notification. */
    fun armedNotification(context: Context, kind: ScheduleKind): Notification {
        ensureArmedChannel(context)
        val settings = if (kind == ScheduleKind.AUDIO) AudioSettingsActivity::class.java else VideoSettingsActivity::class.java
        val open = PendingIntent.getActivity(
            context, RC_BASE + 50 + kind.ordinal,
            Intent(context, settings).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), FLAGS,
        )
        val b = NotificationCompat.Builder(context, CHANNEL_ARMED)
            .setSmallIcon(if (kind == ScheduleKind.AUDIO) R.drawable.ic_notification else R.drawable.ic_videocam)
            .setContentTitle(context.getString(if (kind == ScheduleKind.AUDIO) R.string.autorec_armed_audio else R.string.autorec_armed_video))
            .setContentText(nextLabel(context, kind))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
        // 1.0.7: mandatory foreground notification — minimised (never removed) when its category is hidden.
        return NotificationPrivacy.decorate(
            context, b, if (kind == ScheduleKind.AUDIO) NotifKind.AUDIO_ARMED else NotifKind.VIDEO_ARMED,
        ).build()
    }

    /** "Next at 10:00" / "Next at Mon 10:00" / "Starts when the charger is connected". */
    fun nextLabel(context: Context, kind: ScheduleKind): String {
        val s = ScheduleStore.load(context, kind)
        val o = AutoRecPrefs.load(context, kind)
        val now = System.currentTimeMillis()
        val next = if (s.startEnabled) ScheduleMath.next(now, s.startMinutes, s.days) else null
        if (next != null) {
            val time = DateFormat.getTimeFormat(context).format(java.util.Date(next))
            val today = Calendar.getInstance().apply { timeInMillis = now }
            val at = Calendar.getInstance().apply { timeInMillis = next }
            val label = if (today.get(Calendar.DAY_OF_YEAR) == at.get(Calendar.DAY_OF_YEAR) && today.get(Calendar.YEAR) == at.get(Calendar.YEAR)) {
                time
            } else {
                DateFormat.format("EEE", at).toString() + " " + time
            }
            return context.getString(R.string.autorec_next_at, label) +
                if (o.powerStart) " · " + context.getString(R.string.autorec_or_charging) else ""
        }
        return context.getString(if (o.powerStart) R.string.autorec_on_charging else R.string.autorec_waiting)
    }

    /** 1.0.7: every Auto record notification goes through the central privacy policy. */
    private fun post(context: Context, id: Int, n: Notification, kind: NotifKind) {
        NotificationPrivacy.post(context, id, n, kind)
    }

    private fun ensureStatusChannel(context: Context) {
        val channel = NotificationChannel(
            ScheduleManager.CHANNEL_ID, context.getString(R.string.schedule_channel), NotificationManager.IMPORTANCE_HIGH,
        ).apply { description = context.getString(R.string.schedule_channel_desc) }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun ensureArmedChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ARMED, context.getString(R.string.autorec_armed_channel), NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = context.getString(R.string.autorec_armed_channel_desc)
            setShowBadge(false)
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    const val ACTION_ARM = "com.bvvr.icc.autorec.ARM"
    const val ACTION_DISARM = "com.bvvr.icc.autorec.DISARM"
    /** Set on intents sent with startForegroundService(): the service must call startForeground(). */
    const val EXTRA_FG_REQUIRED = "fg_required"
    const val EXTRA_TRIGGER = "auto_trigger"
}
