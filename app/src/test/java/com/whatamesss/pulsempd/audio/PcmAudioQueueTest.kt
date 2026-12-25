package com.whatamesss.pulsempd.audio

import org.junit.Assert.*
import org.junit.Test

class PcmAudioQueueTest {

    @Test
    fun offerAndTakePreserveFifoOrder() {
        val queue = PcmAudioQueue(3)
        val a = byteArrayOf(1)
        val b = byteArrayOf(2)

        queue.offer(a)
        queue.offer(b)

        assertArrayEquals(a, queue.takeWithEpoch().pcm)
        assertArrayEquals(b, queue.takeWithEpoch().pcm)
    }

    @Test
    fun fullQueueDropsOldestFrame() {
        val queue = PcmAudioQueue(2)

        queue.offer(byteArrayOf(1))
        queue.offer(byteArrayOf(2))
        queue.offer(byteArrayOf(3))

        assertEquals(1, queue.droppedFrames.get())
        assertArrayEquals(byteArrayOf(2), queue.takeWithEpoch().pcm)
        assertArrayEquals(byteArrayOf(3), queue.takeWithEpoch().pcm)
    }

    @Test
    fun oversizedFrameIsKeptWhenItCannotFit() {
        val queue = PcmAudioQueue(2)

        queue.offer(byteArrayOf(1))
        assertTrue(queue.offer(byteArrayOf(2, 3, 4)))

        assertEquals(1, queue.droppedFrames.get())
        assertArrayEquals(byteArrayOf(2, 3, 4), queue.takeWithEpoch().pcm)
    }

    @Test
    fun clearRemovesAllFrames() {
        val queue = PcmAudioQueue(4)

        queue.offer(byteArrayOf(1))
        queue.offer(byteArrayOf(2))
        queue.clear()

        assertEquals(0, queue.queuedBytes())
        assertEquals(0, queue.snapshot().inFlightBytes)
    }

    @Test
    fun snapshotTracksQueuedInFlightAndAcceptedBytes() {
        val queue = PcmAudioQueue(4)

        queue.offer(byteArrayOf(1, 2))
        queue.offer(byteArrayOf(3, 4))
        assertEquals(PcmAudioQueue.Snapshot(4, 0, 4L), queue.snapshot())

        val taken = queue.takeWithEpoch()
        assertArrayEquals(byteArrayOf(1, 2), taken.pcm)
        assertEquals(PcmAudioQueue.Snapshot(2, 2, 4L), queue.snapshot())

        queue.releaseInFlight(1)
        assertEquals(1, queue.snapshot().inFlightBytes)
        queue.releaseInFlight(10)
        assertEquals(0, queue.snapshot().inFlightBytes)
    }

    @Test
    fun evictionCountsDroppedAudioAsAlreadyRead() {
        val queue = PcmAudioQueue(2)

        queue.offer(byteArrayOf(1))
        queue.offer(byteArrayOf(2))
        queue.offer(byteArrayOf(3))

        val snapshot = queue.snapshot()
        // Capacity is two bytes, so only the newest two packets stay queued.
        assertEquals(2, snapshot.queuedBytes)
        assertEquals(0, snapshot.inFlightBytes)
        assertEquals(3L, snapshot.acceptedBytes)
        assertEquals(1, queue.droppedFrames.get())
    }

    @Test
    fun clearResetsInFlightAndAdvancesEpochButKeepsAcceptedTotal() {
        val queue = PcmAudioQueue(4)
        queue.offer(byteArrayOf(1, 2))
        val before = queue.takeWithEpoch()
        assertEquals(before.epoch, queue.currentEpoch())

        queue.clear()
        val snapshot = queue.snapshot()
        assertEquals(0, snapshot.queuedBytes)
        assertEquals(0, snapshot.inFlightBytes)
        assertEquals(2L, snapshot.acceptedBytes)
        assertTrue(queue.currentEpoch() > before.epoch)
    }

    @Test
    fun oversizedFrameStillAccountsForAllAcceptedBytes() {
        val queue = PcmAudioQueue(2)
        queue.offer(byteArrayOf(1, 2))
        queue.offer(byteArrayOf(3, 4, 5, 6))

        val snapshot = queue.snapshot()
        assertEquals(4, snapshot.queuedBytes)
        assertEquals(6L, snapshot.acceptedBytes)
        assertEquals(1, queue.droppedFrames.get())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroCapacity() {
        PcmAudioQueue(0)
    }
}
