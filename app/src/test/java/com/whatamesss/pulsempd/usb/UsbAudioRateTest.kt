package com.whatamesss.pulsempd.usb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioRateTest {
    @Test
    fun lowSampleRatesUseAndroidFallback() {
        assertFalse(supportsDirectSampleRate(8_000))
        assertFalse(supportsDirectSampleRate(16_000))
        assertFalse(supportsDirectSampleRate(22_050))
        assertFalse(supportsDirectSampleRate(24_000))
        assertFalse(supportsDirectSampleRate(32_000))
        assertFalse(supportsDirectSampleRate(44_099))
    }

    @Test
    fun cdQualityAndHigherUseDirectUsb() {
        assertTrue(supportsDirectSampleRate(44_100))
        assertTrue(supportsDirectSampleRate(48_000))
        assertTrue(supportsDirectSampleRate(96_000))
        assertTrue(supportsDirectSampleRate(192_000))
    }
}
