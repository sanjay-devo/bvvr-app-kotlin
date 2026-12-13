package com.bvvr.icc.widget

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.bvvr.icc.R
import com.bvvr.icc.recorder.RecStatus
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.recorder.RecorderState
import com.bvvr.icc.recorder.RecordingService
import com.bvvr.icc.ui.MainActivity
import com.bvvr.icc.util.Format

/** Home screen widget: one large Start/Stop button, status and live duration. */
class BvvrWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        BvvrWidget.updateAll(context)
    }
}

/** 1x1 icon-only widget: Play icon when idle, Pause icon while recording; tap toggles. */
class BvvrIconWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        BvvrWidget.updateAll(context)
    }
}

object BvvrWidget {

    private fun iconIds(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, BvvrIconWidgetProvider::class.java))

    fun ids(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, BvvrWidgetProvider::class.java))

    fun updateAll(context: Context, state: RecorderState = RecorderController.state.value) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = ids(context)
        if (ids.isNotEmpty()) {
            try {
                manager.updateAppWidget(ids, build(context, state))
            } catch (_: Exception) {
            }
        }
        val icons = iconIds(context)
        if (icons.isNotEmpty()) {
            try {
                manager.updateAppWidget(icons, buildIcon(context, state))
            } catch (_: Exception) {
            }
        }
    }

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

    /** Lightweight per-second update of the timer only. */
    fun updateTimer(context: Context, elapsedMs: Long) {
        val ids = ids(context)
        if (ids.isEmpty()) return
        val views = RemoteViews(context.packageName, R.layout.widget_bvvr)
        views.setTextViewText(R.id.widgetTimer, Format.timer(elapsedMs))
        try {
            AppWidgetManager.getInstance(context).partiallyUpdateAppWidget(ids, views)
        } catch (_: Exception) {
        }
    }

    private fun build(context: Context, state: RecorderState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_bvvr)
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        views.setTextViewText(R.id.widgetTimer, Format.timer(state.elapsedMs()))
        val status = when {
            state.status == RecStatus.RECORDING -> context.getString(R.string.status_recording)
            state.status == RecStatus.PAUSED -> context.getString(R.string.status_paused)
            !hasMic -> context.getString(R.string.widget_mic_needed)
            else -> context.getString(R.string.widget_not_recording)
        }
        views.setTextViewText(R.id.widgetStatus, status)
        views.setImageViewResource(
            R.id.widgetDot,
            if (state.status == RecStatus.RECORDING) R.drawable.widget_dot_recording else R.drawable.widget_dot_idle,
        )
        views.setViewVisibility(R.id.widgetStart, if (state.isActive) View.GONE else View.VISIBLE)
        views.setViewVisibility(R.id.widgetStop, if (state.isActive) View.VISIBLE else View.GONE)
        views.setTextViewText(
            R.id.widgetStartText,
            context.getString(if (hasMic) R.string.start_recording else R.string.perm_mic_allow),
        )

        val action = toggleIntent(context, state)
        views.setOnClickPendingIntent(R.id.widgetStart, action)
        views.setOnClickPendingIntent(R.id.widgetStop, action)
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

    private const val REQUEST_TOGGLE = 20
    private const val REQUEST_OPEN = 21
}
