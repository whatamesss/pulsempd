package com.whatamesss.pulsempd.mpd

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
    fun audioFormatComesFromMpdStatus() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play", "audio" to "44100:24:2"),
            song = emptyMap(),
        )

        assertEquals("24:44.1k", nowPlaying.audioFormat)

        val cd = NowPlaying.from(
            status = mapOf("state" to "play", "audio" to "48000:16:2"),
            song = emptyMap(),
        )
        assertEquals("16:48k", cd.audioFormat)

        val flacFloat = NowPlaying.from(
            status = mapOf("state" to "play", "audio" to "32000:f:2"),
            song = emptyMap(),
        )
        assertEquals("f32:32k", flacFloat.audioFormat)
    }

    @Test
    fun missingOrInvalidAudioFormatIsBlank() {
        assertEquals(
            "",
            NowPlaying.from(status = mapOf("state" to "play"), song = emptyMap()).audioFormat,
        )
        assertEquals(
            "",
            NowPlaying.from(
                status = mapOf("state" to "play", "audio" to "44100:x:2"),
                song = emptyMap(),
            ).audioFormat,
        )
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

    @Test
    fun stationIdFromUrlFragmentWhenNameIsMissing() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("file" to "http://stream.example/live#Radio%20Paradise", "Title" to "Song"),
        )

        assertEquals("Playing  Song   ·   Radio Paradise", nowPlaying.displayText())
    }

    @Test
    fun stationIdFromUrlFragmentWithPlusEncoding() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("file" to "https://radio.example/live#SomaFM+Groove+Salad"),
        )

        assertEquals("Playing  SomaFM Groove Salad", nowPlaying.displayText())
    }

    @Test
    fun stationKeyInUrlFragmentWinsOverOtherMetadata() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf(
                "file" to "http://stream.example/live#bitrate=128&station=Radio%20Paradise&genre=jazz",
                "Title" to "Song",
            ),
        )

        assertEquals("Playing  Song   ·   Radio Paradise", nowPlaying.displayText())
    }

    @Test
    fun nameTagWinsOverUrlFragment() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf(
                "file" to "http://stream.example/live#NotThisOne",
                "Name" to "Radio Paradise",
                "Title" to "Song",
            ),
        )

        assertEquals("Playing  Song   ·   Radio Paradise", nowPlaying.displayText())
    }

    @Test
    fun emptyUrlFragmentFallsBackToTheHost() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("file" to "http://stream.example/live#", "Title" to "Song"),
        )

        assertEquals("Playing  Song   ·   stream.example", nowPlaying.displayText())
    }

    @Test
    fun formattingTagsAreRemovedFromTitleAndArtist() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("Title" to "<b>Song</b>", "Artist" to "<i>Artist</i>"),
        )

        assertEquals("Playing  Song — Artist", nowPlaying.displayText())
    }

    @Test
    fun selfClosingAndAttributeTagsBecomeSpaces() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf(
                "Title" to "Song<br/>Live <span style=\"color:red\">Mix</span>",
            ),
        )

        assertEquals("Playing  Song Live Mix", nowPlaying.displayText())
    }

    @Test
    fun formattingTagsAreRemovedFromStation() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf(
                "file" to "http://stream.example/live",
                "Name" to "<b>Radio</b> Paradise",
            ),
        )

        assertEquals("Playing  Radio Paradise", nowPlaying.displayText())
    }

    @Test
    fun formattingTagsAreRemovedFromUrlFragmentStation() {
        val nowPlaying = NowPlaying.from(
            status = mapOf("state" to "play"),
            song = mapOf("file" to "http://stream.example/live#%3Cb%3ERadio%3C/b%3E%20Paradise"),
        )

        assertEquals("Playing  Radio Paradise", nowPlaying.displayText())
    }
}
