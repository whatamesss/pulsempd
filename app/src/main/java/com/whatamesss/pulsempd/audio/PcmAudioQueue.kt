package com.whatamesss.pulsempd.audio

import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded PCM queue with oldest-audio eviction.
 *
 * Capacity is measured in bytes rather than packet count. A packet larger
 * than the whole capacity is still accepted on its own so very small buffer
 * settings play audio instead of silently dropping every write.
 */
@Suppress("TooManyFunctions")
class PcmAudioQueue(
    private val maxBytes: Int
) {
    /**
     * Consistent byte accounting for protocol latency replies.
     *
     * [acceptedBytes] is the cumulative source PCM accepted from the client;
     * `acceptedBytes - queuedBytes` is the read index. [inFlightBytes] are the
     * bytes taken by the writer that have not yet been handed to the output
     * or discarded.
     */
    data class Snapshot(
        val queuedBytes: Int,
        val inFlightBytes: Int,
        val acceptedBytes: Long,
    )

    /** A packet removed from the queue together with the flush epoch it belongs to. */
    data class Taken(val pcm: ByteArray, val epoch: Long)

    private val queue = ArrayDeque<ByteArray>()
    private var queuedBytes = 0
    private var inFlightBytes = 0
    private var acceptedBytes = 0L
    private var epoch = 0L
    private val lock = Object()

    /** Number of packets (frames) evicted because the queue was full. */
    val droppedFrames = AtomicLong(0)

    init {
        require(maxBytes > 0) { "Maximum queue size must be positive" }
    }

    fun offer(pcm: ByteArray): Boolean = synchronized(lock) {
        acceptedBytes += pcm.size
        if (pcm.size > maxBytes) {
            // The packet cannot fit within the configured capacity. Keep it
            // anyway (evicting anything older) so a tiny buffer still plays.
            droppedFrames.addAndGet(queue.size.toLong())
            queue.clear()
            queue.addLast(pcm)
            queuedBytes = pcm.size
            lock.notifyAll()
            return@synchronized true
        }

        while (queuedBytes + pcm.size > maxBytes) {
            val removed = queue.pollFirst() ?: break
            queuedBytes -= removed.size
            droppedFrames.incrementAndGet()
        }

        queue.addLast(pcm)
        queuedBytes += pcm.size
        lock.notifyAll()
        true
    }

    fun take(): ByteArray = takeWithEpoch().pcm

    fun takeWithEpoch(): Taken = synchronized(lock) {
        while (queue.isEmpty()) lock.wait()
        val pcm = queue.removeFirst()
        queuedBytes -= pcm.size
        inFlightBytes += pcm.size
        Taken(pcm, epoch)
    }

    fun currentEpoch(): Long = synchronized(lock) { epoch }

    /** Remove the next frame without waiting, for draining while output is muted. */
    fun poll(): ByteArray? = synchronized(lock) {
        val pcm = queue.pollFirst() ?: return null
        queuedBytes -= pcm.size
        inFlightBytes += pcm.size
        pcm
    }

    /**
     * Account for bytes from the in-flight packet that have been handed to an
     * output sink or dropped.
     */
    fun releaseInFlight(bytes: Int) {
        if (bytes <= 0) return
        synchronized(lock) {
            inFlightBytes = (inFlightBytes - bytes).coerceAtLeast(0)
        }
    }

    fun clear() = synchronized(lock) {
        queue.clear()
        queuedBytes = 0
        inFlightBytes = 0
        epoch++
        lock.notifyAll()
    }

    fun size(): Int = synchronized(lock) { queue.size }

    fun queuedBytes(): Int = synchronized(lock) { queuedBytes }

    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(queuedBytes, inFlightBytes, acceptedBytes)
    }

    fun isEmpty(): Boolean = synchronized(lock) { queue.isEmpty() }
}
