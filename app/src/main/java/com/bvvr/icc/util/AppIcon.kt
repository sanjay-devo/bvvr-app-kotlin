package com.bvvr.icc.util

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * 1.0.6 "Hide App Icon".
 *
 * The launcher entry is the activity-alias `.ui.LauncherAlias` (target MainActivity). Hiding disables
 * only that alias with [PackageManager.setComponentEnabledSetting] and [PackageManager.DONT_KILL_APP]:
 * MainActivity, services, alarms, widgets and all data are untouched, and BVVR stays openable from
 * Android Settings → Apps → BVVR (MainActivity has a CATEGORY_INFO entry). No extra permission.
 *
 * The component state itself is the source of truth (it survives app updates and restarts).
 */
object AppIcon {
    const val ALIAS_CLASS = "com.bvvr.icc.ui.LauncherAlias"

    private fun alias(context: Context) = ComponentName(context.packageName, ALIAS_CLASS)

    /** Pure mapping (unit tested): component state → hidden. DEFAULT means the manifest value (enabled). */
    fun isHiddenState(state: Int): Boolean =
        state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER

    /** Pure mapping (unit tested): hidden → component state to set. */
    fun stateFor(hidden: Boolean): Int =
        if (hidden) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun isHidden(context: Context): Boolean = try {
        isHiddenState(context.packageManager.getComponentEnabledSetting(alias(context)))
    } catch (_: Exception) {
        false
    }

    /** Returns true when the launcher icon now has the wanted state. */
    fun setHidden(context: Context, hidden: Boolean): Boolean = try {
        context.packageManager.setComponentEnabledSetting(alias(context), stateFor(hidden), PackageManager.DONT_KILL_APP)
        isHidden(context) == hidden
    } catch (_: Exception) {
        false
    }
}
