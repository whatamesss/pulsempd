package com.whatamesss.pulsempd.proto

/**
 * Tracks how many bytes the client may still write to a playback stream.
 *
 * PulseAudio credits a client for the space that has become free in the
 * server's buffer, not for the bytes that merely arrived over the socket.
 * Crediting arrivals lets a client run a whole buffer ahead, so a burst fills
 * and overflows the queue even though nothing has been played yet. Crediting
 * [request] calls from the queue's free space keeps
 * `outstanding + queued == tlength`, which is what libpulse's own accounting
 * expects.
 *
 * The [minreq] low-water mark avoids a REQUEST for every tiny packet while
 * still granting immediately once the client has run out of credit.
 */
internal class PlaybackCredit(
    private val tlength: Long,
    minreq: Long,
) {
    private val minreq = minreq.coerceAtLeast(1L)
    private var available = tlength

    /** Bytes the client is currently allowed to write. */
    val outstanding: Long get() = available

    /** Account for PCM that arrived from the client. */
    fun onBytesReceived(bytes: Long) {
        available -= bytes
    }

    /**
     * Return the number of bytes to grant the client.
     *
     * @param queuedBytes PCM still waiting in the server's queue
     * @param force grant even when the amount is below [minreq] (used after a
     *        flush, when the client's whole buffer has just been discarded)
     * @return bytes to put in a REQUEST frame, or 0 if no request is needed
     */
    fun request(queuedBytes: Long, force: Boolean = false): Long {
        val target = (tlength - queuedBytes).coerceAtLeast(0L)
        val grant = target - available

        // Below minreq is fine while the client still has credit; the next
        // consumption will make the request large enough. A starved client
        // must be woken immediately.
        val canGrant = grant > 0 &&
            (force || available <= 0 || grant >= minreq)
        if (!canGrant) return 0

        available += grant
        return grant
    }

    /** After a flush the queue is empty, so restore the full buffer credit. */
    fun onFlush(): Long = request(queuedBytes = 0L, force = true)
}
