package com.whatamesss.pulsempd.mpd

import android.content.Context

private const val PREFS_NAME = "pulsempd_prefs"
private const val KEY_HOST   = "mpd_host"
private const val KEY_PORT   = "mpd_port"
private const val KEY_OUTPUT = "mpd_output"
private const val KEY_DEFAULTS_APPLIED = "mpd_defaults_applied"
private const val KEY_LAST_HOST = "mpd_last_host"
private const val KEY_LAST_PORT = "mpd_last_port"
private const val KEY_LAST_OUTPUT = "mpd_last_output"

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
        val previous = load(context)
        val editor = prefs(context)
            .edit()
            .putString(KEY_HOST, config.host.trim())
            .putInt(KEY_PORT, config.port)
            .putString(KEY_OUTPUT, config.outputName.trim())
        // Keep the last real endpoint even after the user clears the field or
        // enters "null", so startup can still disconnect any output MPD may
        // still have enabled. Capture the previous saved value too, covering
        // configs saved before the remembered endpoint existed.
        val remembered = when {
            config.isConfigured -> config
            previous.isConfigured -> previous
            else -> null
        }
        if (remembered != null) {
            editor
                .putString(KEY_LAST_HOST, remembered.host.trim())
                .putInt(KEY_LAST_PORT, remembered.port)
                .putString(KEY_LAST_OUTPUT, remembered.outputName.trim())
        }
        editor.apply()
    }

    /** Last configured MPD endpoint/output, retained across clearing the field. */
    fun lastConfigured(context: Context): Config? {
        val prefs = prefs(context)
        val host = prefs.getString(KEY_LAST_HOST, "").orEmpty().trim()
        val outputName = prefs.getString(KEY_LAST_OUTPUT, "").orEmpty().trim()
        val port = prefs.getInt(KEY_LAST_PORT, DEFAULT_PORT)
        return if (host.isNotBlank() && outputName.isNotBlank()) {
            Config(host, port, outputName).takeIf { it.isConfigured }
        } else {
            // A `null:<output>` value saved before this endpoint history existed
            // still names the output on the default MPD host.
            val current = load(context)
            if (current.isDisabledHost && current.outputName.isNotBlank()) {
                Config(DEFAULT_HOST, current.port, current.outputName)
                    .takeIf { it.isConfigured }
            } else {
                null
            }
        }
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
