package com.whatamesss.pulsempd.usb

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Streaming polyphase FIR resampler for stereo signed 32-bit little-endian PCM.
 * Uses a windowed-sinc kernel with 16 source frames on either side of the
 * output instant. The same instance must see a stream's chunks in order.
 */
internal class UsbPcmResampler(sourceRate: Int, outputRate: Int) {
    private val phaseCount: Int
    private val stepNumerator: Int
    private val coefficients: Array<DoubleArray>

    private var previous = LongArray(0)
    private var previousStart = 0L
    private var outputIndex = 0L

    init {
        require(sourceRate > 0 && outputRate > 0)
        val divisor = gcd(sourceRate, outputRate)
        phaseCount = outputRate / divisor
        stepNumerator = sourceRate / divisor
        coefficients = buildCoefficients(phaseCount)
    }

    fun reset() {
        previous = LongArray(0)
        previousStart = 0L
        outputIndex = 0L
    }

    fun process(s32le: ByteArray): ByteArray {
        val frames = s32le.size / FRAME_BYTES
        if (frames <= 0) return ByteArray(0)

        val buffer = LongArray(previous.size + frames)
        previous.copyInto(buffer)
        for (index in 0 until frames) {
            val offset = index * FRAME_BYTES
            val left = readInt(s32le, offset)
            val right = readInt(s32le, offset + 4)
            buffer[previous.size + index] =
                (left.toLong() shl 32) or (right.toLong() and 0xffffffffL)
        }

        val base = previousStart
        val available = base + buffer.size
        val capacityFrames = ((buffer.size.toLong() + TAPS + 2) * phaseCount +
            stepNumerator - 1) / stepNumerator + 8
        val out = ByteArray((capacityFrames * FRAME_BYTES).toInt())
        var outPos = 0

        while (true) {
            val position = outputIndex * stepNumerator
            val sourceIndex = position / phaseCount
            val phase = (position % phaseCount).toInt()
            if (sourceIndex + HALF_TAPS >= available) break

            val coeff = coefficients[phase]
            val first = sourceIndex - HALF_TAPS + 1
            var left = 0.0
            var right = 0.0
            for (tap in 0 until TAPS) {
                val index = first + tap
                if (index in base until available) {
                    val sample = buffer[(index - base).toInt()]
                    val weight = coeff[tap]
                    left += weight * (sample shr 32).toInt()
                    right += weight * sample.toInt()
                }
            }
            writeInt(out, outPos, toSample(left))
            writeInt(out, outPos + 4, toSample(right))
            outPos += FRAME_BYTES
            outputIndex++
        }

        val nextSourceIndex = outputIndex * stepNumerator / phaseCount
        val keepFrom = maxOf(base, nextSourceIndex - HALF_TAPS + 1)
            .coerceAtMost(available)
        val keepCount = (available - keepFrom).toInt()
        val nextPrevious = LongArray(keepCount)
        val copyStart = (keepFrom - base).toInt()
        buffer.copyInto(nextPrevious, 0, copyStart, copyStart + keepCount)
        previous = nextPrevious
        previousStart = keepFrom

        return if (outPos == out.size) out else out.copyOf(outPos)
    }

    private fun buildCoefficients(phases: Int): Array<DoubleArray> {
        val cutoff = if (phaseCount > stepNumerator) {
            1.0
        } else {
            phaseCount.toDouble() / stepNumerator
        }
        return Array(phases) { phase ->
            val fraction = phase.toDouble() / phases
            val values = DoubleArray(TAPS)
            var sum = 0.0
            for (tap in 0 until TAPS) {
                val sourceOffset = tap - HALF_TAPS + 1
                val distance = fraction - sourceOffset
                val normalized = distance / HALF_TAPS
                val window = if (abs(normalized) >= 1.0) {
                    0.0
                } else {
                    BLACKMAN_A + BLACKMAN_B * cos(PI * normalized) +
                        BLACKMAN_C * cos(2.0 * PI * normalized)
                }
                val sinc = if (abs(distance) < 1e-12) {
                    1.0
                } else {
                    sin(PI * cutoff * distance) / (PI * cutoff * distance)
                }
                val value = cutoff * sinc * window
                values[tap] = value
                sum += value
            }
            if (sum != 0.0) {
                for (tap in 0 until TAPS) values[tap] /= sum
            }
            values
        }
    }

    private fun toSample(value: Double): Int = java.lang.Math.round(value)
        .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
        .toInt()

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)

    private fun writeInt(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value shr 8).toByte()
        bytes[offset + 2] = (value shr 16).toByte()
        bytes[offset + 3] = (value shr 24).toByte()
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = a
        var y = b
        while (y != 0) {
            val remainder = x % y
            x = y
            y = remainder
        }
        return x
    }

    private companion object {
        const val FRAME_BYTES = 8
        const val HALF_TAPS = 16
        const val TAPS = HALF_TAPS * 2
        const val BLACKMAN_A = 0.42
        const val BLACKMAN_B = 0.5
        const val BLACKMAN_C = 0.08
    }
}
