package com.whatamesss.pulsempd.mpd

import com.whatamesss.pulsempd.proto.audioBitsRateSummary
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * What MPD is currently doing, built from the `status` and `currentsong`
 * replies read over one connection. Rendered as a single line on the main
 * screen while MPD is configured.
 */
data class NowPlaying(
    val state: State,
    val title: String?,
    val artist: String?,
    val station: String?,
    val elapsedSeconds: Int?,
    val durationSeconds: Int?,
    val audioFormat: String = "",
) {
    enum class State { PLAY, PAUSE, STOP }

    /**
     * e.g. `Playing  Song — Artist   1:23 / 3:45   ·   Radio Paradise`, or
     * `Stopped`. Stream titles that append extra data after `#` are trimmed,
     * and the artist is only added when the title does not already name them.
     */
    fun displayText(): String {
        if (state == State.STOP) return "Stopped"

        val prefix = if (state == State.PAUSE) "Paused" else "Playing"
        val time = timeText()
        val station = station?.takeIf { it.isNotBlank() }
        return buildString {
            append(prefix).append("  ").append(trackText())
            if (time != null) append("   ").append(time)
            if (station != null) append("   ·   ").append(station)
        }
    }

    private fun trackText(): String {
        val title = clean(title)
        val artist = clean(artist)
        return when {
            title == null && artist == null -> "Unknown track"
            title == null -> artist.orEmpty()
            artist == null -> title
            title.contains(artist, ignoreCase = true) -> title
            else -> "$title — $artist"
        }
    }

    private fun timeText(): String? {
        val elapsed = elapsedSeconds
        // Live streams report duration 0: elapsed is then just how long the
        // stream has been running, not a position in the current song.
        val duration = durationSeconds?.takeIf { it > 0 }
        return if (elapsed != null && duration != null) {
            "${clock(elapsed)} / ${clock(duration)}"
        } else {
            null
        }
    }

    companion object {
        internal fun from(
            status: Map<String, String>,
            song: Map<String, String>,
        ): NowPlaying {
            val statusFields = status.mapKeys { it.key.lowercase() }
            val songFields = song.mapKeys { it.key.lowercase() }
            val state = when (statusFields["state"]?.lowercase()) {
                "play" -> State.PLAY
                "pause" -> State.PAUSE
                else -> State.STOP
            }
            // Older MPD versions report a single "time: elapsed:duration"
            // field instead of separate "elapsed" and "duration" values.
            val time = statusFields["time"]
            val station = stationOf(songFields["name"], songFields["file"])
            var title = clean(songFields["title"])
                ?: if (station == null) {
                    clean(songFields["name"]) ?: songFileName(songFields["file"])
                } else {
                    null
                }
            var trailingStation = station
            // A stream with no ICY title can only be labelled by its station;
            // showing it twice would be noise.
            if (title == null && trailingStation != null) {
                title = trailingStation
                trailingStation = null
            }
            return NowPlaying(
                state = state,
                title = title,
                artist = songFields["artist"],
                station = trailingStation,
                elapsedSeconds = seconds(statusFields["elapsed"])
                    ?: seconds(time?.substringBefore(':')),
                durationSeconds = seconds(statusFields["duration"])
                    ?: seconds(time?.substringAfter(':')),
                audioFormat = audioFormat(statusFields["audio"]),
            )
        }

        /** MPD reports `audio: rate:bits:channels`, e.g. `44100:24:2` or `44100:f:2`. */
        private fun audioFormat(audio: String?): String {
            val parts = audio?.split(':').orEmpty()
            val rate = parts.getOrNull(0)?.toIntOrNull()?.takeIf { it > 0 }
            val format = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
            val bits = when (format) {
                "f" -> 32
                "d" -> 64
                else -> format.toIntOrNull()?.takeIf { it > 0 }
            }
            return if (rate == null || bits == null) "" else {
                audioBitsRateSummary(bits, rate)
            }
        }

        /**
         * Stream metadata is often HTML-ish: formatting tags (`<b>`, `</i>`,
         * `<br>`) and extra data after `#` (track ids, hashtags, encoder
         * noise). Both only add noise to a plain-text line.
         */
        private fun clean(value: String?): String? =
            value
                ?.replace(MARKUP_TAG, " ")
                ?.substringBefore('#')
                ?.replace(WHITESPACE, " ")
                ?.trim()
                ?.takeIf { it.isNotBlank() }

        /**
         * MPD's `Name` is the station on stream entries. Playlist entries often
         * omit it, but services commonly put the station id in the URL fragment
         * (`...#Radio%20Paradise` or `...#station=...&genre=...`). Fall back to
         * the URL host when neither is there. Local files have no station.
         */
        private fun stationOf(name: String?, file: String?): String? {
            if (!isStream(file)) return null
            return clean(name) ?: stationFromUrl(file) ?: streamHost(file)
        }

        private fun stationFromUrl(file: String?): String? {
            val fragment = file?.substringAfterLast('#', "").orEmpty()
            if (fragment.isBlank()) return null

            val fields = fragment.split('&', ';').mapNotNull { field ->
                val separator = field.indexOf('=')
                if (separator <= 0) {
                    null
                } else {
                    field.substring(0, separator).lowercase() to field.substring(separator + 1)
                }
            }
            // Prefer an explicit station-style key; otherwise the first value.
            val raw = fields.firstOrNull { it.first in STATION_KEYS }?.second
                ?: fields.firstOrNull()?.second
                ?: fragment
            return clean(
                runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            )
        }

        private fun isStream(file: String?): Boolean =
            file != null &&
                (file.startsWith("http://", ignoreCase = true) ||
                    file.startsWith("https://", ignoreCase = true))

        private fun streamHost(file: String?): String? = runCatching {
            URI(file).host?.takeIf { it.isNotBlank() }
        }.getOrNull()

        /** Fragment keys that carry a station rather than unrelated metadata. */
        private val STATION_KEYS = setOf("station", "name", "id", "title", "icy-name", "icy_name", "stream")

        private val MARKUP_TAG = Regex("<[^>]*>")
        private val WHITESPACE = Regex("\\s+")

        private fun songFileName(path: String?): String? =
            path?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }

        private fun seconds(value: String?): Int? =
            value?.toDoubleOrNull()?.toInt()?.takeIf { it >= 0 }

        private fun clock(seconds: Int): String {
            val hours = seconds / 3600
            val minutes = (seconds % 3600) / 60
            val secs = seconds % 60
            return if (hours > 0) {
                String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, secs)
            } else {
                String.format(Locale.ROOT, "%d:%02d", minutes, secs)
            }
        }
    }
}
