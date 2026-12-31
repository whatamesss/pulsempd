package com.whatamesss.pulsempd.ui

import com.whatamesss.pulsempd.proto.PAConst

/**
 * Formats and parses the PulseAudio line's MPD output field. The output name
 * matches MPD's PulseAudio output; an optional `:localport` suffix overrides
 * the local PulseAudio port, and the default port is omitted.
 */
object PulseOutputField {

    data class Value(val outputName: String, val port: Int)

    fun format(outputName: String, port: Int): String {
        val name = outputName.trim()
        return if (name.isEmpty() || port == PAConst.DEFAULT_PORT) name else "$name:$port"
    }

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
