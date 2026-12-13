package com.bvvr.icc.schedule

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.recorder.RecordingService

/** Fires the scheduled auto start / auto stop, then arms the next occurrence. */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val s = ScheduleStore.load(context)
        when (intent.action) {
            ScheduleManager.ACTION_AUTO_START -> if (s.startEnabled) autoStart(context)
            ScheduleManager.ACTION_AUTO_STOP -> if (s.stopEnabled) autoStop(context)
        }
        ScheduleManager.reschedule(context)
    }

    private fun autoStart(context: Context) {
        if (RecorderController.state.value.isActive) return
        if (!ScheduleManager.hasMic(context)) {
            ScheduleManager.notifyStartAction(context)
            return
        }
        // Android 11+ only lets the microphone start while the app is visible (or from a user tap on a
        // notification/widget). Start directly when allowed; otherwise ask with a notification.
        val visible = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (visible || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_START),
                )
                return
            } catch (_: Exception) {
            }
        }
        ScheduleManager.notifyStartAction(context)
    }

    private fun autoStop(context: Context) {
        ScheduleManager.cancelStartNotification(context)
        if (!RecorderController.state.value.isActive) return
        try {
            // The recording service is already in the foreground, so this is always delivered.
            context.startService(Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
        } catch (_: Exception) {
        }
    }
}

/** Re-arms schedules after reboot, app update, clock/timezone change or exact-alarm permission change. */
class ScheduleBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            -> ScheduleManager.reschedule(context)
        }
    }
}
