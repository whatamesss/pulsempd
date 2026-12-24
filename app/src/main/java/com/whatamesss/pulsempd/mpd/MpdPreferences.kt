package com.whatamesss.pulsempd.mpd

import android.content.Context

private const val PREFS_NAME = "pulsempd_prefs"
private const val KEY_HOST   = "mpd_host"
private const val KEY_PORT   = "mpd_port"
private const val KEY_OUTPUT = "mpd_output"
private const val KEY_DEFAULTS_APPLIED = "mpd_defaults_applied"

object MpdPreferences {

    /** Zero-configuration host name, retried under `home.arpa` if needed. */
    const val DEFAULT_HOST = "mpd"
    const val DEFAULT_PORT = 6600

    /** Explicit host value that disables MPD integration. */
    const val DISABLED_HOST = "null"

    data class Config(val host: String, val port: Int, val outputName: String) {
        val isDisabledHost: Boolean
            get() = host.isBlank() ||
                host.trim().equals(DISABLED_HOST, ignoreCase = true)

        val isConfigured: Boolean
            get() = !isDisabledHost && outputName.isNotBlank()
    }

    fun load(context: Context): Config {
        val prefs = prefs(context)
        return Config(
            host = prefs.getString(KEY_HOST, "").orEmpty().trim(),
            port = prefs.getInt(KEY_PORT, DEFAULT_PORT),
            outputName = prefs.getString(KEY_OUTPUT, "").orEmpty().trim(),
        )
    }

    fun save(context: Context, config: Config) {
        prefs(context)
            .edit()
            .putString(KEY_HOST, config.host.trim())
            .putInt(KEY_PORT, config.port)
            .putString(KEY_OUTPUT, config.outputName.trim())
            .apply()
    }

    /**
     * Whether the zero-configuration defaults were offered on an earlier
     * launch. They are only filled once, so clearing a field afterwards keeps
     * MPD switched off instead of restoring it on the next start.
     */
    fun defaultsApplied(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DEFAULTS_APPLIED, false)

    fun markDefaultsApplied(context: Context) {
        prefs(context).edit().putBoolean(KEY_DEFAULTS_APPLIED, true).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Parses the combined `host[:port]:output` field. The final colon always
     * separates the output name; the part on its left is `host[:port]`.
     * For example `mpd:hisense` is host `mpd`, default port, output `hisense`,
     * and `mpd:6601:hisense` adds the custom MPD port.
     */
    fun configFrom(combined: String): Config {
        val raw = combined.trim()
        val lastColon = raw.lastIndexOf(':')
        return when {
            raw.isEmpty() -> Config("", DEFAULT_PORT, "")
            lastColon < 0 -> Config(raw, DEFAULT_PORT, "")
            lastColon == 0 -> Config("", DEFAULT_PORT, raw.substring(1).trim())
            else -> configFrom(
                raw.substring(0, lastColon).trim(),
                raw.substring(lastColon + 1).trim(),
            )
        }
    }

    /** Parses a `host` or `host:port` server part with a separate output name. */
    fun configFrom(server: String, outputName: String): Config {
        val raw = server.trim()
        val separator = raw.lastIndexOf(':')
        val port = if (separator > 0) {
            raw.substring(separator + 1).toIntOrNull()?.takeIf { it in 1..65535 }
        } else {
            null
        }
        return Config(
            host = if (port != null) raw.substring(0, separator).trim() else raw,
            port = port ?: DEFAULT_PORT,
            outputName = outputName.trim(),
        )
    }

    /**
     * Formats [config] for the combined main-screen field. A custom port is
     * only written when it differs from the default, so the common case stays
     * `mpd:hisense`.
     */
    fun combinedField(config: Config): String {
        val host = config.host.trim()
        val outputName = config.outputName.trim()
        if (host.isEmpty()) {
            return if (outputName.isEmpty()) "" else ":$outputName"
        }
        val server = if (config.port == DEFAULT_PORT) host else "$host:${config.port}"
        return when {
            outputName.isNotEmpty() -> "$server:$outputName"
            // Preserve a non-default port even when MPD output is empty.
            config.port != DEFAULT_PORT -> "$server:"
            else -> host
        }
    }
}
