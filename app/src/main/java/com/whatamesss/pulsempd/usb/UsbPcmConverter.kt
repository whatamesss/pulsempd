package com.whatamesss.pulsempd.usb

import com.whatamesss.pulsempd.proto.PASampleFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Converts PulseAudio PCM into the DAC's stereo 32-bit little-endian stream.
 *
 * Integer formats are expanded losslessly by shifting the source bits into the
 * top of the 32-bit sample. Float32 is converted with rounding and clamping.
 * Mono input is duplicated to both stereo channels.
 */
@Suppress("TooManyFunctions")
object UsbPcmConverter {
    private const val OUTPUT_FRAME_BYTES = 8

    fun supports(format: Int, channels: Int): Boolean {
        if (channels !in 1..2) return false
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
            convertFrames(pcm, format, channels, offset, frames)
        }
    }

    private fun isValidRange(pcm: ByteArray, offset: Int, length: Int): Boolean {
        if (offset < 0 || length <= 0 || offset > pcm.size) return false
        return length <= pcm.size - offset
    }

    private fun convertFrames(
        pcm: ByteArray,
        format: Int,
        channels: Int,
        offset: Int,
        frames: Int,
    ): ByteArray? {
        val out = ByteArray(frames * OUTPUT_FRAME_BYTES)
        val output = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val input = ByteBuffer.wrap(
            pcm,
            offset,
            frames * sourceFrameBytes(format, channels),
        )
        val bigEndian = format in BIG_ENDIAN_FORMATS
        if (format != PASampleFormat.S24LE && format != PASampleFormat.S24BE) {
            input.order(if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        }
        repeat(frames) {
            val left = readSample(input, format)
            output.putInt(left)
            output.putInt(if (channels == 2) readSample(input, format) else left)
        }
        return out
    }

    private fun readSample(input: ByteBuffer, format: Int): Int = when (format) {
        PASampleFormat.S16LE, PASampleFormat.S16BE -> input.short.toInt() shl 16
        PASampleFormat.S24LE -> readS24(input, littleEndian = true)
        PASampleFormat.S24BE -> readS24(input, littleEndian = false)
        PASampleFormat.S24_32LE, PASampleFormat.S24_32BE -> input.int shl 8
        PASampleFormat.S32LE, PASampleFormat.S32BE -> input.int
        PASampleFormat.FLOAT32LE, PASampleFormat.FLOAT32BE -> floatToS32(input.float)
        else -> 0
    }

    private fun readS24(input: ByteBuffer, littleEndian: Boolean): Int {
        val b0 = input.get().toInt() and 0xff
        val b1 = input.get().toInt() and 0xff
        val b2 = input.get().toInt() and 0xff
        val value = if (littleEndian) {
            (b2 shl 16) or (b1 shl 8) or b0
        } else {
            (b0 shl 16) or (b1 shl 8) or b2
        }
        return value shl 8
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

    private val BIG_ENDIAN_FORMATS = setOf(
        PASampleFormat.S16BE,
        PASampleFormat.S24BE,
        PASampleFormat.S24_32BE,
        PASampleFormat.S32BE,
        PASampleFormat.FLOAT32BE,
    )
}
