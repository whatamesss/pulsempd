package com.whatamesss.pulsempd.ui

import android.annotation.SuppressLint
import android.content.Context

private const val PREFS_NAME = "pulsempd_prefs"
private const val KEY_START_AT_BOOT = "start_at_boot"

/** Whether the server should be started automatically after a device reboot. */
object StartupPreferences {
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_START_AT_BOOT, false)

    // commit() so the checkbox survives a reboot issued right after tapping it.
    @SuppressLint("ApplySharedPref")
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_START_AT_BOOT, enabled)
            .commit()
    }
}
