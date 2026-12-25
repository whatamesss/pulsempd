package com.whatamesss.pulsempd.service

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import com.whatamesss.pulsempd.proto.PAConst

private const val PREFS_NAME = "pulsempd_prefs"
private const val KEY_SHOULD_RUN = "server_should_run"
private const val KEY_PORT = "server_port"
private const val KEY_BOOT_COUNT = "server_boot_count"

/**
 * Remembers whether the server is supposed to be running.
 *
 * A foreground service can still be killed by the system (or by a TV's energy
 * saver). When that happens Android restarts a sticky service with a null
 * intent, and the service uses this flag to decide whether it should resume
 * listening or stay stopped.
 */
internal object ServerRunState {
    fun isWanted(context: Context): Boolean {
        val prefs = prefs(context)
        return prefs.getBoolean(KEY_SHOULD_RUN, false) &&
            prefs.getInt(KEY_BOOT_COUNT, Int.MIN_VALUE) == currentBootCount(context)
    }

    fun port(context: Context): Int =
        prefs(context).getInt(KEY_PORT, PAConst.DEFAULT_PORT)

    // commit() rather than apply(): a reboot right after Start must keep the
    // flag, otherwise the sticky restart and boot start both stay stopped.
    @SuppressLint("ApplySharedPref")
    fun markStarted(context: Context, port: Int) {
        prefs(context).edit()
            .putBoolean(KEY_SHOULD_RUN, true)
            .putInt(KEY_PORT, port)
            .putInt(KEY_BOOT_COUNT, currentBootCount(context))
            .commit()
    }

    @SuppressLint("ApplySharedPref")
    fun markStopped(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_SHOULD_RUN, false)
            .remove(KEY_BOOT_COUNT)
            .commit()
    }

    private fun currentBootCount(context: Context): Int =
        runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.BOOT_COUNT,
                Int.MIN_VALUE
            )
        }.getOrDefault(Int.MIN_VALUE)

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
