package com.whatamesss.pulsempd.mpd

import android.annotation.SuppressLint
import android.content.Context

private const val PREFS_NAME = "pulsempd_prefs"
private const val KEY_MAY_BE_ENABLED = "mpd_output_may_be_enabled"
private const val KEY_ENABLED_HOST = "mpd_output_enabled_host"
private const val KEY_ENABLED_PORT = "mpd_output_enabled_port"
private const val KEY_ENABLED_OUTPUT = "mpd_output_enabled_name"

/**
 * Remembers whether this app may have left the MPD output enabled, along with
 * the MPD endpoint/output that was enabled.
 *
 * The output is normally disabled on every stop path, including the shutdown
 * receiver. A hard kill, a crash, or a shutdown that arrives after the process
 * is gone can still leave it enabled. The flag is written durably so the next
 * service start can clean that up before the server starts listening again.
 * Remembering the endpoint lets cleanup still reach MPD after the user clears
 * the MPD field or sets its host to `null`.
 */
internal object MpdOutputState {
    fun mayBeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MAY_BE_ENABLED, false)

    // commit() because the process may be killed right after this returns.
    @SuppressLint("ApplySharedPref")
    fun markEnabled(context: Context, config: MpdPreferences.Config) {
        prefs(context).edit()
            .putBoolean(KEY_MAY_BE_ENABLED, true)
            .putString(KEY_ENABLED_HOST, config.host)
            .putInt(KEY_ENABLED_PORT, config.port)
            .putString(KEY_ENABLED_OUTPUT, config.outputName)
            .commit()
    }

    @SuppressLint("ApplySharedPref")
    fun markDisabled(context: Context) {
        prefs(context).edit().putBoolean(KEY_MAY_BE_ENABLED, false).commit()
    }

    /** Endpoint saved when the output was last enabled, if still configured. */
    fun lastEnabledConfig(context: Context): MpdPreferences.Config? {
        if (!mayBeEnabled(context)) return null
        val prefs = prefs(context)
        val host = prefs.getString(KEY_ENABLED_HOST, "").orEmpty().trim()
        val outputName = prefs.getString(KEY_ENABLED_OUTPUT, "").orEmpty().trim()
        val port = prefs.getInt(KEY_ENABLED_PORT, MpdPreferences.DEFAULT_PORT)
        return if (host.isBlank() || outputName.isBlank()) {
            null
        } else {
            MpdPreferences.Config(host, port, outputName)
                .takeIf { it.isConfigured }
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
