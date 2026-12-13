package com.bvvr.icc.util

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit

/** Manual Light/Dark theme. Default Light; no automatic system-theme following. */
object AppTheme {
    private const val PREFS = "bvvr_settings"
    private const val KEY_DARK = "dark_theme"

    fun isDark(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DARK, false)

    /** Applies the saved theme (call once at app start). */
    fun apply(context: Context) = setMode(isDark(context))

    /** Saves and applies immediately; open screens are recreated with the new theme. */
    fun set(context: Context, dark: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_DARK, dark) }
        setMode(dark)
    }

    private fun setMode(dark: Boolean) {
        val mode = if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode)
    }
}
