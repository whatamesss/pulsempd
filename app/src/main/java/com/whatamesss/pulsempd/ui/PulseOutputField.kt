package com.whatamesss.pulsempd.ui

import com.whatamesss.pulsempd.proto.PAConst

/**
 * Formats and parses the PulseAudio line's combined `outputname:localport`
 * field. The final colon separates the MPD output name from the local port.
 */
object PulseOutputField {

    data class Value(val outputName: String, val port: Int)

    fun format(outputName: String, port: Int): String =
        "${outputName.trim()}:$port"

    fun parse(
        text: String?,
        fallbackPort: Int = PAConst.DEFAULT_PORT,
    ): Value {
        val raw = text?.trim().orEmpty()
        val separator = raw.lastIndexOf(':')
        return when {
            raw.isEmpty() -> Value("", fallbackPort)
            separator < 0 -> Value(raw, fallbackPort)
            else -> {
                val port = raw.substring(separator + 1).trim().toIntOrNull()
                    ?.takeIf { it in 1..65535 }
                    ?: fallbackPort
                Value(raw.substring(0, separator).trim(), port)
            }
        }
    }
}
