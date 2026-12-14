package com.whatamesss.pulsempd.mpd

import android.annotation.SuppressLint
import android.content.Context

private const val PREFS_NAME = "pulsempd_prefs"
private const val KEY_MAY_BE_ENABLED = "mpd_output_may_be_enabled"

/**
 * Remembers whether this app may have left the MPD output enabled.
 *
 * The output is normally disabled on every stop path, including the shutdown
 * receiver. A hard kill, a crash, or a shutdown that arrives after the process
 * is gone can still leave it enabled. The flag is written durably so the next
 * service start can clean that up before the server starts listening again.
 */
internal object MpdOutputState {
    fun mayBeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MAY_BE_ENABLED, false)

    // commit() because the process may be killed right after this returns.
    @SuppressLint("ApplySharedPref")
    fun markEnabled(context: Context) {
        prefs(context).edit().putBoolean(KEY_MAY_BE_ENABLED, true).commit()
    }

    @SuppressLint("ApplySharedPref")
    fun markDisabled(context: Context) {
        prefs(context).edit().putBoolean(KEY_MAY_BE_ENABLED, false).commit()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
