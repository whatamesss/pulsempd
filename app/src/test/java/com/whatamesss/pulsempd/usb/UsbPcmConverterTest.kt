package com.whatamesss.pulsempd.usb

import com.whatamesss.pulsempd.proto.PASampleFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UsbPcmConverterTest {
    @Test
    fun supportsMonoAndStereoKnownFormats() {
        assertTrue(UsbPcmConverter.supports(PASampleFormat.S16LE, 2))
        assertTrue(UsbPcmConverter.supports(PASampleFormat.FLOAT32BE, 2))
        assertTrue(UsbPcmConverter.supports(PASampleFormat.S16LE, 1))
        assertTrue(UsbPcmConverter.supports(PASampleFormat.FLOAT32LE, 1))
        assertFalse(UsbPcmConverter.supports(PASampleFormat.S16LE, 0))
        assertFalse(UsbPcmConverter.supports(PASampleFormat.S16LE, 3))
        assertFalse(UsbPcmConverter.supports(PASampleFormat.U8, 2))
        assertNull(UsbPcmConverter.toS32LE(byteArrayOf(0, 0), PASampleFormat.U8, 1))
    }

    @Test
    fun duplicatesMonoSamplesToBothStereoChannels() {
        val s16 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x1234)
            .putShort(0x8000.toShort())
            .array()
        assertInts(
            intArrayOf(0x12340000, 0x12340000, 0x80000000.toInt(), 0x80000000.toInt()),
            UsbPcmConverter.toS32LE(s16, PASampleFormat.S16LE, 1),
        )

        val float = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.5f)
            .putFloat(-1f)
            .array()
        assertInts(
            intArrayOf(0x40000000, 0x40000000, Int.MIN_VALUE, Int.MIN_VALUE),
            UsbPcmConverter.toS32LE(float, PASampleFormat.FLOAT32LE, 1),
        )
    }

    @Test
    fun expandsS16LittleAndBigEndian() {
        val le = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x7FFF)
            .putShort(0x8000.toShort())
            .putShort(-1)
            .putShort(1)
            .array()
        assertInts(
            intArrayOf(0x7FFF0000, 0x80000000.toInt(), -0x10000, 0x00010000),
            UsbPcmConverter.toS32LE(le, PASampleFormat.S16LE, 2)
        )

        val be = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putShort(0x7FFF)
            .putShort(0x8000.toShort())
            .putShort(-1)
            .putShort(1)
            .array()
        assertInts(
            intArrayOf(0x7FFF0000, 0x80000000.toInt(), -0x10000, 0x00010000),
            UsbPcmConverter.toS32LE(be, PASampleFormat.S16BE, 2)
        )
    }

    @Test
    fun expandsS24LittleAndBigEndian() {
        val le = byteArrayOf(
            0xFF.toByte(), 0xFF.toByte(), 0x7F, // +8388607
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), // -1
            0x00, 0x00, 0x80.toByte(), // -8388608
            0x00, 0x01, 0x00, // +256
        )
        assertInts(
            intArrayOf(0x7FFFFF00, -256, 0x80000000.toInt(), 0x00010000),
            UsbPcmConverter.toS32LE(le, PASampleFormat.S24LE, 2)
        )

        val be = byteArrayOf(
            0x7F, 0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0x80.toByte(), 0x00, 0x00,
            0x00, 0x01, 0x00,
        )
        assertInts(
            intArrayOf(0x7FFFFF00, -256, 0x80000000.toInt(), 0x00010000),
            UsbPcmConverter.toS32LE(be, PASampleFormat.S24BE, 2)
        )
    }

    @Test
    fun expandsS24In32Container() {
        val samples = intArrayOf(0x007FFFFF, 0xFF800000.toInt(), 0x00010000, -1)
        val le = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .apply { samples.forEach { putInt(it) } }
            .array()
        assertInts(
            intArrayOf(0x7FFFFF00, 0x80000000.toInt(), 0x01000000, -256),
            UsbPcmConverter.toS32LE(le, PASampleFormat.S24_32LE, 2)
        )

        val be = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .apply { samples.forEach { putInt(it) } }
            .array()
        assertInts(
            intArrayOf(0x7FFFFF00, 0x80000000.toInt(), 0x01000000, -256),
            UsbPcmConverter.toS32LE(be, PASampleFormat.S24_32BE, 2)
        )
    }

    @Test
    fun passesThroughS32() {
        val samples = intArrayOf(0x12345678, -1, Int.MAX_VALUE, Int.MIN_VALUE)
        val le = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .apply { samples.forEach { putInt(it) } }
            .array()
        assertInts(samples, UsbPcmConverter.toS32LE(le, PASampleFormat.S32LE, 2))

        val be = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .apply { samples.forEach { putInt(it) } }
            .array()
        assertInts(samples, UsbPcmConverter.toS32LE(be, PASampleFormat.S32BE, 2))
    }

    @Test
    fun convertsFloat32WithClampingAndRounding() {
        val le = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(-1f)
            .putFloat(0f)
            .putFloat(1f)
            .putFloat(0.5f)
            .array()
        assertInts(
            intArrayOf(Int.MIN_VALUE, 0, Int.MAX_VALUE, 0x40000000),
            UsbPcmConverter.toS32LE(le, PASampleFormat.FLOAT32LE, 2)
        )

        val be = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .putFloat(Float.NaN)
            .putFloat(2f)
            .putFloat(-2f)
            .putFloat(0.25f)
            .array()
        assertInts(
            intArrayOf(0, Int.MAX_VALUE, Int.MIN_VALUE, 0x20000000),
            UsbPcmConverter.toS32LE(be, PASampleFormat.FLOAT32BE, 2)
        )
    }

    @Test
    fun ignoresIncompleteTrailingFrameAndInvalidRange() {
        // One complete S16 stereo frame plus one trailing byte.
        val input = byteArrayOf(0x01, 0x00, 0x02, 0x00, 0x7F)
        val output = UsbPcmConverter.toS32LE(input, PASampleFormat.S16LE, 2)
        assertInts(intArrayOf(0x00010000, 0x00020000), output)
        assertNull(
            UsbPcmConverter.toS32LE(
                input, PASampleFormat.S16LE, 2, offset = 5, length = 1
            )
        )
        assertNull(
            UsbPcmConverter.toS32LE(
                input, PASampleFormat.S16LE, 2, offset = -1, length = 2
            )
        )
    }

    private fun assertInts(expected: IntArray, bytes: ByteArray?) {
        val actual = requireNotNull(bytes)
        assertEquals(expected.size * 4, actual.size)
        val buffer = ByteBuffer.wrap(actual).order(ByteOrder.LITTLE_ENDIAN)
        for (value in expected) {
            assertEquals(value, buffer.int)
        }
    }
}
