package com.whatamesss.pulsempd.proto

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackCreditTest {

    @Test
    fun initialCreditFillsTheBuffer() {
        val credit = PlaybackCredit(
            tlength = 4_000,
            bytesPerSecond = 4_000,
            minreq = 1_000,
            startNanos = 0L,
        )
        assertEquals(4_000, credit.outstanding)
        assertEquals(0, credit.request(0L))
    }

    @Test
    fun clockRefillsCreditAndWakesAStarvedClientBelowMinreq() {
        val credit = PlaybackCredit(
            tlength = 4_000,
            bytesPerSecond = 4_000,
            minreq = 1_500,
            startNanos = 0L,
        )
        credit.onBytesReceived(4_000)

        assertEquals(0, credit.request(0L))
        assertEquals(1_000, credit.request(250_000_000L))
        assertEquals(1_000, credit.outstanding)
    }

    @Test
    fun creditNeverExceedsTlength() {
        val credit = PlaybackCredit(
            tlength = 4_000,
            bytesPerSecond = 4_000,
            minreq = 1_000,
            startNanos = 0L,
        )
        credit.onBytesReceived(4_000)

        assertEquals(4_000, credit.request(10_000_000_000L))
        assertEquals(4_000, credit.outstanding)
        assertEquals(0, credit.request(11_000_000_000L))
    }

    @Test
    fun smallRefillsCoalesceUntilMinreq() {
        val credit = PlaybackCredit(
            tlength = 4_000,
            bytesPerSecond = 4_000,
            minreq = 1_000,
            startNanos = 0L,
        )
        credit.onBytesReceived(2_000)

        assertEquals(0, credit.request(100_000_000L))
        assertEquals(0, credit.request(200_000_000L))
        assertEquals(1_000, credit.request(250_000_000L))
        assertEquals(3_000, credit.outstanding)
    }

    @Test
    fun forcedRequestGrantsBelowMinreq() {
        val credit = PlaybackCredit(
            tlength = 4_000,
            bytesPerSecond = 4_000,
            minreq = 1_000,
            startNanos = 0L,
        )
        credit.onBytesReceived(2_000)

        assertEquals(200, credit.request(50_000_000L, force = true))
        assertEquals(2_200, credit.outstanding)
    }

    @Test
    fun refillIsCappedByRemainingBufferSpace() {
        val credit = PlaybackCredit(
            tlength = 4_000,
            bytesPerSecond = 4_000,
            minreq = 1_000,
            startNanos = 0L,
        )
        credit.onBytesReceived(1_000)

        assertEquals(1_000, credit.request(10_000_000_000L))
        assertEquals(4_000, credit.outstanding)
    }

    @Test
    fun flushRestoresTheWholeBuffer() {
        val credit = PlaybackCredit(
            tlength = 4_000,
            bytesPerSecond = 4_000,
            minreq = 1_000,
            startNanos = 0L,
        )
        credit.onBytesReceived(4_000)
        assertEquals(1_000, credit.request(250_000_000L))

        assertEquals(3_000, credit.onFlush(250_000_000L))
        assertEquals(4_000, credit.outstanding)
        assertEquals(0, credit.request(250_000_000L))
    }

    @Test
    fun fractionalClockTimeIsCarriedBetweenRequests() {
        val credit = PlaybackCredit(
            tlength = 100,
            bytesPerSecond = 3,
            minreq = 1,
            startNanos = 0L,
        )
        credit.onBytesReceived(100)

        assertEquals(0, credit.request(333_333_333L))
        assertEquals(1, credit.request(333_333_334L))
    }
}
