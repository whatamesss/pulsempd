package com.whatamesss.pulsempd.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioRatesTest {
    private val smslRanges = listOf(
        44_100, 48_000, 88_200, 96_000, 176_400, 192_000,
        352_800, 384_000, 705_600, 768_000,
    ).map { UsbSampleRateRange(it, it, 0) }

    @Test
    fun keepsSupportedRatesUnchanged() {
        assertEquals(44_100, UsbAudioRates.chooseOutputRate(44_100, smslRanges))
        assertEquals(48_000, UsbAudioRates.chooseOutputRate(48_000, smslRanges))
        assertEquals(96_000, UsbAudioRates.chooseOutputRate(96_000, smslRanges))
    }

    @Test
    fun resamplesUnsupportedLowRatesToIntegerMultiples() {
        assertEquals(48_000, UsbAudioRates.chooseOutputRate(24_000, smslRanges))
        assertEquals(48_000, UsbAudioRates.chooseOutputRate(32_000, smslRanges))
        assertEquals(44_100, UsbAudioRates.chooseOutputRate(22_050, smslRanges))
        assertEquals(48_000, UsbAudioRates.chooseOutputRate(16_000, smslRanges))
        assertEquals(48_000, UsbAudioRates.chooseOutputRate(8_000, smslRanges))
    }

    @Test
    fun fallsBackToNextSupportedRateWhenMultipleIsMissing() {
        val ranges = listOf(
            UsbSampleRateRange(44_100, 44_100, 0),
            UsbSampleRateRange(48_000, 48_000, 0),
        )
        assertEquals(48_000, UsbAudioRates.chooseOutputRate(32_000, ranges))
        assertTrue(UsbAudioRates.supports(ranges, 48_000))
    }

    @Test
    fun unknownRangesKeepConservativeLowerBound() {
        assertNull(UsbAudioRates.chooseOutputRate(32_000, emptyList()))
        assertEquals(44_100, UsbAudioRates.chooseOutputRate(44_100, emptyList()))
    }

    @Test
    fun supportsDiscreteAndContinuousRanges() {
        assertTrue(UsbSampleRateRange(44_100, 44_100, 0).contains(44_100))
        assertFalse(UsbSampleRateRange(44_100, 44_100, 0).contains(48_000))
        assertTrue(UsbSampleRateRange(44_100, 48_000, 0).contains(46_000))
        assertTrue(UsbSampleRateRange(44_100, 48_000, 300).contains(44_400))
        assertFalse(UsbSampleRateRange(44_100, 48_000, 300).contains(44_200))
    }
}
