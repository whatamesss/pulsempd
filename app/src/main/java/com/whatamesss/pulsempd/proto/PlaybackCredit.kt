package com.whatamesss.pulsempd.proto

/**
 * Tracks how many bytes the client may still write to a playback stream.
 *
 * PulseAudio's native protocol uses REQUEST frames as write credit. Tying that
 * credit to space freed in the playback queue propagates any slowdown on the
 * Android output all the way back to the desktop sink and eventually stalls
 * the applications feeding it. Instead, credit refills from the stream clock:
 * one second of wall time earns one second of PCM bytes, regardless of how
 * much of the bounded server queue has actually been played.
 *
 * When the phone output lags, credits keep flowing, the signed queue fills,
 * and [com.whatamesss.pulsempd.audio.PcmAudioQueue] evicts its oldest audio.
 * The desktop side keeps rendering at real time and never sees backpressure.
 *
 * The bucket is capped at [tlength] so an idle client cannot accumulate an
 * unbounded burst. [minreq] coalesces small refills into fewer REQUEST frames,
 * while a starved client is woken immediately even below that threshold.
 * Every REQUEST grant is aligned to [frameBytes]: PulseAudio clients treat the
 * requested byte count as a render length, and unaligned lengths abort
 * module-tunnel-sink's `pa_sink_render` assertion.
 */
internal class PlaybackCredit(
    tlength: Long,
    private val bytesPerSecond: Long,
    minreq: Long,
    frameBytes: Int = 1,
    startNanos: Long = System.nanoTime(),
) {
    private val frameBytes = frameBytes.coerceAtLeast(1)
    private val minreq = minreq.coerceAtLeast(1L)
    private val maxCredit = tlength

    /** Credit already announced to the client and not yet written. */
    private var available = maxCredit

    /** Stream-clock credit earned but not yet announced in a REQUEST frame. */
    private var pending = 0L

    /** Fractional byte remainder carried between sub-byte stream clocks. */
    private var fractional = 0L

    private var lastNanos = startNanos

    /** Bytes the client is currently allowed to write. */
    val outstanding: Long get() = available

    init {
        require(tlength > 0) { "tlength must be positive" }
        require(tlength % this.frameBytes == 0L) { "tlength must be frame aligned" }
        require(bytesPerSecond > 0) { "bytesPerSecond must be positive" }
    }

    /** Account for PCM that arrived from the client. */
    fun onBytesReceived(bytes: Long) {
        if (bytes <= 0L) return
        available = (available - bytes).coerceAtLeast(0L)
    }

    /**
     * Refill credit from elapsed stream time and return the number of bytes
     * to grant in a REQUEST frame, or zero when no request is needed yet.
     */
    fun request(nowNanos: Long, force: Boolean = false): Long {
        refill(nowNanos)
        val grant = alignDown(pending)
        val canGrant = grant > 0L &&
            (force || available <= 0L || grant >= minreq)
        if (!canGrant) return 0L

        pending -= grant
        available = (available + grant).coerceAtMost(maxCredit)
        return grant
    }

    /**
     * After a flush the stream queue is empty. Restore the whole buffer credit
     * without granting bytes the client already still has outstanding.
     */
    fun onFlush(nowNanos: Long): Long {
        val grant = alignDown((maxCredit - available).coerceAtLeast(0L))
        available = (available + grant).coerceAtMost(maxCredit)
        pending = 0L
        fractional = 0L
        lastNanos = nowNanos
        return grant
    }

    private fun alignDown(bytes: Long): Long = (bytes / frameBytes) * frameBytes

    private fun refill(nowNanos: Long) {
        val elapsed = (nowNanos - lastNanos).coerceAtLeast(0L)
        lastNanos = nowNanos

        val seconds = elapsed / NANOS_PER_SECOND
        val nanos = elapsed % NANOS_PER_SECOND
        val scaled = nanos * bytesPerSecond + fractional
        val earned = seconds * bytesPerSecond + scaled / NANOS_PER_SECOND
        fractional = scaled % NANOS_PER_SECOND

        val room = (maxCredit - available - pending).coerceAtLeast(0L)
        pending += earned.coerceAtMost(room)
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
    }
}
