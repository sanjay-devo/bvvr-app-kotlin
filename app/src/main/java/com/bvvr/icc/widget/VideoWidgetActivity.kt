package com.bvvr.icc.widget

import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotificationPrivacy
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.bvvr.icc.R
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.video.CameraActivity
import com.bvvr.icc.video.VideoRecorderController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Invisible trampoline for the 1x1 video widget.
 *
 * Android 14+ only allows a camera/microphone foreground service to be started while the app is
 * visible. A widget tap opens this transparent, no-animation screen; while it is on top the app is
 * in the foreground, so [VideoRecorderController.start] is allowed. It finishes as soon as the
 * service has entered the foreground (or after a short timeout), leaving the user on the Home screen.
 * When the camera or microphone permission is missing, the camera screen is opened instead so the
 * user can grant it (it then starts recording).
 */
class VideoWidgetActivity : ComponentActivity() {

    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handled = savedInstanceState?.getBoolean(KEY_HANDLED) ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_HANDLED, handled)
    }

    override fun onResume() {
        super.onResume()
        if (handled) {
            finishQuietly()
            return
        }
        handled = true
        val video = VideoRecorderController.state.value
        when {
            video.isActive -> {
                VideoRecorderController.stop(this)
                finishQuietly()
            }
            !granted(Manifest.permission.CAMERA) || !granted(Manifest.permission.RECORD_AUDIO) -> {
                startActivity(CameraActivity.intent(this, autoRecord = true))
                finishQuietly()
            }
            RecorderController.state.value.isActive -> {
                NotificationPrivacy.toast(applicationContext, NotifCategory.VIDEO, R.string.err_audio_active)
                finishQuietly()
            }
            else -> {
                try {
                    VideoRecorderController.start(this)
                } catch (e: Exception) {
                    NotificationPrivacy.toast(applicationContext, NotifCategory.VIDEO, R.string.err_video_start)
                    finishQuietly()
                    return
                }
                // Stay (invisibly) on top until the service is in the foreground, then get out of the way.
                lifecycleScope.launch {
                    withTimeoutOrNull(START_WAIT_MS) { VideoRecorderController.state.first { it.isActive } }
                    finishQuietly()
                }
            }
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun finishQuietly() {
        if (isFinishing) return
        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        const val ACTION_TOGGLE = "com.bvvr.icc.widget.action.VIDEO_TOGGLE"
        private const val KEY_HANDLED = "handled"
        private const val START_WAIT_MS = 2500L
    }
}
