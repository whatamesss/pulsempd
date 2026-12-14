package com.whatamesss.pulsempd.ui

import android.content.Context

private const val PREFS_NAME = "pulsempd_prefs"
private const val KEY_DARK_MODE = "dark_mode"

object AppearancePreferences {
    fun isDark(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_DARK_MODE, false)
    }

    fun setDark(context: Context, dark: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DARK_MODE, dark)
            .apply()
    }
}
