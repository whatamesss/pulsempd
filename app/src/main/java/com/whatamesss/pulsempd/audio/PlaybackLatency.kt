package com.whatamesss.pulsempd.audio

/**
 * One atomic snapshot of playback timing reported to PulseAudio clients.
 *
 * [writeIndex] counts accepted source bytes, while [readIndex] counts source
 * bytes removed from the stream queue. Pending bytes still in that queue are
 * `writeIndex - readIndex`; [sinkUsec] is the duration of source PCM already
 * taken from the queue that has not reached the playback head yet.
 */
data class PlaybackLatency(
    val writeIndex: Long,
    val readIndex: Long,
    val sinkUsec: Long,
    val playing: Boolean,
    val underrunFor: Long,
    val playingFor: Long,
)
