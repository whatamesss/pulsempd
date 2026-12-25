package com.whatamesss.pulsempd.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class UsbPcmResamplerTest {
    @Test
    fun doubles24kTo48kAndPreservesSteadyDc() {
        val dc = 0x20000000
        val input = constantFrames(256, dc, dc)
        val output = UsbPcmResampler(24_000, 48_000).process(input)
        val frames = decode(output)

        assertEquals((256 - 16) * 2, frames.size)
        for (index in 64 until frames.size) {
            assertTrue(abs(frames[index][0] - dc.toLong()) <= 2L)
            assertTrue(abs(frames[index][1] - dc.toLong()) <= 2L)
        }
    }

    @Test
    fun resamples32kTo48kWithThreeHalvesRatio() {
        val inputFrames = 256
        val input = ByteBuffer.allocate(inputFrames * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until inputFrames) {
            val value = (sin(2.0 * PI * 1_000.0 * index / 32_000.0) *
                Int.MAX_VALUE).toInt()
            input.putInt(value)
            input.putInt(value)
        }
        val output = UsbPcmResampler(32_000, 48_000).process(input.array())
        val frames = decode(output)
        assertEquals((inputFrames - 16) * 3 / 2, frames.size)

        var maxError = 0.0
        for (index in 64 until frames.size) {
            val sourceTime = index * 2.0 / 3.0 / 32_000.0
            val expected = sin(2.0 * PI * 1_000.0 * sourceTime)
            val actual = frames[index][0].toDouble() / Int.MAX_VALUE
            maxError = maxOf(maxError, abs(actual - expected))
        }
        assertTrue("max error was $maxError", maxError < 0.01)
    }

    @Test
    fun triples32kTo96kAndTracksSine() {
        val frequency = 1_000.0
        val inputFrames = 256
        val input = ByteBuffer.allocate(inputFrames * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until inputFrames) {
            val value = (sin(2.0 * PI * frequency * index / 32_000.0) *
                Int.MAX_VALUE).toInt()
            input.putInt(value)
            input.putInt(value)
        }
        val output = UsbPcmResampler(32_000, 96_000).process(input.array())
        val frames = decode(output)
        assertEquals((inputFrames - 16) * 3, frames.size)

        var maxError = 0.0
        for (index in 64 until frames.size) {
            val sourceTime = index / 3.0 / 32_000.0
            val expected = sin(2.0 * PI * frequency * sourceTime)
            val actual = frames[index][0].toDouble() / Int.MAX_VALUE
            maxError = maxOf(maxError, abs(actual - expected))
        }
        assertTrue("max error was $maxError", maxError < 0.01)
    }

    @Test
    fun chunkedInputMatchesSingleCall() {
        val inputFrames = 500
        val input = ByteBuffer.allocate(inputFrames * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until inputFrames) {
            input.putInt(index * 100_000)
            input.putInt(-index * 50_000)
        }
        val bytes = input.array()
        val single = UsbPcmResampler(32_000, 96_000).process(bytes)
        val chunked = UsbPcmResampler(32_000, 96_000)
        val combined = java.io.ByteArrayOutputStream()
        var offset = 0
        var size = 8
        while (offset < bytes.size) {
            val length = minOf(size, bytes.size - offset)
            combined.write(chunked.process(bytes.copyOfRange(offset, offset + length)))
            offset += length
            size = if (size == 8) 24 else 8
        }
        assertArrayEquals(single, combined.toByteArray())
    }

    @Test
    fun keepsStereoChannelsIndependentAndResetRestarts() {
        val input = constantFrames(64, 0x20000000, -0x20000000)
        val resampler = UsbPcmResampler(24_000, 48_000)
        val first = decode(resampler.process(input))
        for (index in 64 until first.size) {
            assertTrue(abs(first[index][0] - 0x20000000L) <= 2L)
            assertTrue(abs(first[index][1] + 0x20000000L) <= 2L)
        }
        resampler.reset()
        assertEquals(first.size, decode(resampler.process(input)).size)
    }

    private fun constantFrames(frames: Int, left: Int, right: Int): ByteArray {
        val buffer = ByteBuffer.allocate(frames * 8).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) {
            buffer.putInt(left)
            buffer.putInt(right)
        }
        return buffer.array()
    }

    private fun decode(bytes: ByteArray): List<LongArray> {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return List(bytes.size / 8) { LongArray(2) { buffer.int.toLong() } }
    }
}
