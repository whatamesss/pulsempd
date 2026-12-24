package com.whatamesss.pulsempd.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun requestCreditsAreFrameAlignedAndCarrySubFrameRemainder() {
        val credit = PlaybackCredit(
            tlength = 9_600,
            bytesPerSecond = 96_000,
            minreq = 1,
            frameBytes = 4,
            startNanos = 0L,
        )
        credit.onBytesReceived(9_600)

        // 50.021 ms at 24 kHz stereo S16 earns 4802 bytes, which is not a
        // whole number of 4-byte frames. Grant only 4800 and keep the rest.
        val first = credit.request(50_021_000L)
        assertEquals(4_800, first)
        assertEquals(0, first % 4)

        // The carried 2 bytes combine with the next 98 earned bytes to form
        // 100 grantable bytes; dropping the remainder would only grant 96.
        val second = credit.request(51_051_000L)
        assertEquals(100, second)
        assertEquals(0, second % 4)
        assertTrue(second > 96)
    }

    @Test
    fun flushCreditIsFrameAligned() {
        val credit = PlaybackCredit(
            tlength = 9_600,
            bytesPerSecond = 96_000,
            minreq = 1_000,
            frameBytes = 4,
            startNanos = 0L,
        )
        credit.onBytesReceived(9_600)
        assertEquals(4_800, credit.request(50_021_000L))

        val grant = credit.onFlush(50_021_000L)
        assertEquals(4_800, grant)
        assertEquals(0, grant % 4)
    }
}
