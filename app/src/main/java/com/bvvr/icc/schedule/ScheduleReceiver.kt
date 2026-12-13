package com.bvvr.icc.schedule

import android.app.AlarmManager
import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.bvvr.icc.R
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.recorder.RecordingService
import com.bvvr.icc.video.VideoRecorderController
import com.bvvr.icc.video.VideoRecordingService

/** Fires a scheduled auto start / auto stop (audio or video), then arms the next occurrence. */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val (kind, isStart) = ScheduleKind.fromAction(intent.action) ?: return
        val s = ScheduleStore.load(context, kind)
        when (kind) {
            ScheduleKind.AUDIO -> if (isStart) { if (s.startEnabled) audioStart(context) } else if (s.stopEnabled) audioStop(context)
            ScheduleKind.VIDEO -> if (isStart) { if (s.startEnabled) videoStart(context) } else if (s.stopEnabled) videoStop(context)
        }
        ScheduleManager.reschedule(context, kind)
    }

    private fun appVisible(): Boolean =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    // ---------------------------------------------------------------- audio

    private fun audioStart(context: Context) {
        if (RecorderController.state.value.isActive) return
        if (VideoRecorderController.state.value.isActive) {
            // One recording uses the microphone at a time.
            ScheduleManager.notifyStartAction(context, R.string.schedule_skipped_video_active)
            return
        }
        if (!ScheduleManager.hasMic(context)) {
            ScheduleManager.notifyStartAction(context)
            return
        }
        // Android 11+ only gives a background-started service microphone access when the app is
        // visible (or after a user tap). On Android 14+ starting a microphone service from the
        // background throws. An exact alarm exempts the *start* itself (Android 12+), not the mic
        // rule, so start directly only when it will really record; otherwise ask with a notification.
        if (appVisible() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, RecordingService::class.java)
                        .setAction(RecordingService.ACTION_START)
                        .putExtra(RecordingService.EXTRA_FROM_SCHEDULE, true),
                )
                return
            } catch (e: Exception) {
                // ForegroundServiceStartNotAllowedException (Android 12+) / SecurityException (14+)
                // or any other refusal: fall back to the notification below.
                android.util.Log.w("BVVR", "Auto start not allowed directly (start-not-allowed=${isStartNotAllowed(e)})", e)
            }
        }
        ScheduleManager.notifyStartAction(context)
    }

    private fun audioStop(context: Context) {
        ScheduleManager.cancelStartNotification(context, ScheduleKind.AUDIO)
        if (!RecorderController.state.value.isActive) return
        try {
            // The recording service is already in the foreground, so this is delivered.
            context.startService(Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- video

    private fun videoStart(context: Context) {
        if (VideoRecorderController.state.value.isActive) return
        if (RecorderController.state.value.isActive) {
            ScheduleManager.notifyVideoStartAction(context, R.string.schedule_skipped_audio_active)
            return
        }
        // Android 14+ blocks starting a camera foreground service from the background, and older
        // versions restrict camera access from the background too. Always ask with a notification;
        // its action opens the camera screen, which starts recording after the user's tap.
        ScheduleManager.notifyVideoStartAction(context)
    }

    private fun videoStop(context: Context) {
        ScheduleManager.cancelStartNotification(context, ScheduleKind.VIDEO)
        if (!VideoRecorderController.state.value.isActive) return
        try {
            context.startService(Intent(context, VideoRecordingService::class.java).setAction(VideoRecordingService.ACTION_STOP))
        } catch (_: Exception) {
        }
    }

    private fun isStartNotAllowed(e: Exception): Boolean =
        e is SecurityException ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException)
}

/**
 * Re-arms schedules after reboot, app update, clock/time-zone change or a change of the
 * "Alarms & reminders" permission. (LOCKED_BOOT_COMPLETED is not used: schedules are stored in
 * credential-encrypted storage, which is not readable before the first unlock; BOOT_COMPLETED
 * arrives right after it.)
 */
class ScheduleBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            -> ScheduleManager.reschedule(context)
        }
    }
}
