package us.foxtek.pulseserver.mpd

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
    val elapsedSeconds: Int?,
    val durationSeconds: Int?,
) {
    enum class State { PLAY, PAUSE, STOP }

    /** e.g. `Playing  Song — Artist   1:23 / 3:45`, or `Stopped`. */
    fun displayText(): String {
        if (state == State.STOP) return "Stopped"

        val track = listOfNotNull(
            title?.takeIf { it.isNotBlank() },
            artist?.takeIf { it.isNotBlank() },
        ).joinToString(" — ").ifBlank { "Unknown track" }

        val prefix = if (state == State.PAUSE) "Paused" else "Playing"
        val times = timeText()
        return buildString {
            append(prefix).append("  ").append(track)
            if (times != null) append("   ").append(times)
        }
    }

    private fun timeText(): String? {
        val elapsed = elapsedSeconds ?: return null
        val duration = durationSeconds
        return if (duration != null) "${clock(elapsed)} / ${clock(duration)}" else clock(elapsed)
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
            return NowPlaying(
                state = state,
                title = song["title"] ?: song["name"] ?: songFileName(song["file"]),
                artist = song["artist"],
                elapsedSeconds = seconds(status["elapsed"])
                    ?: seconds(time?.substringBefore(':')),
                durationSeconds = seconds(status["duration"])
                    ?: seconds(time?.substringAfter(':')),
            )
        }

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
