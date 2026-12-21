package com.whatamesss.pulsempd.usb

import com.whatamesss.pulsempd.proto.PASampleFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Converts PulseAudio PCM into the DAC's stereo 32-bit little-endian stream.
 *
 * Integer formats are expanded losslessly by shifting the source bits into the
 * top of the 32-bit sample. Float32 is converted with rounding and clamping.
 */
@Suppress("TooManyFunctions")
object UsbPcmConverter {
    private const val OUTPUT_FRAME_BYTES = 8

    fun supports(format: Int, channels: Int): Boolean {
        if (channels != 2) return false
        return when (format) {
            PASampleFormat.S16LE, PASampleFormat.S16BE,
            PASampleFormat.S24LE, PASampleFormat.S24BE,
            PASampleFormat.S24_32LE, PASampleFormat.S24_32BE,
            PASampleFormat.S32LE, PASampleFormat.S32BE,
            PASampleFormat.FLOAT32LE, PASampleFormat.FLOAT32BE -> true
            else -> false
        }
    }

    fun toS32LE(
        pcm: ByteArray,
        format: Int,
        channels: Int,
        offset: Int = 0,
        length: Int = pcm.size - offset,
    ): ByteArray? {
        if (!supports(format, channels) || !isValidRange(pcm, offset, length)) return null
        val frames = length / sourceFrameBytes(format, channels)
        return if (frames == 0) {
            ByteArray(0)
        } else {
            convertFrames(pcm, format, offset, frames)
        }
    }

    private fun isValidRange(pcm: ByteArray, offset: Int, length: Int): Boolean {
        if (offset < 0 || length <= 0 || offset > pcm.size) return false
        return length <= pcm.size - offset
    }

    private fun convertFrames(
        pcm: ByteArray,
        format: Int,
        offset: Int,
        frames: Int,
    ): ByteArray? {
        val out = ByteArray(frames * OUTPUT_FRAME_BYTES)
        val output = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val input = ByteBuffer.wrap(pcm, offset, frames * sourceFrameBytes(format, 2))
        val samples = frames * 2
        when (format) {
            PASampleFormat.S16LE -> convertS16(input, output, samples, ByteOrder.LITTLE_ENDIAN)
            PASampleFormat.S16BE -> convertS16(input, output, samples, ByteOrder.BIG_ENDIAN)
            PASampleFormat.S24LE -> convertS24(input, output, samples, littleEndian = true)
            PASampleFormat.S24BE -> convertS24(input, output, samples, littleEndian = false)
            PASampleFormat.S24_32LE -> convertS24In32(input, output, samples, ByteOrder.LITTLE_ENDIAN)
            PASampleFormat.S24_32BE -> convertS24In32(input, output, samples, ByteOrder.BIG_ENDIAN)
            PASampleFormat.S32LE -> convertS32(input, output, samples, ByteOrder.LITTLE_ENDIAN)
            PASampleFormat.S32BE -> convertS32(input, output, samples, ByteOrder.BIG_ENDIAN)
            PASampleFormat.FLOAT32LE -> convertFloat(input, output, samples, ByteOrder.LITTLE_ENDIAN)
            PASampleFormat.FLOAT32BE -> convertFloat(input, output, samples, ByteOrder.BIG_ENDIAN)
            else -> return null
        }
        return out
    }

    private fun convertS16(input: ByteBuffer, output: ByteBuffer, samples: Int, order: ByteOrder) {
        input.order(order)
        repeat(samples) {
            output.putInt(input.short.toInt() shl 16)
        }
    }

    private fun convertS24(
        input: ByteBuffer,
        output: ByteBuffer,
        samples: Int,
        littleEndian: Boolean,
    ) {
        repeat(samples) {
            val b0 = input.get().toInt()
            val b1 = input.get().toInt() and 0xff
            val b2 = input.get().toInt()
            val value = if (littleEndian) {
                ((b2 shl 16) or (b1 shl 8) or (b0 and 0xff))
            } else {
                ((b0 shl 16) or (b1 shl 8) or (b2 and 0xff))
            }
            output.putInt(value shl 8)
        }
    }

    private fun convertS24In32(
        input: ByteBuffer,
        output: ByteBuffer,
        samples: Int,
        order: ByteOrder,
    ) {
        input.order(order)
        repeat(samples) {
            output.putInt(input.int shl 8)
        }
    }

    private fun convertS32(
        input: ByteBuffer,
        output: ByteBuffer,
        samples: Int,
        order: ByteOrder,
    ) {
        input.order(order)
        repeat(samples) {
            output.putInt(input.int)
        }
    }

    private fun convertFloat(
        input: ByteBuffer,
        output: ByteBuffer,
        samples: Int,
        order: ByteOrder,
    ) {
        input.order(order)
        repeat(samples) {
            output.putInt(floatToS32(input.float))
        }
    }

    private fun sourceFrameBytes(format: Int, channels: Int): Int = when (format) {
        PASampleFormat.S16LE, PASampleFormat.S16BE -> 2 * channels
        PASampleFormat.S24LE, PASampleFormat.S24BE -> 3 * channels
        else -> 4 * channels
    }

    private fun floatToS32(value: Float): Int {
        if (value.isNaN()) return 0
        val scaled = Math.round(value.toDouble() * 2_147_483_648.0)
        return when {
            scaled > Int.MAX_VALUE -> Int.MAX_VALUE
            scaled < Int.MIN_VALUE -> Int.MIN_VALUE
            else -> scaled.toInt()
        }
    }
}
