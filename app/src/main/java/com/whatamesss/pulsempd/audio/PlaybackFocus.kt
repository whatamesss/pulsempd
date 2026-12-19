package com.whatamesss.pulsempd.audio

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Whether local playback is allowed to produce sound.
 *
 * MPD is the playback source even while another TV app takes audio focus.
 * Losing focus therefore silences the local AudioTrack and makes the writer
 * discard incoming PCM instead of stalling PulseAudio credits, so MPD keeps
 * running and playback resumes when focus returns.
 */
class PlaybackFocus {
    private val enabled = AtomicBoolean(true)
    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

    fun isEnabled(): Boolean = enabled.get()

    fun setEnabled(value: Boolean) {
        if (enabled.getAndSet(value) == value) return
        listeners.forEach { listener ->
            runCatching { listener(value) }
        }
    }

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
        runCatching { listener(enabled.get()) }
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    internal fun resetForTests() {
        enabled.set(true)
        listeners.clear()
    }

    companion object {
        val global = PlaybackFocus()
    }
}
