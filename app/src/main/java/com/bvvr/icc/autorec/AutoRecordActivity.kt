package com.bvvr.icc.autorec

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.ui.MainActivity
import com.bvvr.icc.video.CameraActivity
import com.bvvr.icc.video.VideoRecorderController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Invisible screen opened from an Auto record notification (re-arm / Start). While it is on top BVVR
 * is visible, so the armed service can be (re)started with microphone/camera access and a recording
 * can be started — the only reliable way after a reboot, app update or the service being killed.
 */
class AutoRecordActivity : ComponentActivity() {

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
        if (handled) { finishQuietly(); return }
        handled = true
        AutoRecord.syncAll(this, fromForeground = true)
        val kind = intent.getStringExtra(EXTRA_KIND)?.let { k -> ScheduleKind.entries.firstOrNull { it.name == k } }
        if (kind != null && intent.getBooleanExtra(EXTRA_START, false)) start(kind)
        // Stay on top briefly so the services enter the foreground while BVVR is visible.
        lifecycleScope.launch {
            delay(600)
            finishQuietly()
        }
    }

    private fun start(kind: ScheduleKind) {
        ScheduleManager.cancelStartNotification(this, kind)
        when (kind) {
            ScheduleKind.AUDIO -> if (ScheduleManager.hasMic(this)) RecorderController.start(this)
            else startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ScheduleKind.VIDEO -> if (ScheduleManager.hasCamera(this) && ScheduleManager.hasMic(this)) VideoRecorderController.start(this)
            else startActivity(CameraActivity.intent(this, autoRecord = true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    @Suppress("DEPRECATION")
    private fun finishQuietly() {
        if (isFinishing) return
        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_START = "start"
        private const val KEY_HANDLED = "handled"

        fun intent(context: Context, kind: ScheduleKind?, start: Boolean): Intent =
            Intent(context, AutoRecordActivity::class.java)
                .setAction("com.bvvr.icc.autorec.OPEN." + (kind?.name ?: "ALL") + (if (start) ".START" else ""))
                .putExtra(EXTRA_KIND, kind?.name)
                .putExtra(EXTRA_START, start)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
}
