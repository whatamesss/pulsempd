package com.whatamesss.pulsempd.audio

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log

private const val TAG = "HttpStreamPlayer"

/**
 * Player interface kept small so service lifecycle tests can supply a fake
 * without touching Android's real HTTP stack.
 */
interface HttpStreamPlayer {
    fun play(
        url: String,
        onStarted: () -> Unit,
        onError: (String) -> Unit,
    )

    fun pause()

    fun resume()

    fun stopAndRelease()
}

/**
 * Uses Android's framework MediaPlayer and the device's built-in decoders.
 * No decoder or tag-reading library is bundled; MPD remains the source of
 * metadata and transport state.
 */
class MediaHttpStreamPlayer : HttpStreamPlayer {
    private var player: MediaPlayer? = null

    override fun play(
        url: String,
        onStarted: () -> Unit,
        onError: (String) -> Unit,
    ) {
        stopAndRelease()
        val mp = MediaPlayer()
        player = mp
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        )
        mp.setOnPreparedListener { prepared ->
            if (player !== prepared) return@setOnPreparedListener
            val failure = runCatching {
                prepared.start()
                onStarted()
            }.exceptionOrNull()
            if (failure != null) {
                onError(failure.message ?: "Could not start HTTP stream")
            }
        }
        mp.setOnErrorListener { failed, what, extra ->
            if (player === failed) {
                onError("HTTP player error $what/$extra")
            }
            true
        }
        mp.setOnCompletionListener { completed ->
            if (player === completed) {
                onError("HTTP stream ended")
            }
        }
        val failure = runCatching {
            mp.setDataSource(url)
            mp.prepareAsync()
        }.exceptionOrNull()
        if (failure != null) {
            Log.w(TAG, "Could not open $url", failure)
            stopAndRelease()
            onError(failure.message ?: "Could not open HTTP stream")
        }
    }

    override fun pause() {
        runCatching { player?.pause() }
    }

    override fun resume() {
        runCatching { player?.start() }
    }

    override fun stopAndRelease() {
        val mp = player ?: return
        player = null
        runCatching { mp.reset() }
        runCatching { mp.release() }
    }
}
