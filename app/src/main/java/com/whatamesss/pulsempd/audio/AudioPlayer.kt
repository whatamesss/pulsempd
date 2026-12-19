package com.whatamesss.pulsempd.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.CancellationException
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

/** How long to wait before retrying when the AudioTrack buffer is full. */
private const val WRITE_RETRY_MS = 5L

/** Returned by a skipped chunk; real AudioTrack write errors are small negatives. */
private const val WRITE_SKIPPED = Int.MIN_VALUE
private const val WRITE_ERROR = Int.MIN_VALUE + 1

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
        },
    private val focus: PlaybackFocus = PlaybackFocus.global,
) {
    private var track: AudioTrack? = null
    private var playbackJob: Job? = null
    @Volatile
    private var pcmQueue: PcmAudioQueue? = null

    /**
     * Guards short AudioTrack state changes. Native writes are non-blocking and
     * never hold this lock while waiting for buffer space, so a stalled output
     * cannot block flush/stop on the protocol read thread.
     */
    private val trackLock = Any()

    @Volatile
    private var playbackPaused = false

    /** Set by stop(): the worker releases the track once its current step returns. */
    @Volatile
    private var releasePending = false

    /** Incremented by flush() so an in-flight write stops writing old audio. */
    @Volatile
    private var flushGeneration = 0L

    /** Rebuild the output after focus loss rather than reusing a possibly muted track. */
    @Volatile
    private var focusResetPending = false

    @Volatile
    private var writing = false

    @Volatile
    private var volume = 1f

    @Volatile
    private var muted = false

    private val focusListener: (Boolean) -> Unit = { enabled -> onFocusChanged(enabled) }

    private class ChunkWrite(val bytes: Int, val track: AudioTrack?)

    fun start() {
        synchronized(trackLock) {
            releasePending = false
            playbackPaused = false
            focusResetPending = false
            createAndStartTrackLocked()
        }
    }

    /**
     * Starts a dedicated audio writer.
     * Network reception can now enqueue PCM without waiting for AudioTrack.
     */
    fun startBuffered(scope: CoroutineScope, bufferMillis: Int = 300) {
        stopWorker()
        synchronized(trackLock) {
            releasePending = false
            playbackPaused = false
            focusResetPending = false
        }
        focus.removeListener(focusListener)
        focus.addListener(focusListener)

        val capacity = AudioBuffer.bytesForMillis(
            bufferMillis, sampleRate, pcmBytesPerFrame(paFormat, channels)
        )
        pcmQueue = PcmAudioQueue(capacity)
        synchronized(trackLock) {
            if (track == null) createAndStartTrackLocked()
        }

        playbackJob = scope.launch(Dispatchers.IO) {
            try {
                runWriter()
            } catch (e: CancellationException) {
                throw e
            } catch (e: InterruptedException) {
                // Expected during shutdown.
            } catch (e: Exception) {
                Log.w(TAG, "Playback writer stopped: ${e.message}")
            } finally {
                val toRelease = synchronized(trackLock) {
                    if (!releasePending) {
                        null
                    } else {
                        val current = track
                        track = null
                        current
                    }
                }
                if (toRelease != null) stopAndReleaseLocked(toRelease)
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

        synchronized(trackLock) {
            track?.let {
                try {
                    val wasPlaying = it.playState == AudioTrack.PLAYSTATE_PLAYING
                    it.pause()
                    it.flush()
                    if (wasPlaying && canResumeLocked()) it.play()
                    Unit
                } catch (e: Exception) {
                    Log.w(TAG, "flush track: ${e.message}")
                }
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
        synchronized(trackLock) {
            playbackPaused = true
            try {
                track?.pause()
            } catch (e: Exception) {
                Log.w(TAG, "pause: ${e.message}")
            }
        }
    }

    fun resume() {
        synchronized(trackLock) {
            playbackPaused = false
            if (releasePending || focusResetPending || !focus.isEnabled()) return
            try {
                track?.play()
            } catch (e: Exception) {
                Log.w(TAG, "resume: ${e.message}")
            }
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
        synchronized(trackLock) {
            try {
                track?.setVolume(if (muted) 0f else volume)
            } catch (e: Exception) {
                Log.w(TAG, "volume: ${e.message}")
            }
        }
    }

    private fun onFocusChanged(enabled: Boolean) {
        synchronized(trackLock) {
            if (releasePending) return
            if (!enabled) {
                focusResetPending = true
                track?.let {
                    try {
                        it.pause()
                        it.flush()
                    } catch (e: Exception) {
                        Log.w(TAG, "focus pause: ${e.message}")
                    }
                }
            }
        }
    }

    private fun ensureTrackReady() {
        if (releasePending || playbackPaused || !focus.isEnabled()) return
        synchronized(trackLock) {
            if (releasePending || playbackPaused || !focus.isEnabled()) return
            val existing = track
            if (focusResetPending || existing == null) {
                focusResetPending = false
                track = null
                if (existing != null) stopAndReleaseLocked(existing)
                createAndStartTrackLocked()
            } else if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
                try {
                    existing.play()
                } catch (e: Exception) {
                    Log.w(TAG, "resume track: ${e.message}")
                    track = null
                    stopAndReleaseLocked(existing)
                    createAndStartTrackLocked()
                }
            }
        }
    }

    private fun createAndStartTrackLocked() {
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

        try {
            val t = trackFactory(
                attrs,
                fmt,
                bufSize,
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            track = t
            try {
                t.setVolume(if (muted) 0f else volume)
            } catch (e: Exception) {
                Log.w(TAG, "initial volume: ${e.message}")
            }
            if (!playbackPaused && focus.isEnabled()) {
                try {
                    t.play()
                } catch (e: Exception) {
                    Log.w(TAG, "play: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "create track: ${e.message}")
        }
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

    private fun outputAllowed(): Boolean =
        focus.isEnabled() && !releasePending

    private fun canResumeLocked(): Boolean =
        outputAllowed() && !playbackPaused && !focusResetPending

    private fun writeAllowed(generation: Long): Boolean =
        generation == flushGeneration && outputAllowed() && !playbackPaused

    private fun CoroutineScope.shouldDiscard(): Boolean =
        isActive && !releasePending && !focus.isEnabled()

    /** Write one PCM frame, called by the playback worker. */
    fun write(pcm: ByteArray) {
        val generation = flushGeneration
        val s16 = toS16(pcm)
        writing = true

        try {
            var offset = 0
            while (offset < s16.size && writeAllowed(generation)) {
                val length = minOf(WRITE_CHUNK_BYTES, s16.size - offset)
                val result = writeChunk(s16, offset, length, generation)
                val n = result.bytes
                if (n == WRITE_SKIPPED) return
                if (n == 0) {
                    Thread.sleep(WRITE_RETRY_MS)
                    continue
                }
                if (n < 0) {
                    Log.w(TAG, "AudioTrack write error $n")
                    discardTrack(result.track)
                    return
                }
                offset += n
            }
        } finally {
            writing = false
        }
    }

    /**
     * Non-blocking chunk write. Holding [trackLock] only for this immediate
     * call keeps stop/flush/recreate responsive even when the audio buffer is
     * full or the TV has handed the audio stack to another app.
     */
    private fun writeChunk(
        pcm: ByteArray,
        offset: Int,
        length: Int,
        generation: Long
    ): ChunkWrite = synchronized(trackLock) {
        if (!writeAllowed(generation)) {
            return@synchronized ChunkWrite(WRITE_SKIPPED, null)
        }
        val t = track
        if (t == null || t.playState != AudioTrack.PLAYSTATE_PLAYING) {
            return@synchronized ChunkWrite(WRITE_SKIPPED, null)
        }
        try {
            ChunkWrite(
                t.write(pcm, offset, length, AudioTrack.WRITE_NON_BLOCKING),
                t
            )
        } catch (e: Exception) {
            Log.w(TAG, "write: ${e.message}")
            ChunkWrite(WRITE_ERROR, t)
        }
    }

    private suspend fun CoroutineScope.runWriter() {
        val queue = pcmQueue ?: return
        while (isActive && !releasePending) {
            when {
                playbackPaused -> delay(WRITE_RETRY_MS)
                !focus.isEnabled() -> {
                    // Audio focus belongs to another app. Keep consuming PCM
                    // at real-time pace so MPD keeps its PulseAudio credits
                    // flowing and does not race ahead silently; playback
                    // resumes from the current position when focus returns.
                    discardOne(queue)
                }
                else -> {
                    ensureTrackReady()
                    val pcm = runInterruptible { queue.take() }
                    if (!playbackPaused && focus.isEnabled() && !releasePending) {
                        write(pcm)
                    }
                }
            }
        }
    }

    private suspend fun CoroutineScope.discardOne(queue: PcmAudioQueue) {
        val pcm = queue.poll()
        if (pcm == null) {
            delay(WRITE_RETRY_MS)
            return
        }
        val bytesPerFrame = pcmBytesPerFrame(paFormat, channels)
        val frames = maxOf(1, pcm.size / bytesPerFrame)
        var remainingNanos = frames.toLong() * 1_000_000_000L / sampleRate
        while (remainingNanos > 0 && shouldDiscard()) {
            val waitMs = (remainingNanos / 1_000_000L).coerceIn(1L, 20L)
            val started = System.nanoTime()
            delay(waitMs)
            remainingNanos -= System.nanoTime() - started
        }
    }

    /**
     * Stop playback without blocking the caller.
     *
     * The protocol read thread calls this when a client deletes a stream or
     * creates a new one. The track is released by the writer job as soon as
     * its current non-blocking step returns.
     */
    fun stop() {
        focus.removeListener(focusListener)
        val job: Job?
        val expectedTrack: AudioTrack?
        synchronized(trackLock) {
            playbackPaused = true
            releasePending = true
            flushGeneration++
            pcmQueue?.clear()
            pcmQueue = null

            // Silence the output immediately.
            track?.let {
                try {
                    it.pause()
                    it.flush()
                } catch (e: Exception) {
                    Log.w(TAG, "stop track: ${e.message}")
                }
            }
            expectedTrack = track
            job = playbackJob
            playbackJob = null
        }
        if (job == null) {
            releaseTrack(expectedTrack)
        } else {
            job.invokeOnCompletion { releaseTrack(expectedTrack) }
            job.cancel()
            if (job.isCompleted) releaseTrack(expectedTrack)
        }
    }

    private fun stopWorker() {
        val job = playbackJob ?: return
        playbackJob = null
        releasePending = true
        flushGeneration++
        val expectedTrack = synchronized(trackLock) { track }
        job.invokeOnCompletion { releaseTrack(expectedTrack) }
        job.cancel()
    }

    private fun discardTrack(expected: AudioTrack?) {
        if (expected == null) return
        synchronized(trackLock) {
            if (track !== expected) return
            track = null
            stopAndReleaseLocked(expected)
        }
    }

    private fun stopAndReleaseLocked(t: AudioTrack) {
        try {
            t.stop()
            t.release()
        } catch (e: Exception) {
            Log.w(TAG, "release: ${e.message}")
        }
    }

    private fun releaseTrack(expected: AudioTrack? = null) {
        synchronized(trackLock) {
            val t = track ?: return
            if (expected != null && t !== expected) return
            track = null
            stopAndReleaseLocked(t)
        }
    }
}
