package us.foxtek.pulseserver.mpd

import java.net.URI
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
            val status = status.mapKeys { it.key.lowercase() }
            val song = song.mapKeys { it.key.lowercase() }
            val state = when (status["state"]?.lowercase()) {
                "play" -> State.PLAY
                "pause" -> State.PAUSE
                else -> State.STOP
            }
            // Older MPD versions report a single "time: elapsed:duration"
            // field instead of separate "elapsed" and "duration" values.
            val time = status["time"]
            val station = stationOf(song["name"], song["file"])
            var title = clean(song["title"])
                ?: if (station == null) clean(song["name"]) ?: songFileName(song["file"]) else null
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
                artist = song["artist"],
                station = trailingStation,
                elapsedSeconds = seconds(status["elapsed"])
                    ?: seconds(time?.substringBefore(':')),
                durationSeconds = seconds(status["duration"])
                    ?: seconds(time?.substringAfter(':')),
            )
        }

        /**
         * Stream titles often carry extra metadata after `#` (track ids,
         * hashtags, encoder noise), which only adds noise to the line.
         */
        private fun clean(value: String?): String? =
            value?.substringBefore('#')?.trim()?.takeIf { it.isNotBlank() }

        /**
         * MPD's `Name` is the station on stream entries; fall back to the URL
         * host when the stream has no name. Local files have no station.
         */
        private fun stationOf(name: String?, file: String?): String? {
            if (!isStream(file)) return null
            return clean(name) ?: streamHost(file)
        }

        private fun isStream(file: String?): Boolean =
            file != null &&
                (file.startsWith("http://", ignoreCase = true) ||
                    file.startsWith("https://", ignoreCase = true))

        private fun streamHost(file: String?): String? = runCatching {
            URI(file).host?.takeIf { it.isNotBlank() }
        }.getOrNull()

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
