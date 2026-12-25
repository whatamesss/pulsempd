package com.whatamesss.pulsempd.audio

import android.content.Context
import android.media.AudioManager
import android.util.Log

/**
 * Silences Android/Kodi UI and media streams while PulseMPD is actively
 * playing through the direct USB path. Direct USB bypasses AudioFlinger, so
 * muting the Android streams does not affect our own music while preventing
 * Kodi navigation sounds and TV key clicks from interfering.
 *
 * When PulseMPD falls back to AudioTrack it shares STREAM_MUSIC with Kodi, so
 * only the non-media system/notification streams are muted.
 */
internal class AudioStreamSilencer(
    context: Context,
    private val audioManager: AudioManager? =
        context.getSystemService(AudioManager::class.java),
) {
    private val mutedByUs = mutableSetOf<Int>()

    @Synchronized
    fun update(active: Boolean, directUsb: Boolean) {
        val manager = audioManager ?: return
        val desired = when {
            !active -> emptySet()
            directUsb -> DIRECT_USB_STREAMS
            else -> FALLBACK_STREAMS
        }
        for (stream in MANAGED_STREAMS) {
            val shouldMute = stream in desired
            val isMutedByUs = stream in mutedByUs
            if (shouldMute && !isMutedByUs) {
                val alreadyMuted = runCatching { manager.isStreamMute(stream) }
                    .getOrDefault(false)
                if (!alreadyMuted) {
                    runCatching {
                        manager.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                    }.onSuccess {
                        mutedByUs += stream
                    }.onFailure {
                        Log.w(TAG, "Could not mute audio stream $stream", it)
                    }
                }
            } else if (!shouldMute && isMutedByUs) {
                runCatching {
                    manager.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                }.onFailure {
                    Log.w(TAG, "Could not unmute audio stream $stream", it)
                }
                mutedByUs -= stream
            }
        }
    }

    @Synchronized
    fun release() = update(active = false, directUsb = false)

    private companion object {
        const val TAG = "AudioSilencer"

        val DIRECT_USB_STREAMS = setOf(
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_SYSTEM,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_NOTIFICATION,
        )
        val FALLBACK_STREAMS = setOf(
            AudioManager.STREAM_SYSTEM,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_NOTIFICATION,
        )
        val MANAGED_STREAMS = DIRECT_USB_STREAMS
    }
}
