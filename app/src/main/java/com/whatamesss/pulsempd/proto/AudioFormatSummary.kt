package com.whatamesss.pulsempd.proto

import java.util.Locale

/**
 * Compact label for the negotiated stream, e.g. `16:44.1k` for 16-bit audio at
 * 44.1 kHz. Used in the status line like `Client: host 16:44.1k`.
 */
fun audioFormatSummary(format: Int, rateHz: Int): String {
    val bits = when (format) {
        PASampleFormat.U8, PASampleFormat.ALAW, PASampleFormat.ULAW -> 8
        PASampleFormat.S16LE, PASampleFormat.S16BE -> 16
        PASampleFormat.S24LE, PASampleFormat.S24BE,
        PASampleFormat.S24_32LE, PASampleFormat.S24_32BE -> 24
        PASampleFormat.S32LE, PASampleFormat.S32BE,
        PASampleFormat.FLOAT32LE, PASampleFormat.FLOAT32BE -> 32
        else -> return "?"
    }
    return audioBitsRateSummary(bits, rateHz)
}

/** Formats known bit depth and sample rate as e.g. `24:44.1k`. */
fun audioBitsRateSummary(bits: Int, rateHz: Int): String =
    audioFormatRateSummary(bits.toString(), rateHz)

/** Formats a sample format label and rate, e.g. `f32:32k` or `24:44.1k`. */
fun audioFormatRateSummary(label: String, rateHz: Int): String {
    val kHz = String.format(Locale.ROOT, "%.3f", rateHz / 1000.0)
        .trimEnd('0')
        .trimEnd('.')
    return "$label:${kHz}k"
}
