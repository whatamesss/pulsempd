package com.whatamesss.pulsempd.mpd

import android.annotation.SuppressLint
import android.content.Context
import java.util.concurrent.atomic.AtomicLong

private const val PREFS_NAME = "pulsempd_prefs"
private const val KEY_MPD_OUTPUT_ENABLED = "mpd_output_enabled"

/**
 * User-facing switch for automatically enabling the configured MPD output.
 *
 * Turning it off leaves the MPD server/output settings and transport controls
 * intact, while disabling any MPD output that may still be feeding the tunnel.
 */
object MpdOutputPreferences {
    private val revisionCounter = AtomicLong(0L)

    /** Changes whenever the switch is written, including remote updates. */
    fun revision(): Long = revisionCounter.get()

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MPD_OUTPUT_ENABLED, true)

    // commit() so the service sees the new value immediately.
    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        writeLocked(context, enabled)
    }

    /**
     * Enables the output only if the switch has not been written since
     * [expectedRevision] was read. Used by background external-enable sync so
     * a stale query cannot undo a local toggle or a remote disable.
     */
    @Synchronized
    fun setEnabledIfUnchanged(context: Context, expectedRevision: Long, enabled: Boolean): Boolean {
        if (revisionCounter.get() != expectedRevision) return false
        writeLocked(context, enabled)
        return true
    }

    @SuppressLint("ApplySharedPref")
    private fun writeLocked(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MPD_OUTPUT_ENABLED, enabled)
            .commit()
        revisionCounter.incrementAndGet()
    }

    /**
     * A clean app start or device boot begins a new session with MPD output
     * enabled, even if it was turned off in the previous session.
     */
    fun resetForNewSession(context: Context) = setEnabled(context, true)
}
