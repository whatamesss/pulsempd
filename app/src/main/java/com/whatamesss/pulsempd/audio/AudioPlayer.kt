package com.whatamesss.pulsempd.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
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

/**
 * Converts elapsed stream time into source PCM bytes.
 *
 * PulseAudio's `playing_for` and `underrun_for` protocol fields are byte
 * counts in the client's stream format, despite being packed into 64-bit
 * tags alongside microsecond values.
 */
internal fun sourceBytesForNanos(nanos: Long, bytesPerSecond: Long): Long {
    if (nanos <= 0L || bytesPerSecond <= 0L) return 0L
    val seconds = nanos / 1_000_000_000L
    val remainder = nanos % 1_000_000_000L
    return seconds * bytesPerSecond +
        remainder * bytesPerSecond / 1_000_000_000L
}

@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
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
    private val directOutput: DirectAudioOutput? = null,
    private val preferredDeviceProvider: () -> AudioDeviceInfo? = { null },
) {
    private var track: AudioTrack? = null
    private var directSink: DirectAudioSink? = null
    private var directSinkVersion = -1L
    private var lastDirectAttemptVersion = Long.MIN_VALUE
    private var playbackJob: Job? = null
    @Volatile
    private var pcmQueue: PcmAudioQueue? = null

    private val sourceFrameBytes = pcmBytesPerFrame(paFormat, channels)
    private val s16FrameBytes = 2 * channels
    private val sourceBytesPerSecond = sampleRate.toLong() * sourceFrameBytes.toLong()

    // AudioTrack output accounting, reset whenever the track is created,
    // flushed, or discarded. Guarded by trackLock.
    private var trackBytesWritten = 0L
    private var trackHeadLastRaw = 0L
    private var trackHeadWrap = 0L

    private enum class ActivityState { STOPPED, PLAYING, UNDERRUN }

    private var activityState = ActivityState.STOPPED
    private var activitySinceNanos = System.nanoTime()
    private var playingForNanos = 0L
    private var underrunForNanos = 0L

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
        val staleSink = synchronized(trackLock) {
            releasePending = false
            playbackPaused = false
            focusResetPending = false
            if (directOutput == null) {
                createAndStartTrackLocked()
                null
            } else {
                ensureOutputReadyLocked()
            }
        }
        releaseDirectSink(staleSink)
    }

    /**
     * Starts a dedicated audio writer.
     * Network reception can now enqueue PCM without waiting for AudioTrack.
     */
    fun startBuffered(scope: CoroutineScope, bufferMillis: Int = 300) {
        val capacity = AudioBuffer.bytesForMillis(
            bufferMillis, sampleRate, sourceFrameBytes
        )
        startBufferedInternal(scope, capacity)
    }

    /** Starts a buffered writer with an exact negotiated queue capacity in bytes. */
    fun startBufferedBytes(scope: CoroutineScope, capacityBytes: Int) {
        startBufferedInternal(scope, capacityBytes.coerceAtLeast(sourceFrameBytes))
    }

    private fun startBufferedInternal(scope: CoroutineScope, capacityBytes: Int) {
        stopWorker()
        synchronized(trackLock) {
            releasePending = false
            playbackPaused = false
            focusResetPending = false
            resetOutputAccountingLocked()
        }
        focus.removeListener(focusListener)
        focus.addListener(focusListener)

        pcmQueue = PcmAudioQueue(capacityBytes)
        val staleSink = synchronized(trackLock) {
            if (directOutput == null) {
                if (track == null) createAndStartTrackLocked()
                null
            } else {
                ensureOutputReadyLocked()
            }
        }
        releaseDirectSink(staleSink)

        playbackJob = scope.launch(Dispatchers.IO) {
            try {
                runWriterPrioritized()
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

    /**
     * Atomic timing snapshot for PulseAudio latency replies.
     *
     * Bytes between read and write index are still in the network queue.
     * Bytes removed from that queue but not yet played are reported as
     * sink latency.
     */
    fun latencySnapshot(): PlaybackLatency {
        synchronized(trackLock) {
            val queue = pcmQueue
            val snapshot = queue?.snapshot()
                ?: PcmAudioQueue.Snapshot(0, 0, 0L)
            val outputPending = pendingOutputBytesLocked()
            val queued = snapshot.queuedBytes.toLong()
            val inFlight = snapshot.inFlightBytes.toLong()
            val sinkBytes = (inFlight + outputPending).coerceAtLeast(0L)
            val now = System.nanoTime()
            updateActivityLocked(
                now,
                streamRunningLocked(),
                queued + inFlight + outputPending > 0L,
            )
            val statePlaying = activityState == ActivityState.PLAYING
            return PlaybackLatency(
                writeIndex = snapshot.acceptedBytes,
                readIndex = (snapshot.acceptedBytes - queued).coerceAtLeast(0L),
                sinkUsec = bytesToUsec(sinkBytes),
                playing = statePlaying,
                underrunFor = if (statePlaying) 0L else
                    sourceBytesForNanos(underrunForNanos, sourceBytesPerSecond),
                playingFor = if (statePlaying) {
                    sourceBytesForNanos(playingForNanos, sourceBytesPerSecond)
                } else {
                    0L
                },
            )
        }
    }

    private fun bytesToUsec(bytes: Long): Long {
        if (bytes <= 0L || sourceBytesPerSecond <= 0L) return 0L
        return bytes * 1_000_000L / sourceBytesPerSecond
    }

    private fun pendingOutputBytesLocked(): Long {
        var pending = 0L
        track?.let { t ->
            val writtenFrames = trackBytesWritten / s16FrameBytes
            val headFrames = playbackHeadFramesLocked(t)
            val frames = (writtenFrames - headFrames).coerceAtLeast(0L)
            pending += frames * sourceFrameBytes
        }
        directSink?.let { sink ->
            pending += sink.pendingSourceBytes().coerceAtLeast(0L)
        }
        return pending
    }

    private fun playbackHeadFramesLocked(t: AudioTrack): Long {
        val raw = t.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
        if (raw < trackHeadLastRaw && trackHeadLastRaw - raw > (1L shl 31)) {
            trackHeadWrap += 1L shl 32
        }
        trackHeadLastRaw = raw
        return trackHeadWrap + raw
    }

    private fun resetOutputAccountingLocked() {
        trackBytesWritten = 0L
        trackHeadLastRaw = 0L
        trackHeadWrap = 0L
        activityState = ActivityState.STOPPED
        activitySinceNanos = System.nanoTime()
        playingForNanos = 0L
        underrunForNanos = 0L
    }

    private fun refreshActivityLocked() {
        val snapshot = pcmQueue?.snapshot()
        val queued = snapshot?.queuedBytes?.toLong() ?: 0L
        val inFlight = snapshot?.inFlightBytes?.toLong() ?: 0L
        val hasAudio = queued + inFlight + pendingOutputBytesLocked() > 0L
        updateActivityLocked(
            System.nanoTime(),
            streamRunningLocked(),
            hasAudio,
        )
    }

    private fun streamRunningLocked(): Boolean {
        val active = !playbackPaused && !releasePending && focus.isEnabled()
        val currentTrack = track
        return active && if (currentTrack != null) {
            currentTrack.playState == AudioTrack.PLAYSTATE_PLAYING
        } else {
            directSink != null
        }
    }

    private fun updateActivityLocked(now: Long, running: Boolean, hasAudio: Boolean) {
        val elapsed = (now - activitySinceNanos).coerceAtLeast(0L)
        when (activityState) {
            ActivityState.PLAYING -> playingForNanos += elapsed
            ActivityState.UNDERRUN -> underrunForNanos += elapsed
            ActivityState.STOPPED -> Unit
        }
        activitySinceNanos = now
        val desired = when {
            !running -> ActivityState.STOPPED
            hasAudio -> ActivityState.PLAYING
            else -> ActivityState.UNDERRUN
        }
        if (desired != activityState) {
            activityState = desired
            playingForNanos = 0L
            underrunForNanos = 0L
        }
    }

    /** Drop buffered audio, including the data already handed to AudioTrack. */
    fun flush() {
        flushGeneration++
        pcmQueue?.clear()

        synchronized(trackLock) {
            directSink?.let {
                try {
                    it.flush()
                } catch (e: Exception) {
                    Log.w(TAG, "flush USB audio: ${e.message}")
                }
            }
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
            trackBytesWritten = 0L
            trackHeadLastRaw = 0L
            trackHeadWrap = 0L
            refreshActivityLocked()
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
            refreshActivityLocked()
        }
    }

    fun resume() {
        synchronized(trackLock) {
            playbackPaused = false
            if (!releasePending && !focusResetPending && focus.isEnabled()) {
                try {
                    track?.play()
                } catch (e: Exception) {
                    Log.w(TAG, "resume: ${e.message}")
                }
            }
            refreshActivityLocked()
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
                directSink?.let {
                    try {
                        it.flush()
                    } catch (e: Exception) {
                        Log.w(TAG, "focus pause USB: ${e.message}")
                    }
                }
                track?.let {
                    try {
                        it.pause()
                        it.flush()
                    } catch (e: Exception) {
                        Log.w(TAG, "focus pause: ${e.message}")
                    }
                }
                trackBytesWritten = 0L
                trackHeadLastRaw = 0L
                trackHeadWrap = 0L
            }
            refreshActivityLocked()
        }
    }

    private fun ensureTrackReady() {
        if (releasePending || playbackPaused || !focus.isEnabled()) return
        val staleSink = synchronized(trackLock) {
            if (releasePending || playbackPaused || !focus.isEnabled()) return
            ensureOutputReadyLocked()
        }
        releaseDirectSink(staleSink)
    }

    /**
     * Selects direct USB when possible, otherwise keeps the AudioTrack
     * fallback running. Returns a stale direct sink that must be closed after
     * [trackLock] is released.
     */
    private fun ensureOutputReadyLocked(): DirectAudioSink? {
        val staleSink = prepareDirectOutputLocked()
        if (directSink != null) {
            focusResetPending = false
        } else {
            ensureFallbackTrackLocked()
        }
        return staleSink
    }

    private fun prepareDirectOutputLocked(): DirectAudioSink? {
        val direct = directOutput ?: return null
        val currentVersion = direct.version
        val activeSink = directSink
        val staleSink = if (activeSink != null && directSinkVersion != currentVersion) {
            directSink = null
            directSinkVersion = -1L
            activeSink
        } else {
            null
        }
        if (directSink == null && currentVersion != lastDirectAttemptVersion) {
            lastDirectAttemptVersion = currentVersion
            openDirectIfAvailableLocked(direct, currentVersion)
        }
        return staleSink
    }

    private fun openDirectIfAvailableLocked(direct: DirectAudioOutput, version: Long) {
        if (!direct.isAvailable()) return
        val sink = direct.open(sampleRate, channels, paFormat) ?: return
        val existing = track
        track = null
        if (existing != null) stopAndReleaseLocked(existing)
        trackBytesWritten = 0L
        trackHeadLastRaw = 0L
        trackHeadWrap = 0L
        directSink = sink
        directSinkVersion = version
    }

    private fun ensureFallbackTrackLocked() {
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
            trackBytesWritten = 0L
            trackHeadLastRaw = 0L
            trackHeadWrap = 0L
            val preferredDevice = preferredDeviceProvider()
            if (preferredDevice != null) {
                try {
                    t.setPreferredDevice(preferredDevice)
                } catch (e: Exception) {
                    Log.w(TAG, "preferred output: ${e.message}")
                }
            }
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

    private class DirectWriteResult(val done: Boolean, val sourceOffset: Int)

    /** Releases source bytes from the queue's in-flight count as they leave the writer. */
    private class InFlightTracker(
        private val totalBytes: Int,
        private val queue: PcmAudioQueue?,
    ) {
        private var releasedBytes = 0

        fun handOff(bytes: Int) {
            val remaining = totalBytes - releasedBytes
            val n = bytes.coerceIn(0, remaining.coerceAtLeast(0))
            if (n <= 0) return
            releasedBytes += n
            queue?.releaseInFlight(n)
        }

        fun finish() {
            handOff(totalBytes - releasedBytes)
        }
    }

    /** Write one PCM packet, called directly by tests and the playback worker. */
    fun write(pcm: ByteArray) {
        writePacket(pcm, flushGeneration, queue = null)
    }

    private fun writePacket(pcm: ByteArray, generation: Long, queue: PcmAudioQueue?) {
        val tracker = InFlightTracker(pcm.size, queue)
        writing = true
        try {
            writePcm(pcm, generation, tracker)
        } finally {
            tracker.finish()
            writing = false
        }
    }

    private fun writePcm(pcm: ByteArray, generation: Long, tracker: InFlightTracker) {
        if (directOutput != null) ensureTrackReady()
        val sink = synchronized(trackLock) { directSink }
        val sourceOffset = if (sink == null) {
            0
        } else {
            writeDirectOrFallback(sink, pcm, generation, tracker)
        }
        if (sourceOffset < 0) return
        val remaining = if (sourceOffset == 0) pcm else pcm.copyOfRange(sourceOffset, pcm.size)
        writeTrack(toS16(remaining), generation, tracker)
    }

    /**
     * Writes to a direct sink and falls back to AudioTrack on failure. Returns
     * the source offset that still needs to be played, or a negative value when
     * the chunk is already handled or should be dropped.
     */
    private fun writeDirectOrFallback(
        sink: DirectAudioSink,
        pcm: ByteArray,
        generation: Long,
        tracker: InFlightTracker,
    ): Int {
        val result = writeDirect(sink, pcm, generation, tracker)
        if (result.done) return -1
        val failedSink = synchronized(trackLock) {
            if (directSink === sink) {
                directSink = null
                directSinkVersion = -1L
                lastDirectAttemptVersion = directOutput?.version ?: Long.MIN_VALUE
                sink
            } else {
                null
            }
        }
        releaseDirectSink(failedSink)
        return if (writeAllowed(generation) && directOutput?.isAvailable() == true) {
            ensureTrackReady()
            result.sourceOffset
        } else {
            -1
        }
    }

    private fun writeTrack(s16: ByteArray, generation: Long, tracker: InFlightTracker) {
        var offset = 0
        var s16Accepted = 0L
        var sourceAccounted = 0L
        while (offset < s16.size && writeAllowed(generation)) {
            val length = minOf(WRITE_CHUNK_BYTES, s16.size - offset)
            val result = writeChunk(s16, offset, length, generation)
            val n = result.bytes
            if (n == WRITE_SKIPPED) return
            if (n == 0) {
                Thread.sleep(WRITE_RETRY_MS)
            } else if (n < 0) {
                Log.w(TAG, "AudioTrack write error $n")
                discardTrack(result.track)
                return
            } else {
                offset += n
                s16Accepted += n
                val sourceBytes = s16Accepted / s16FrameBytes * sourceFrameBytes
                val delta = sourceBytes - sourceAccounted
                if (delta > 0L) {
                    tracker.handOff(delta.toInt())
                    sourceAccounted = sourceBytes
                }
            }
        }
    }

    private fun writeDirect(
        sink: DirectAudioSink,
        pcm: ByteArray,
        generation: Long,
        tracker: InFlightTracker,
    ): DirectWriteResult {
        val frameBytes = pcmBytesPerFrame(paFormat, channels)
        var offset = 0
        var done = true
        var stop = false
        while (!stop && done && shouldContinueDirectWrite(offset, pcm.size, generation)) {
            var length = minOf(WRITE_CHUNK_BYTES, pcm.size - offset)
            length -= length % frameBytes
            if (length <= 0) {
                stop = true
            } else {
                when (val accepted = writeDirectChunk(sink, pcm, offset, length, generation)) {
                    WRITE_SKIPPED -> stop = true
                    in Int.MIN_VALUE until 0 -> done = false
                    0 -> Thread.sleep(WRITE_RETRY_MS)
                    else -> {
                        offset += accepted
                        tracker.handOff(accepted)
                    }
                }
            }
        }
        return DirectWriteResult(done, offset)
    }

    private fun shouldContinueDirectWrite(offset: Int, size: Int, generation: Long): Boolean =
        offset < size && writeAllowed(generation)

    private fun writeDirectChunk(
        sink: DirectAudioSink,
        pcm: ByteArray,
        offset: Int,
        length: Int,
        generation: Long,
    ): Int = synchronized(trackLock) {
        if (!writeAllowed(generation) || directSink !== sink) {
            WRITE_SKIPPED
        } else {
            try {
                sink.write(pcm, offset, length)
            } catch (e: Exception) {
                Log.w(TAG, "USB audio write: ${e.message}")
                -1
            }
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
            val written = t.write(pcm, offset, length, AudioTrack.WRITE_NON_BLOCKING)
            if (written > 0) trackBytesWritten += written
            ChunkWrite(written, t)
        } catch (e: Exception) {
            Log.w(TAG, "write: ${e.message}")
            ChunkWrite(WRITE_ERROR, t)
        }
    }

    private suspend fun CoroutineScope.runWriterPrioritized() {
        if (directOutput == null) {
            runWriter()
            return
        }
        val previous = runCatching {
            Process.getThreadPriority(Process.myTid())
        }.getOrNull()
        if (previous != null) {
            runCatching {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            }
        }
        try {
            runWriter()
        } finally {
            if (previous != null) {
                runCatching { Process.setThreadPriority(previous) }
            }
        }
    }

    private suspend fun CoroutineScope.runWriter() {
        val queue = pcmQueue ?: return
        while (isActive && !releasePending) {
            when {
                playbackPaused -> delay(WRITE_RETRY_MS)
                !focus.isEnabled() -> {
                    // Audio focus belongs to another app. Drop new PCM rather
                    // than retaining a stale backlog or pacing discards by
                    // output consumption; PulseAudio credit is granted from
                    // stream time and does not depend on this queue.
                    discardOne(queue)
                }
                else -> {
                    ensureTrackReady()
                    val taken = runInterruptible { queue.takeWithEpoch() }
                    val generation = flushGeneration
                    val stillCurrent = taken.epoch == queue.currentEpoch() &&
                        generation == flushGeneration &&
                        !playbackPaused && focus.isEnabled() && !releasePending
                    if (stillCurrent) {
                        writePacket(taken.pcm, generation, queue)
                    } else {
                        queue.releaseInFlight(taken.pcm.size)
                    }
                }
            }
        }
    }

    private suspend fun discardOne(queue: PcmAudioQueue) {
        val pcm = queue.poll()
        if (pcm == null) {
            delay(WRITE_RETRY_MS)
            return
        }
        queue.releaseInFlight(pcm.size)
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
        val expectedSink: DirectAudioSink?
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
            directSink?.let {
                try {
                    it.flush()
                } catch (e: Exception) {
                    Log.w(TAG, "stop USB audio: ${e.message}")
                }
            }
            expectedTrack = track
            expectedSink = directSink
            directSink = null
            directSinkVersion = -1L
            resetOutputAccountingLocked()
            job = playbackJob
            playbackJob = null
        }
        // Closing the USB sink restores the kernel driver before a replacement
        // stream can try to open the DAC.
        releaseDirectSink(expectedSink)
        val released = java.util.concurrent.atomic.AtomicBoolean(false)
        fun releaseOnce() {
            if (!released.compareAndSet(false, true)) return
            releaseTrack(expectedTrack)
        }
        if (job == null) {
            releaseOnce()
        } else {
            job.invokeOnCompletion { releaseOnce() }
            job.cancel()
            if (job.isCompleted) releaseOnce()
        }
    }

    private fun stopWorker() {
        val job = playbackJob ?: return
        playbackJob = null
        releasePending = true
        flushGeneration++
        val expectedTrack: AudioTrack?
        val expectedSink: DirectAudioSink?
        synchronized(trackLock) {
            expectedTrack = track
            expectedSink = directSink
            directSink = null
            directSinkVersion = -1L
            resetOutputAccountingLocked()
        }
        releaseDirectSink(expectedSink)
        val released = java.util.concurrent.atomic.AtomicBoolean(false)
        fun releaseOnce() {
            if (!released.compareAndSet(false, true)) return
            releaseTrack(expectedTrack)
        }
        job.invokeOnCompletion { releaseOnce() }
        job.cancel()
        if (job.isCompleted) releaseOnce()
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

    private fun releaseDirectSink(sink: DirectAudioSink?) {
        if (sink == null) return
        try {
            sink.close()
        } catch (e: Exception) {
            Log.w(TAG, "release USB audio: ${e.message}")
        }
    }
}
