package com.whatamesss.pulsempd.audio

/**
 * A raw PCM output used instead of AudioTrack when a direct USB DAC is
 * available. Implementations are safe to call from the playback writer thread.
 */
interface DirectAudioSink {
    /** Accepts up to [length] bytes, returning the bytes accepted or a negative error. */
    fun write(data: ByteArray, offset: Int, length: Int): Int

    fun flush()

    fun close()

    /** Source-format bytes already accepted but not played by the device yet. */
    fun pendingSourceBytes(): Long = 0L
}

/**
 * Opens direct outputs for a stream. [version] changes whenever the attached
 * device or its permission state changes, letting a player retry USB after a
 * hotplug without repeatedly probing while nothing changed.
 */
interface DirectAudioOutput {
    val version: Long

    fun isAvailable(): Boolean

    fun open(sampleRate: Int, channels: Int, format: Int): DirectAudioSink?
}
