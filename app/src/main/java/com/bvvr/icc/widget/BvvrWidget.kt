package com.bvvr.icc.widget

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.bvvr.icc.R
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.recorder.RecorderState
import com.bvvr.icc.recorder.RecordingService
import com.bvvr.icc.ui.MainActivity
import com.bvvr.icc.video.VideoRecorderController
import com.bvvr.icc.video.VideoRecorderState

/** 1x1 audio widget: Play icon when idle, Pause icon while recording; tap toggles. */
class BvvrIconWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        BvvrWidget.updateAll(context)
    }
}

/**
 * 1x1 video widget (1.0.5): video icon with a small play / pause symbol under it; tap starts a video
 * recording, tap again stops and saves it. The tap goes through [VideoWidgetActivity], a short-lived
 * transparent screen, because Android 14+ only lets an app start a camera foreground service while
 * it is visible.
 */
class VideoWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        BvvrWidget.updateVideo(context)
    }
}

object BvvrWidget {

    private fun iconIds(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, BvvrIconWidgetProvider::class.java))

    private fun videoIds(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, VideoWidgetProvider::class.java))

    /** Refreshes every BVVR widget (audio and video). */
    fun updateAll(context: Context, state: RecorderState = RecorderController.state.value) {
        val icons = iconIds(context)
        if (icons.isNotEmpty()) {
            try {
                AppWidgetManager.getInstance(context).updateAppWidget(icons, buildIcon(context, state))
            } catch (_: Exception) {
            }
        }
        updateVideo(context)
    }

    // ---------------------------------------------------------------- audio 1x1 (unchanged)

    private fun buildIcon(context: Context, state: RecorderState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_bvvr_icon)
        views.setImageViewResource(
            R.id.widgetIcon,
            if (state.isActive) R.drawable.widget_icon_pause else R.drawable.widget_icon_play,
        )
        views.setContentDescription(
            R.id.widgetIcon,
            context.getString(if (state.isActive) R.string.stop_recording else R.string.start_recording),
        )
        views.setOnClickPendingIntent(R.id.widgetIcon, toggleIntent(context, state))
        return views
    }

    /** Start/stop through RecordingService; opens the app only when the mic permission is missing. */
    private fun toggleIntent(context: Context, state: RecorderState): PendingIntent {
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        return if (hasMic || state.isActive) {
            // Widget interactions may start a microphone foreground service from the background.
            PendingIntent.getForegroundService(
                context, REQUEST_TOGGLE,
                Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_WIDGET_TOGGLE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        } else {
            // Microphone permission can only be granted in the app, so only then is it opened.
            PendingIntent.getActivity(
                context, REQUEST_OPEN,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }

    // ---------------------------------------------------------------- video 1x1

    /** Called on every video state change, at app start (boot / app update) and by the provider. */
    fun updateVideo(context: Context, state: VideoRecorderState = VideoRecorderController.state.value) {
        val ids = videoIds(context)
        if (ids.isEmpty()) return
        try {
            AppWidgetManager.getInstance(context).updateAppWidget(ids, buildVideo(context, state))
        } catch (_: Exception) {
        }
    }

    private fun buildVideo(context: Context, state: VideoRecorderState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_video_icon)
        val active = state.isActive
        views.setImageViewResource(
            R.id.widgetVideoIcon,
            if (active) R.drawable.widget_video_pause else R.drawable.widget_video_play,
        )
        views.setContentDescription(
            R.id.widgetVideoIcon,
            context.getString(if (active) R.string.stop_video_recording else R.string.start_video_recording),
        )
        // The trampoline decides at tap time (start, stop, or open the app for permissions), so the
        // widget never acts on a stale state.
        val tap = PendingIntent.getActivity(
            context, REQUEST_VIDEO_TOGGLE,
            Intent(context, VideoWidgetActivity::class.java)
                .setAction(VideoWidgetActivity.ACTION_TOGGLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        views.setOnClickPendingIntent(R.id.widgetVideoIcon, tap)
        return views
    }

    private const val REQUEST_TOGGLE = 20
    private const val REQUEST_OPEN = 21
    private const val REQUEST_VIDEO_TOGGLE = 22
}
