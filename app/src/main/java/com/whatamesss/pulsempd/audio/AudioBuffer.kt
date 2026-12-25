package com.whatamesss.pulsempd.audio

/**
 * Playback buffer sizing shared by the UI, the PA protocol handler, and
 * [AudioPlayer].
 */
object AudioBuffer {
    const val MIN_MILLIS = 0
    const val MAX_MILLIS = 3_000
    const val DEFAULT_MILLIS = 2_000

    fun clampMillis(millis: Int): Int = millis.coerceIn(MIN_MILLIS, MAX_MILLIS)

    /** Bytes needed to hold [millis] of PCM, never less than one sample frame. */
    fun bytesForMillis(millis: Int, sampleRate: Int, bytesPerFrame: Int): Int {
        val ms = millis.coerceAtLeast(0)
        val bytes = sampleRate.toLong() * bytesPerFrame * ms / 1000
        return bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            .coerceAtLeast(bytesPerFrame)
    }
}
