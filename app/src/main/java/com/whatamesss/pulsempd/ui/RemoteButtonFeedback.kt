package com.whatamesss.pulsempd.ui

import android.view.View
import com.whatamesss.pulsempd.mpd.MpdPlayback

/**
 * Mirrors remote transport presses on the matching on-screen buttons so a
 * click is visible even though the key event was consumed by the activity
 * before any focused view saw it.
 */
internal class RemoteButtonFeedback(
    private val playback: View,
    private val previous: View,
    private val next: View,
) {
    private val releaseCallbacks = mutableMapOf<MpdPlayback.Command, Runnable>()

    fun show(command: MpdPlayback.Command, holdMs: Long) {
        val button = buttonFor(command) ?: return
        releaseCallbacks.remove(command)?.let { button.removeCallbacks(it) }
        button.isPressed = true
        val release = Runnable {
            releaseCallbacks.remove(command)
            button.isPressed = false
        }
        releaseCallbacks[command] = release
        button.postDelayed(release, holdMs)
    }

    fun release(command: MpdPlayback.Command) {
        val button = buttonFor(command) ?: return
        releaseCallbacks.remove(command)?.let { button.removeCallbacks(it) }
        button.isPressed = false
    }

    fun clear() {
        releaseCallbacks.keys.toList().forEach(::release)
    }

    private fun buttonFor(command: MpdPlayback.Command): View? = when (command) {
        MpdPlayback.Command.NEXT -> next
        MpdPlayback.Command.PREVIOUS -> previous
        MpdPlayback.Command.PLAY,
        MpdPlayback.Command.PAUSE,
        MpdPlayback.Command.TOGGLE,
        MpdPlayback.Command.STOP -> playback
    }
}
