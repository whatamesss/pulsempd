package com.whatamesss.pulsempd.proto

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackCreditTest {

    @Test
    fun initialCreditFillsTheBuffer() {
        val credit = PlaybackCredit(tlength = 4_000, minreq = 1_000)
        assertEquals(4_000, credit.outstanding)
        assertEquals(0, credit.request(queuedBytes = 0))
    }

    @Test
    fun arrivingAudioDoesNotEarnNewCredit() {
        val credit = PlaybackCredit(tlength = 4_000, minreq = 1_000)
        credit.onBytesReceived(4_000)

        assertEquals(0, credit.outstanding)
        // The full buffer is still queued, so there is no free space.
        assertEquals(0, credit.request(queuedBytes = 4_000))
    }

    @Test
    fun consumedAudioCreditsTheClient() {
        val credit = PlaybackCredit(tlength = 4_000, minreq = 1_000)
        credit.onBytesReceived(4_000)

        // 1,500 bytes have been played, leaving 2,500 queued.
        assertEquals(1_500, credit.request(queuedBytes = 2_500))
        assertEquals(1_500, credit.outstanding)
    }

    @Test
    fun smallFreedSpaceWaitsForMinreq() {
        val credit = PlaybackCredit(tlength = 4_000, minreq = 1_000)
        credit.onBytesReceived(2_000)

        // Still 2,000 bytes of credit, so a 500-byte grant can wait.
        assertEquals(0, credit.request(queuedBytes = 1_500))
        // A second consumption pushes the grant past minreq.
        assertEquals(1_000, credit.request(queuedBytes = 1_000))
    }

    @Test
    fun starvedClientIsWokenEvenBelowMinreq() {
        val credit = PlaybackCredit(tlength = 4_000, minreq = 1_000)
        credit.onBytesReceived(4_000)

        // 100 bytes consumed: below minreq, but the client has no credit at
        // all, so it must be woken now rather than left waiting.
        assertEquals(100, credit.request(queuedBytes = 3_900))
    }

    @Test
    fun flushRestoresTheWholeBuffer() {
        val credit = PlaybackCredit(tlength = 4_000, minreq = 1_000)
        credit.onBytesReceived(4_000)

        assertEquals(4_000, credit.onFlush())
        assertEquals(4_000, credit.outstanding)
    }

    @Test
    fun flushDoesNotDoubleCreditRemainingSpace() {
        val credit = PlaybackCredit(tlength = 4_000, minreq = 1_000)
        credit.onBytesReceived(4_000)
        credit.request(queuedBytes = 3_000)     // grants 1,000

        assertEquals(3_000, credit.onFlush())
        assertEquals(4_000, credit.outstanding)
    }
}
