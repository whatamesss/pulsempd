package com.whatamesss.pulsempd.proto

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioFormatSummaryTest {
    @Test
    fun summarizesBitsAndRateInKhz() {
        assertEquals("16:44.1k", audioFormatSummary(PASampleFormat.S16LE, 44_100))
        assertEquals("16:48k", audioFormatSummary(PASampleFormat.S16LE, 48_000))
        assertEquals("24:48k", audioFormatSummary(PASampleFormat.S24_32LE, 48_000))
        assertEquals("32:96k", audioFormatSummary(PASampleFormat.FLOAT32LE, 96_000))
        assertEquals("16:22.05k", audioFormatSummary(PASampleFormat.S16BE, 22_050))
    }
}
