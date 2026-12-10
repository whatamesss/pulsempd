package us.foxtek.pulseserver.mpd

import org.junit.Assert.assertEquals
import org.junit.Test

class NowPlayingTest {

    @Test
    fun playingTrackShowsTitleArtistAndTime() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play", "elapsed" to "12.345", "duration" to "200.000"),
            song = mapOf("Title" to "Song", "Artist" to "Artist"),
        )

        assertEquals(NowPlaying.State.PLAY, nowPlaying.state)
        assertEquals("Playing  Song — Artist   0:12 / 3:20", nowPlaying.displayText())
    }

    @Test
    fun pausedTrackUsesPausePrefix() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "pause", "elapsed" to "12", "duration" to "200"),
            song = mapOf("Title" to "Song", "Artist" to "Artist"),
        )

        assertEquals("Paused  Song — Artist   0:12 / 3:20", nowPlaying.displayText())
    }

    @Test
    fun stoppedHidesTheTrack() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "stop"),
            song = mapOf("Title" to "Old song"),
        )

        assertEquals("Stopped", nowPlaying.displayText())
    }

    @Test
    fun oldTimeFieldIsParsed() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play", "time" to "75:3600"),
            song = mapOf("Title" to "Song", "Artist" to "Artist"),
        )

        assertEquals(75, nowPlaying.elapsedSeconds)
        assertEquals(3600, nowPlaying.durationSeconds)
        assertEquals("Playing  Song — Artist   1:15 / 1:00:00", nowPlaying.displayText())
    }

    @Test
    fun filePathIsTheFallbackTitle() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("file" to "music/Artist - Track.mp3"),
        )

        assertEquals("Artist - Track", nowPlaying.title)
        assertEquals("Playing  Artist - Track", nowPlaying.displayText())
    }

    @Test
    fun missingTagsFallBackToUnknownTrack() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = emptyMap(),
        )

        assertEquals("Playing  Unknown track", nowPlaying.displayText())
    }

    @Test
    fun missingDurationShowsNoTime() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play", "elapsed" to "5.9"),
            song = mapOf("Title" to "Song", "Artist" to "Artist"),
        )

        assertEquals("Playing  Song — Artist", nowPlaying.displayText())
    }

    @Test
    fun liveStreamWithZeroDurationShowsNoTime() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play", "elapsed" to "918", "duration" to "0.000"),
            song = mapOf(
                "file" to "http://stream.example/live",
                "Name" to "Radio Paradise",
                "Title" to "Song",
                "Artist" to "Artist",
            ),
        )

        assertEquals(
            "Playing  Song — Artist   ·   Radio Paradise",
            nowPlaying.displayText()
        )
    }

    @Test
    fun missingElapsedShowsNoTime() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("Title" to "Song"),
        )

        assertEquals("Playing  Song", nowPlaying.displayText())
    }

    @Test
    fun titleAfterHashIsDropped() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("Title" to "Song #some-encoder-noise", "Artist" to "Artist"),
        )

        assertEquals("Playing  Song — Artist", nowPlaying.displayText())
    }

    @Test
    fun artistAlreadyInTitleIsNotRepeated() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("Title" to "Artist - Song", "Artist" to "Artist"),
        )

        assertEquals("Playing  Artist - Song", nowPlaying.displayText())
    }

    @Test
    fun identicalTitleAndArtistIsShownOnce() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("Title" to "Song", "Artist" to "Song"),
        )

        assertEquals("Playing  Song", nowPlaying.displayText())
    }

    @Test
    fun streamStationIsAppended() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play", "elapsed" to "12", "duration" to "200"),
            song = mapOf(
                "file" to "http://stream.example/live",
                "Name" to "Radio Paradise",
                "Title" to "Song",
                "Artist" to "Artist",
            ),
        )

        assertEquals(
            "Playing  Song — Artist   0:12 / 3:20   ·   Radio Paradise",
            nowPlaying.displayText()
        )
    }

    @Test
    fun streamWithoutNameFallsBackToTheHost() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("file" to "https://radio.example:8000/live", "Title" to "Song"),
        )

        assertEquals("Playing  Song   ·   radio.example", nowPlaying.displayText())
    }

    @Test
    fun streamWithoutTitleShowsTheStationOnly() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("file" to "http://stream.example/live", "Name" to "Radio Paradise"),
        )

        assertEquals("Playing  Radio Paradise", nowPlaying.displayText())
    }

    @Test
    fun stationAfterHashIsDropped() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("file" to "http://stream.example/live", "Name" to "Radio #1"),
        )

        assertEquals("Playing  Radio", nowPlaying.displayText())
    }

    @Test
    fun localFilesHaveNoStation() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("file" to "music/song.flac", "Name" to "Some playlist"),
        )

        assertEquals("Playing  Some playlist", nowPlaying.displayText())
    }
}
