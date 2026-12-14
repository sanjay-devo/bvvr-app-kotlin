package com.bvvr.icc.autorec

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * 1.0.9 optional recovery path, used only when the user granted "Display over other apps"
 * (SYSTEM_ALERT_WINDOW) in Profile → Privacy, and only when the armed Auto record service is NOT
 * running on Android 11+ (killed by the system, after a reboot or an app update).
 *
 * SYSTEM_ALERT_WINDOW is one of Android's documented background-activity-start exemptions. While
 * the launch happens BVVR also shows a 1×1 px, fully transparent, non-touchable, non-focusable
 * overlay window (Android 15+ ties some SAW exemptions to a visible overlay window). The overlay is
 * removed again after [OVERLAY_MS]. The launched [AutoRecordActivity] is invisible; while it is up
 * BVVR is in the foreground, so it can arm the service / start a due recording legally — with no
 * notification at all.
 *
 * Nothing here bypasses a permission: without the grant [canUse] is false and BVVR falls back to the
 * (Privacy-gated) re-arm / Start notification exactly as in 1.0.8.
 */
object OverlayLauncher {
    private const val TAG = "BVVR-Auto"
    private const val LAUNCH_DELAY_MS = 250L
    private const val OVERLAY_MS = 3_000L
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun canUse(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    /** Shows the tiny overlay, then starts [intent] (an activity). Returns false if not possible. */
    fun launch(context: Context, intent: Intent): Boolean {
        if (!canUse(context)) return false
        val app = context.applicationContext
        main.post {
            val wm = app.getSystemService(WindowManager::class.java)
            var view: View? = null
            try {
                val v = View(app)
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
                }
                val lp = WindowManager.LayoutParams(
                    1, 1, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSPARENT,
                ).apply { gravity = Gravity.TOP or Gravity.START }
                wm.addView(v, lp)
                view = v
            } catch (e: Exception) {
                Log.w(TAG, "overlay window refused; launching without it", e)
            }
            main.postDelayed({
                try {
                    app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    Log.i(TAG, "background launch via overlay permission: ${intent.action}")
                } catch (e: Exception) {
                    Log.w(TAG, "background launch refused", e)
                }
                main.postDelayed({ view?.let { runCatching { wm.removeView(it) } } }, OVERLAY_MS)
            }, LAUNCH_DELAY_MS)
        }
        return true
    }

    /** Opens Android's "Display over other apps" page for BVVR. */
    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
