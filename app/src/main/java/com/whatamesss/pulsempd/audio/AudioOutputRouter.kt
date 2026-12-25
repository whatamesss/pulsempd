package com.whatamesss.pulsempd.audio

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log

internal interface AudioRouteStore {
    fun loadPreviousSink(): Int?
    fun savePreviousSink(sink: Int)
    fun clear()
}

// commit() is deliberate: the route must survive a TV SIGKILL immediately
// after the audio output is switched, so it cannot be written lazily.
@SuppressLint("ApplySharedPref")
internal class SharedPreferencesAudioRouteStore(context: Context) : AudioRouteStore {
    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadPreviousSink(): Int? =
        if (prefs.contains(KEY_PREVIOUS_SINK)) {
            prefs.getInt(KEY_PREVIOUS_SINK, 0)
        } else {
            null
        }

    override fun savePreviousSink(sink: Int) {
        prefs.edit().putInt(KEY_PREVIOUS_SINK, sink).commit()
    }

    override fun clear() {
        prefs.edit().remove(KEY_PREVIOUS_SINK).commit()
    }

    private companion object {
        const val PREFS_NAME = "audio_output_route"
        const val KEY_PREVIOUS_SINK = "previous_sink"
    }
}

/**
 * Routes Android/Kodi audio to SPDIF while direct USB owns the DAC, then
 * restores the output that was selected before. The previous selection is
 * persisted so a process killed by the TV is recovered on the next start.
 */
internal class AudioOutputRouter(
    private val output: SystemAudioOutput,
    private val store: AudioRouteStore,
) {
    @Synchronized
    fun update(directUsbActive: Boolean) {
        if (!output.isSupported) return
        if (directUsbActive) {
            routeToSpdif()
        } else {
            restoreIfOwned()
            switchAwayFromMissingUsb()
        }
    }

    @Synchronized
    fun restore() = update(directUsbActive = false)

    private fun routeToSpdif() {
        if (store.loadPreviousSink() == null) {
            val previous = output.currentSink()
            if (previous != null &&
                previous != HS_DEVICE_OUT_SPDIF &&
                output.isAvailable(HS_DEVICE_OUT_SPDIF)
            ) {
                // Commit before switching so a process death after the switch
                // still knows which output to restore.
                store.savePreviousSink(previous)
                if (output.setSink(HS_DEVICE_OUT_SPDIF)) {
                    Log.i(TAG, "Routed Android audio to SPDIF")
                } else {
                    store.clear()
                    Log.w(TAG, "Could not route Android audio to SPDIF")
                }
            }
        }
    }

    private fun restoreIfOwned() {
        val previous = store.loadPreviousSink() ?: return
        val current = output.currentSink()
        when {
            current == null -> Unit
            current != HS_DEVICE_OUT_SPDIF -> {
                // Something else (the user or firmware) changed the route
                // while we owned it; do not override that change.
                store.clear()
            }
            !output.isAvailable(previous) -> {
                // The old sink (for example a detached DAC) is gone; leave
                // the working SPDIF route instead of forcing a dead device.
                store.clear()
            }
            !output.setSink(previous) -> {
                Log.w(TAG, "Could not restore the previous Android audio output")
            }
            else -> {
                store.clear()
                Log.i(TAG, "Restored the previous Android audio output")
            }
        }
    }

    /**
     * If USB is still selected after its DAC powers off or detaches, switch
     * Android audio to SPDIF instead of leaving an unavailable sink selected.
     */
    private fun switchAwayFromMissingUsb() {
        val current = output.currentSink()
        if (current == HS_DEVICE_OUT_USB &&
            !output.isAvailable(current) &&
            output.isAvailable(HS_DEVICE_OUT_SPDIF)
        ) {
            if (output.setSink(HS_DEVICE_OUT_SPDIF)) {
                Log.i(TAG, "USB DAC disappeared; switched Android audio to SPDIF")
            } else {
                Log.w(TAG, "Could not switch Android audio to SPDIF after USB DAC disappeared")
            }
        }
    }

    private companion object {
        const val TAG = "AudioOutputRouter"
    }
}
