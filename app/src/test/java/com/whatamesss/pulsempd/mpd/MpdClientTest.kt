package com.whatamesss.pulsempd.mpd

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class MpdClientTest {

    @Test
    fun disablesOutputByName() = withFakeMpd { port, commands ->
        val result = MpdClient.setOutputEnabled("127.0.0.1", port, "Android", false)

        assertTrue(result.exceptionOrNull()?.toString(), result.isSuccess)
        assertEquals("disableoutput 1", commands.last())
    }

    @Test
    fun enablesOutputByName() = withFakeMpd { port, commands ->
        val result = MpdClient.setOutputEnabled("127.0.0.1", port, "Android", true)

        assertTrue(result.exceptionOrNull()?.toString(), result.isSuccess)
        assertEquals("enableoutput 1", commands.last())
    }

    @Test
    fun unknownOutputFails() = withFakeMpd { port, commands ->
        val result = MpdClient.setOutputEnabled("127.0.0.1", port, "Missing", false)

        assertTrue(result.isFailure)
        assertEquals(listOf("outputs"), commands.toList())
    }

    @Test
    fun readsOutputEnabledState() = withFakeMpd { port, _ ->
        // The output list is parsed from the fake MPD server.
        assertTrue(MpdClient.isOutputEnabled("127.0.0.1", port, "Speakers").getOrThrow())
        assertFalse(MpdClient.isOutputEnabled("127.0.0.1", port, "Android").getOrThrow())
    }

    @Test
    fun nowPlayingReadsStatusAndCurrentSong() = withFakeMpd { port, _ ->
        val result = MpdClient.nowPlaying("127.0.0.1", port)

        val nowPlaying = result.getOrThrow()
        assertEquals(NowPlaying.State.PLAY, nowPlaying.state)
        assertEquals("Song", nowPlaying.title)
        assertEquals("Artist", nowPlaying.artist)
        assertEquals(12, nowPlaying.elapsedSeconds)
        assertEquals(200, nowPlaying.durationSeconds)
        assertEquals("24:44.1k", nowPlaying.audioFormat)
        assertEquals("Playing  Song — Artist   0:12 / 3:20", nowPlaying.displayText())
    }

    @Test
    fun transportCommandsAreSent() = withFakeMpd { port, commands ->
        val config = MpdPreferences.Config("127.0.0.1", port, "Android")

        assertTrue(MpdPlayback.play(config).isSuccess)
        assertTrue(MpdPlayback.pause(config).isSuccess)
        assertTrue(MpdPlayback.stop(config).isSuccess)
        assertTrue(MpdPlayback.next(config).isSuccess)
        assertTrue(MpdPlayback.previous(config).isSuccess)

        assertEquals(
            listOf("play", "pause 1", "stop", "next", "previous"),
            commands.toList()
        )
    }

    @Test
    fun playPauseTogglesToStopWhenPlaying() = withFakeMpd { port, commands ->
        val config = MpdPreferences.Config("127.0.0.1", port, "Android")

        assertTrue(MpdPlayback.togglePlayStop(config).isSuccess)

        assertEquals(listOf("status", "currentsong", "stop"), commands.toList())
    }

    @Test
    fun playPauseTogglesToPlayWhenStopped() = withFakeMpd(state = "stop") { port, commands ->
        val config = MpdPreferences.Config("127.0.0.1", port, "Android")

        assertTrue(MpdPlayback.togglePlayStop(config).isSuccess)

        assertEquals(listOf("status", "currentsong", "play"), commands.toList())
    }

    @Test
    fun mediaKeysMapToTransportCommands() {
        assertEquals(
            MpdPlayback.Command.TOGGLE,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_MEDIA_PLAY)
        )
        assertEquals(
            MpdPlayback.Command.TOGGLE,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        )
        assertEquals(
            MpdPlayback.Command.PAUSE,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_MEDIA_PAUSE)
        )
        assertEquals(MpdPlayback.Command.STOP, MpdPlayback.commandFor(KeyEvent.KEYCODE_MEDIA_STOP))
        assertEquals(
            MpdPlayback.Command.NEXT,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        )
        assertEquals(MpdPlayback.Command.NEXT, MpdPlayback.commandFor(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(
            MpdPlayback.Command.NEXT,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_CHANNEL_UP)
        )
        assertEquals(
            MpdPlayback.Command.NEXT,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_PAGE_UP)
        )
        assertEquals(
            MpdPlayback.Command.PREVIOUS,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_MEDIA_REWIND)
        )
        assertEquals(
            MpdPlayback.Command.PREVIOUS,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        )
        assertEquals(
            MpdPlayback.Command.PREVIOUS,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_CHANNEL_DOWN)
        )
        assertEquals(
            MpdPlayback.Command.PREVIOUS,
            MpdPlayback.commandFor(KeyEvent.KEYCODE_PAGE_DOWN)
        )
        assertNull(MpdPlayback.commandFor(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun hisenseTimeshiftKeyMapsToToggle() {
        assertEquals(
            MpdPlayback.Command.TOGGLE,
            MpdPlayback.commandFor(298, timeshiftKeyCode = 298, keyCodeName = "KEYCODE_TIMESHIFT"),
        )
        assertEquals(
            MpdPlayback.Command.TOGGLE,
            MpdPlayback.commandFor(
                298,
                timeshiftKeyCode = -1,
                keyCodeName = "KEYCODE_TIMESHIFT",
            ),
        )
        assertNull(
            MpdPlayback.commandFor(
                298,
                timeshiftKeyCode = -1,
                keyCodeName = "KEYCODE_FEATURED_APP_2",
            )
        )
    }

    private fun withFakeMpd(
        state: String = "play",
        block: (Int, CopyOnWriteArrayList<String>) -> Unit,
    ) {
        val server = ServerSocket(0)
        val commands = CopyOnWriteArrayList<String>()
        val worker = thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: return@thread
                runCatching { socket.use { serve(it, commands, state) } }
            }
        }
        try {
            block(server.localPort, commands)
        } finally {
            server.close()
            worker.join(10_000)
        }
    }

    private fun serve(socket: Socket, commands: MutableList<String>, state: String) {
        val reader = socket.getInputStream().bufferedReader()
        val writer = socket.getOutputStream().bufferedWriter()
        writer.write("OK MPD 0.23.5\n")
        writer.flush()

        while (true) {
            val line = reader.readLine() ?: return
            commands.add(line)
            val reply = replyFor(line, state) ?: continue
            writer.write(reply)
            writer.flush()
        }
    }

    private fun replyFor(line: String, state: String): String? = when {
        line == "outputs" ->
            "outputid: 0\n" +
                "outputname: Speakers\n" +
                "outputenabled: 1\n" +
                "outputid: 1\n" +
                "outputname: Android\n" +
                "outputenabled: 0\n" +
                "OK\n"
        line.startsWith("enableoutput") || line.startsWith("disableoutput") -> "OK\n"
        line in TRANSPORT_COMMANDS -> "OK\n"
        line == "status" ->
            "volume: 100\n" +
                "state: $state\n" +
                "song: 0\n" +
                "time: 12:200\n" +
                "elapsed: 12.345\n" +
                "duration: 200.000\n" +
                "audio: 44100:24:2\n" +
                "OK\n"
        line == "currentsong" ->
            "file: music/song.flac\n" +
                "Artist: Artist\n" +
                "Album: Album\n" +
                "Title: Song\n" +
                "OK\n"
        else -> null
    }

    private companion object {
        val TRANSPORT_COMMANDS = setOf("play", "pause", "pause 1", "stop", "next", "previous")
    }
}
