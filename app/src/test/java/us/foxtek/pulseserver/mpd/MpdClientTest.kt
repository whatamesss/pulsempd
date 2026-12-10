package us.foxtek.pulseserver.mpd

import org.junit.Assert.assertEquals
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
    fun nowPlayingReadsStatusAndCurrentSong() = withFakeMpd { port, _ ->
        val result = MpdClient.nowPlaying("127.0.0.1", port)

        val nowPlaying = result.getOrThrow()
        assertEquals(NowPlaying.State.PLAY, nowPlaying.state)
        assertEquals("Song", nowPlaying.title)
        assertEquals("Artist", nowPlaying.artist)
        assertEquals(12, nowPlaying.elapsedSeconds)
        assertEquals(200, nowPlaying.durationSeconds)
        assertEquals("Playing  Song — Artist   0:12 / 3:20", nowPlaying.displayText())
    }

    private fun withFakeMpd(block: (Int, CopyOnWriteArrayList<String>) -> Unit) {
        ServerSocket(0).use { server ->
            val commands = CopyOnWriteArrayList<String>()
            val worker = thread(isDaemon = true) {
                runCatching { server.accept().use { serve(it, commands) } }
            }

            block(server.localPort, commands)
            worker.join(10_000)
        }
    }

    private fun serve(socket: Socket, commands: MutableList<String>) {
        val reader = socket.getInputStream().bufferedReader()
        val writer = socket.getOutputStream().bufferedWriter()
        writer.write("OK MPD 0.23.5\n")
        writer.flush()

        while (true) {
            val line = reader.readLine() ?: return
            commands.add(line)
            val reply = replyFor(line) ?: continue
            writer.write(reply)
            writer.flush()
        }
    }

    private fun replyFor(line: String): String? = when {
        line == "outputs" ->
            "outputid: 0\n" +
                "outputname: Speakers\n" +
                "outputenabled: 1\n" +
                "outputid: 1\n" +
                "outputname: Android\n" +
                "outputenabled: 0\n" +
                "OK\n"
        line.startsWith("enableoutput") || line.startsWith("disableoutput") -> "OK\n"
        line == "status" ->
            "volume: 100\n" +
                "state: play\n" +
                "song: 0\n" +
                "time: 12:200\n" +
                "elapsed: 12.345\n" +
                "duration: 200.000\n" +
                "OK\n"
        line == "currentsong" ->
            "file: music/song.flac\n" +
                "Artist: Artist\n" +
                "Album: Album\n" +
                "Title: Song\n" +
                "OK\n"
        else -> null
    }
}
