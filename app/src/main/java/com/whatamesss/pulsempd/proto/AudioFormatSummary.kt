package com.whatamesss.pulsempd.proto

import java.util.Locale

/**
 * Compact sample-rate label for the negotiated stream, e.g. `44.1kHz`. Used in
 * the status line like `Client: host 44.1kHz`.
 */
fun audioFormatSummary(rateHz: Int): String {
    val kHz = String.format(Locale.ROOT, "%.3f", rateHz / 1000.0)
        .trimEnd('0')
        .trimEnd('.')
    return "${kHz}kHz"
}
