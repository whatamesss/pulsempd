package com.whatamesss.pulsempd.mpd

import android.content.Context
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException

/**
 * HTTP audio source entered on the main screen as `host:port`. The port is
 * optional in the field and defaults to MPD's usual HTTP stream port (8000),
 * which is omitted from [display] just like the other default service ports.
 */
data class HttpSource(
    val host: String,
    val port: Int = DEFAULT_PORT,
) {
    val display: String get() = if (port == DEFAULT_PORT) host else "$host:$port"
    val url: String get() = "http://$host:$port"

    companion object {
        const val DEFAULT_HOST = "mpd"
        const val DEFAULT_PORT = 8000
        val DEFAULT = HttpSource(DEFAULT_HOST, DEFAULT_PORT)

        /**
         * Accepts `host`, `host:port`, or an explicit `http://host:port` URL.
         * Anything after a path is ignored because MPD's HTTP output always
         * serves the stream at the root.
         */
        fun parse(raw: String?): HttpSource? {
            val trimmed = raw?.trim().orEmpty()
            val value = when {
                trimmed.startsWith("http://", ignoreCase = true) ->
                    trimmed.substring("http://".length).substringBefore('/')
                trimmed.contains("://") -> ""
                else -> trimmed.substringBefore('/')
            }
            if (value.isBlank()) return null

            val separator = value.lastIndexOf(':')
            val port = if (separator > 0) {
                value.substring(separator + 1).toIntOrNull()?.takeIf { it in 1..65535 }
            } else {
                DEFAULT_PORT
            }
            val host = if (separator > 0) value.substring(0, separator).trim() else value
            return if (port == null || host.isBlank() || host.contains(':')) {
                null
            } else {
                HttpSource(host, port)
            }
        }

        /**
         * Resolves and checks a TCP connection to [source], retrying a
         * single-label name under `home.arpa` only when the bare name did not
         * resolve. A name that resolves but refuses or times out is reported
         * as unavailable without trying another host name.
         *
         * Returns the source with the host name that actually connected, so
         * a later HTTP request uses the same candidate.
         */
        fun resolve(source: HttpSource, timeoutMs: Int = CONNECT_TIMEOUT_MS): HttpSource? =
            resolveWith(source, timeoutMs) { host, port, timeout ->
                connectTcp(host, port, timeout)
            }

        internal fun resolveWith(
            source: HttpSource,
            timeoutMs: Int = CONNECT_TIMEOUT_MS,
            connect: (host: String, port: Int, timeoutMs: Int) -> Unit,
        ): HttpSource? {
            var matched: String? = null
            var failed = false
            val candidates = NetworkNames.serverCandidates(source.host).iterator()
            while (matched == null && !failed && candidates.hasNext()) {
                val candidate = candidates.next()
                try {
                    connect(candidate, source.port, timeoutMs)
                    matched = candidate
                } catch (_: UnknownHostException) {
                    // Try the next candidate only when this name did not resolve.
                } catch (_: IOException) {
                    // The name resolved but refused/timed out: do not fall back.
                    failed = true
                }
            }
            return matched?.let { source.copy(host = it) }
        }

        private fun connectTcp(host: String, port: Int, timeoutMs: Int) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            } finally {
                runCatching { socket.close() }
            }
        }

        private const val CONNECT_TIMEOUT_MS = 1_000
    }
}

/** Persisted HTTP audio source setting. */
object HttpSourcePreferences {
    private const val PREFS_NAME = "pulsempd_prefs"
    private const val KEY_SOURCE = "http_source"

    fun load(context: Context): HttpSource {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SOURCE, null)
        return HttpSource.parse(raw) ?: HttpSource.DEFAULT
    }

    fun save(context: Context, source: HttpSource) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SOURCE, source.display)
            .apply()
    }
}

/**
 * Small seam so UI and service tests can avoid real DNS/network probes.
 * Production checks use [HttpSource.resolve].
 */
object HttpSourceProbe {
    @Volatile
    internal var resolver: (HttpSource) -> HttpSource? = { HttpSource.resolve(it) }

    fun resolve(source: HttpSource): HttpSource? = resolver(source)

    fun isAvailable(source: HttpSource): Boolean = resolve(source) != null

    internal fun resetForTests() {
        resolver = { HttpSource.resolve(it) }
    }
}
