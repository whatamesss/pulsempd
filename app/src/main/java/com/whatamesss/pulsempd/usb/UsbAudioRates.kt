package com.whatamesss.pulsempd.usb

/**
 * Chooses the rate to send to the DAC. A UAC2 clock source can accept a SET_CUR
 * request for an unsupported rate and echo it back on GET_CUR, so the RANGE
 * response is the only reliable indication of what the hardware can play.
 */
internal object UsbAudioRates {
    private val STANDARD_RATES = intArrayOf(
        44_100, 48_000, 88_200, 96_000, 176_400, 192_000,
        352_800, 384_000, 705_600, 768_000,
    )
    private val LOW_RATES = intArrayOf(44_100, 48_000)

    fun supports(ranges: List<UsbSampleRateRange>, rate: Int): Boolean =
        ranges.any { it.contains(rate) }

    /**
     * Returns [sourceRate] when the DAC advertises it, a compact upsample
     * when one is available (24 kHz -> 48 kHz, 32 kHz -> 48 kHz), or the next
     * advertised standard rate. Returns null when the stream cannot be played
     * directly. With no RANGE information, retain the old 44.1 kHz lower bound
     * rather than sending possibly unsupported rates to the DAC.
     */
    fun chooseOutputRate(sourceRate: Int, ranges: List<UsbSampleRateRange>): Int? =
        when {
            sourceRate <= 0 -> null
            ranges.isEmpty() -> sourceRate.takeIf { it >= 44_100 }
            supports(ranges, sourceRate) -> sourceRate
            else -> chooseResampledRate(sourceRate, ranges)
        }

    private fun chooseResampledRate(
        sourceRate: Int,
        ranges: List<UsbSampleRateRange>,
    ): Int? = chooseLowRate(sourceRate, ranges)
        ?: chooseMultiple(sourceRate, ranges)
        ?: STANDARD_RATES.firstOrNull {
            it >= sourceRate && supports(ranges, it)
        }
        ?: chooseAdvertisedRate(sourceRate, ranges)

    private fun chooseLowRate(
        sourceRate: Int,
        ranges: List<UsbSampleRateRange>,
    ): Int? {
        val preferred = if (sourceRate < 44_100 && 44_100 % sourceRate == 0) {
            44_100
        } else {
            48_000
        }
        return if (sourceRate < 48_000) {
            sequenceOf(preferred).plus(LOW_RATES.asSequence())
                .distinct()
                .firstOrNull { supports(ranges, it) }
        } else {
            null
        }
    }

    private fun chooseMultiple(
        sourceRate: Int,
        ranges: List<UsbSampleRateRange>,
    ): Int? = (2..8).asSequence()
        .map { sourceRate.toLong() * it }
        .filter { it <= Int.MAX_VALUE }
        .map { it.toInt() }
        .firstOrNull { it in STANDARD_RATES && supports(ranges, it) }

    private fun chooseAdvertisedRate(
        sourceRate: Int,
        ranges: List<UsbSampleRateRange>,
    ): Int? = ranges.mapNotNull { range ->
        if (range.max < sourceRate) {
            null
        } else {
            var candidate = maxOf(sourceRate, range.min)
            if (range.resolution > 0 && candidate <= range.max) {
                val remainder = (candidate - range.min) % range.resolution
                if (remainder != 0) candidate += range.resolution - remainder
            }
            candidate.takeIf { it <= range.max }
        }
    }.minOrNull()
}
