package com.whatamesss.pulsempd.mpd

import android.annotation.SuppressLint
import android.content.Context

private const val PREFS_NAME = "pulsempd_prefs"
private const val KEY_MPD_OUTPUT_ENABLED = "mpd_output_enabled"

/**
 * User-facing switch for automatically enabling the configured MPD output.
 *
 * Turning it off leaves the MPD server/output settings and transport controls
 * intact, while disabling any MPD output that may still be feeding the tunnel.
 */
object MpdOutputPreferences {
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MPD_OUTPUT_ENABLED, true)

    // commit() so the service sees the new value immediately.
    @SuppressLint("ApplySharedPref")
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MPD_OUTPUT_ENABLED, enabled)
            .commit()
    }

    /**
     * A clean app start or device boot begins a new session with MPD output
     * enabled, even if it was turned off in the previous session.
     */
    fun resetForNewSession(context: Context) = setEnabled(context, true)
}
