package com.bvvr.icc.autorec

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.schedule.ScheduleStore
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
        // 1.0.9: launched from the background (overlay-permission recovery): may come up over the lock
        // screen so the start is not lost while the phone is locked. The screen is fully transparent,
        // shows nothing and finishes within a second; the keyguard stays in place.
        if (intent.getBooleanExtra(EXTRA_BG, false) && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        }
        // Opened for a scheduled start — arm the next occurrence right away, even if this screen
        // never becomes visible (e.g. the phone is locked).
        if (savedInstanceState == null && intent.getLongExtra(EXTRA_AT, 0L) != 0L) ScheduleManager.reschedule(this)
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
        val scheduledAt = intent.getLongExtra(EXTRA_AT, 0L)
        if (kind != null && scheduledAt != 0L) {
            // 1.0.8 scheduled start without an armed service: BVVR is visible right now, so the
            // recording service is started only now, when recording really begins. A late resume
            // (screen was locked until much later) does not start a stale recording.
            if (!ScheduleStore.load(this, kind).startEnabled) {
                Log.i(TAG, "scheduled start $kind: schedule disabled meanwhile")
            } else if (AutoRecPolicy.scheduledStartStillDue(scheduledAt, System.currentTimeMillis())) {
                AutoRecord.autoStart(this, kind, AutoTrigger.SCHEDULE)
            } else {
                Log.w(TAG, "scheduled start $kind skipped: screen came up ${(System.currentTimeMillis() - scheduledAt) / 1000}s late")
            }
        } else if (kind != null && intent.getBooleanExtra(EXTRA_START, false)) start(kind)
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
        private const val EXTRA_AT = "scheduled_at"
        private const val EXTRA_BG = "from_background"
        private const val TAG = "BVVR-Auto"

        /**
         * A scheduled auto start opened from the background (1.0.9: overlay-permission recovery when the
         * armed service is missing). The action is unchanged from 1.0.8 so its leftover alarm-clock
         * PendingIntent can still be found and cancelled.
         */
        fun scheduledIntent(context: Context, kind: ScheduleKind, at: Long): Intent =
            Intent(context, AutoRecordActivity::class.java)
                .setAction("com.bvvr.icc.autorec.SCHEDULED." + kind.name)
                .putExtra(EXTRA_KIND, kind.name)
                .putExtra(EXTRA_AT, at)
                .putExtra(EXTRA_BG, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)

        /** 1.0.9: re-arm only, opened from the background (overlay-permission recovery). */
        fun backgroundIntent(context: Context): Intent =
            intent(context, null, start = false).setAction("com.bvvr.icc.autorec.REARM_BG").putExtra(EXTRA_BG, true)

        fun intent(context: Context, kind: ScheduleKind?, start: Boolean): Intent =
            Intent(context, AutoRecordActivity::class.java)
                .setAction("com.bvvr.icc.autorec.OPEN." + (kind?.name ?: "ALL") + (if (start) ".START" else ""))
                .putExtra(EXTRA_KIND, kind?.name)
                .putExtra(EXTRA_START, start)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
}
