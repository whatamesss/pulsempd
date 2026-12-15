package com.whatamesss.pulsempd.proto

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioFormatSummaryTest {
    @Test
    fun summarizesRateInKhz() {
        assertEquals("44.1kHz", audioFormatSummary(44_100))
        assertEquals("48kHz", audioFormatSummary(48_000))
        assertEquals("48kHz", audioFormatSummary(48_000))
        assertEquals("96kHz", audioFormatSummary(96_000))
        assertEquals("22.05kHz", audioFormatSummary(22_050))
    }
}
