package com.whatamesss.pulsempd.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import com.whatamesss.pulsempd.proto.PASampleFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TAG = "AudioPlayer"

/** Small enough that a flush abandons stale audio quickly. */
private const val WRITE_CHUNK_BYTES = 4 * 1024

internal fun pcmBytesPerFrame(paFormat: Int, channels: Int): Int = when (paFormat) {
    PASampleFormat.FLOAT32LE, PASampleFormat.FLOAT32BE -> 4 * channels
    PASampleFormat.S32LE, PASampleFormat.S32BE -> 4 * channels
    PASampleFormat.S24_32LE, PASampleFormat.S24_32BE -> 4 * channels
    PASampleFormat.S24LE, PASampleFormat.S24BE -> 3 * channels
    else -> 2 * channels
}

@Suppress("TooManyFunctions")
class AudioPlayer(
    private val sampleRate: Int,
    private val channels: Int,
    private val paFormat: Int = PASampleFormat.S16LE,
    private val minBufferSizeProvider: (Int, Int, Int) -> Int = { rate, mask, encoding ->
        AudioTrack.getMinBufferSize(rate, mask, encoding)
    },
    private val trackFactory: (AudioAttributes, AudioFormat, Int, Int, Int) -> AudioTrack =
        { attrs, fmt, bufSize, mode, sessionId ->
            AudioTrack(attrs, fmt, bufSize, mode, sessionId)
        }
) {
    private var track: AudioTrack? = null
    private var playbackJob: Job? = null
    private var pcmQueue: PcmAudioQueue? = null

    @Volatile
    private var playbackPaused = false

    /** Set by stop(): the worker releases the track once its write/wait returns. */
    @Volatile
    private var releasePending = false

    /** Incremented by flush() so an in-flight write stops writing old audio. */
    @Volatile
    private var flushGeneration = 0L

    @Volatile
    private var writing = false

    @Volatile
    private var volume = 1f

    @Volatile
    private var muted = false

    fun start() {
        val channelMask = if (channels == 1)
            AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO

        val minBuf = minBufferSizeProvider(
            sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, sampleRate * 2 * channels / 5)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        val fmt = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(channelMask)
            .build()

        releasePending = false
        track = trackFactory(
            attrs,
            fmt,
            bufSize,
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE
        )

        playbackPaused = false
        track?.play()
        applyVolume()

        Log.i(TAG, "AudioTrack started: rate=$sampleRate ch=$channels paFormat=$paFormat bufSize=$bufSize")
    }

    /**
     * Starts a dedicated audio writer.
     * Network reception can now enqueue PCM without waiting for AudioTrack.
     */
    fun startBuffered(scope: CoroutineScope, bufferMillis: Int = 300) {
        stopWorker()
        if (track == null) start()

        val capacity = AudioBuffer.bytesForMillis(
            bufferMillis, sampleRate, pcmBytesPerFrame(paFormat, channels)
        )

        pcmQueue = PcmAudioQueue(capacity)

        playbackJob = scope.launch(Dispatchers.IO) {
            Log.i(TAG, "Buffered playback started: capacity=$capacity bytes")

            try {
                while (isActive) {
                    val pcm = awaitPcm() ?: continue
                    write(pcm)
                }
            } catch (e: InterruptedException) {
                // Expected during shutdown.
            } finally {
                Log.i(TAG, "Buffered playback worker stopped")
                if (releasePending) releaseTrack()
            }
        }
    }

    /** Non-blocking enqueue for the TCP receive loop. */
    fun enqueue(pcm: ByteArray): Boolean {
        return pcmQueue?.offer(pcm) ?: false
    }

    fun queuedBytes(): Int = pcmQueue?.queuedBytes() ?: 0

    fun droppedFrames(): Long = pcmQueue?.droppedFrames?.get() ?: 0L

    /** Drop buffered audio, including the data already handed to AudioTrack. */
    fun flush() {
        flushGeneration++
        pcmQueue?.clear()

        track?.let {
            try {
                val wasPlaying = it.playState == AudioTrack.PLAYSTATE_PLAYING
                it.pause()
                it.flush()
                if (wasPlaying && !playbackPaused) {
                    it.play()
                }
                Unit
            } catch (e: Exception) {
                Log.w(TAG, "flush track: ${e.message}")
            }
        }
    }

    /**
     * Wait until the queue has been consumed by the writer, or [timeoutMs]
     * elapses. Returns true when the queue is empty and no write is in flight.
     */
    fun awaitDrained(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while ((queuedBytes() > 0 || writing) && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
        return queuedBytes() == 0 && !writing
    }

    fun pause() {
        playbackPaused = true
        try {
            track?.pause()
        } catch (e: Exception) {
            Log.w(TAG, "pause: ${e.message}")
        }
    }

    fun resume() {
        playbackPaused = false
        try {
            track?.play()
        } catch (e: Exception) {
            Log.w(TAG, "resume: ${e.message}")
        }
    }

    fun setVolume(vol: Float) {
        if (!vol.isFinite()) return
        volume = vol.coerceIn(0f, 1f)
        applyVolume()
    }

    fun setMute(mute: Boolean) {
        muted = mute
        applyVolume()
    }

    private fun applyVolume() {
        track?.setVolume(if (muted) 0f else volume)
    }

    private suspend fun awaitPcm(): ByteArray? {
        val queue = if (playbackPaused) null else pcmQueue
        if (queue == null) {
            delay(10)
            return null
        }
        return runInterruptible { queue.take() }
    }

    private fun toS16(pcm: ByteArray): ByteArray = when (paFormat) {
        PASampleFormat.FLOAT32LE, PASampleFormat.FLOAT32BE -> {
            val bb = ByteBuffer.wrap(pcm).order(
                if (paFormat == PASampleFormat.FLOAT32LE)
                    ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
            )
            val out = ByteBuffer.allocate((pcm.size / 4) * 2)
                .order(ByteOrder.LITTLE_ENDIAN)

            while (bb.remaining() >= 4) {
                out.putShort(
                    (bb.float.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                )
            }
            out.array()
        }

        PASampleFormat.S32LE, PASampleFormat.S32BE -> {
            val bb = ByteBuffer.wrap(pcm).order(
                if (paFormat == PASampleFormat.S32LE)
                    ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
            )
            val out = ByteBuffer.allocate(pcm.size / 2)
                .order(ByteOrder.LITTLE_ENDIAN)

            while (bb.remaining() >= 4) {
                // S32 uses all 32 bits; keep the most significant 16.
                out.putShort((bb.int ushr 16).toShort())
            }
            out.array()
        }

        PASampleFormat.S24_32LE, PASampleFormat.S24_32BE -> {
            val bb = ByteBuffer.wrap(pcm).order(
                if (paFormat == PASampleFormat.S24_32LE)
                    ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
            )
            val out = ByteBuffer.allocate(pcm.size / 2)
                .order(ByteOrder.LITTLE_ENDIAN)

            while (bb.remaining() >= 4) {
                // PulseAudio's S24_32 formats store the 24-bit sample in the
                // *least* significant 24 bits (the top byte is sign
                // extension), so bits 8..23 are the ones we need.
                out.putShort((bb.int shr 8).toShort())
            }
            out.array()
        }

        PASampleFormat.S24LE, PASampleFormat.S24BE -> s24ToS16(pcm)

        PASampleFormat.S16BE -> {
            val out = pcm.copyOf()
            var i = 0
            while (i < out.size - 1) {
                val t = out[i]
                out[i] = out[i + 1]
                out[i + 1] = t
                i += 2
            }
            out
        }

        else -> pcm
    }

    /** Drop the low 8 bits of each 3-byte sample, keeping the top 16. */
    private fun s24ToS16(pcm: ByteArray): ByteArray {
        val out = ByteArray(pcm.size / 3 * 2)
        var i = 0
        var o = 0
        while (i + 2 < pcm.size) {
            val b0 = pcm[i].toInt() and 0xFF
            val b1 = pcm[i + 1].toInt() and 0xFF
            val b2 = pcm[i + 2].toInt() and 0xFF
            val hi = if (paFormat == PASampleFormat.S24LE)
                (b2 shl 8) or b1   // little-endian: MSB first at b2
            else
                (b0 shl 8) or b1   // big-endian: MSB first at b0
            out[o] = (hi and 0xFF).toByte()
            out[o + 1] = ((hi shr 8) and 0xFF).toByte()
            i += 3
            o += 2
        }
        return out
    }

    /** Blocking write, called only by the playback worker in buffered mode. */
    fun write(pcm: ByteArray) {
        val t = track ?: return
        if (playbackPaused || t.playState != AudioTrack.PLAYSTATE_PLAYING) return

        val generation = flushGeneration
        val s16 = toS16(pcm)
        writing = true

        try {
            writeChunks(t, s16, generation)
        } finally {
            writing = false
        }
    }

    /**
     * Write in small chunks so a flush (or stop) can abandon the remainder of
     * a large network frame within a few milliseconds.
     */
    private fun writeChunks(track: AudioTrack, pcm: ByteArray, generation: Long) {
        var offset = 0
        while (offset < pcm.size &&
            generation == flushGeneration &&
            !releasePending
        ) {
            val length = minOf(WRITE_CHUNK_BYTES, pcm.size - offset)
            val n = track.write(pcm, offset, length)
            if (n <= 0) {
                if (n < 0) Log.w(TAG, "AudioTrack write error $n")
                return
            }
            offset += n
        }
    }

    /**
     * Stop playback without blocking the caller.
     *
     * The protocol read thread calls this when a client deletes a stream or
     * creates a new one. Waiting for [AudioTrack.write] there held up command
     * processing for up to a second, so the track is released by the writer
     * job as soon as its current native call returns.
     */
    fun stop() {
        playbackPaused = true
        releasePending = true
        flushGeneration++
        pcmQueue?.clear()
        pcmQueue = null

        // Silence the output before the writer returns. A worker blocked
        // inside AudioTrack.write() would otherwise keep playing until its
        // buffer drains.
        track?.let {
            try {
                it.pause()
                it.flush()
            } catch (e: Exception) {
                Log.w(TAG, "stop track: ${e.message}")
            }
        }

        val job = playbackJob
        playbackJob = null
        if (job == null) {
            releaseTrack()
        } else {
            job.invokeOnCompletion { releaseTrack() }
            job.cancel()
            if (job.isCompleted) releaseTrack()
        }
        Log.i(TAG, "AudioTrack stopped")
    }

    private fun stopWorker() {
        val job = playbackJob ?: return
        playbackJob = null
        releasePending = true
        job.invokeOnCompletion { releaseTrack() }
        job.cancel()
    }

    @Synchronized
    private fun releaseTrack() {
        val t = track ?: return
        track = null
        try {
            t.stop()
            t.release()
        } catch (e: Exception) {
            Log.w(TAG, "release: ${e.message}")
        }
    }
}
