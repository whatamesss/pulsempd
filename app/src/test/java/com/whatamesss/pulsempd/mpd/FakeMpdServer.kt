package com.whatamesss.pulsempd.mpd

import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A tiny in-process MPD server for tests. It answers the greeting, `outputs`,
 * `enableoutput`, and `disableoutput`, and records every command it receives.
 * Set [failFirstOutputs] to make the first connection behave like an MPD host
 * that is not ready yet.
 */
class FakeMpdServer(private val failFirstOutputs: Boolean = false) : AutoCloseable {
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort
    val commands = CopyOnWriteArrayList<String>()

    @Volatile
    var playbackState: String = "play"

    @Volatile
    var audio: String? = "44100:24:2"

    /** Called after the `outputs` reply is built, before it is sent. */
    @Volatile
    var outputsHook: (() -> Unit)? = null

    private val enabledOutputs = ConcurrentHashMap<Int, Boolean>().apply {
        put(0, true)
        put(1, false)
    }

    fun setOutputEnabled(id: Int, enabled: Boolean) {
        enabledOutputs[id] = enabled
    }
    private val worker = thread(isDaemon = true) {
        var connections = 0
        while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            connections++
            val failOutputs = failFirstOutputs && connections == 1
            thread(isDaemon = true) {
                runCatching {
                    socket.use { serve(it, failOutputs) }
                }
            }
        }
    }

    fun awaitCommand(command: String, timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && command !in commands) {
            Thread.sleep(50)
        }
        check(command in commands) { "Never received '$command'; commands=$commands" }
    }

    private fun serve(socket: Socket, failOutputs: Boolean) {
        val reader = socket.getInputStream().bufferedReader()
        val writer = socket.getOutputStream().bufferedWriter()
        writer.write("OK MPD 0.23.5\n")
        writer.flush()

        while (true) {
            val line = reader.readLine() ?: return
            commands.add(line)
            if (line == "outputs" && failOutputs) {
                // Simulates the host/network not being ready yet.
                writer.write("ACK [5@0] {outputs} unknown command\n")
                writer.flush()
                return
            }
            val reply = replyFor(line) ?: continue
            if (line == "outputs") outputsHook?.invoke()
            writer.write(reply)
            writer.flush()
        }
    }

    private fun replyFor(line: String): String? = when {
        line == "outputs" -> buildString {
            append("outputid: 0\n")
            append("outputname: Speakers\n")
            append("outputenabled: ${if (enabledOutputs[0] == true) 1 else 0}\n")
            append("outputid: 1\n")
            append("outputname: Android\n")
            append("outputenabled: ${if (enabledOutputs[1] == true) 1 else 0}\n")
            append("OK\n")
        }
        line.startsWith("enableoutput") || line.startsWith("disableoutput") -> {
            val enable = line.startsWith("enableoutput")
            val prefix = if (enable) "enableoutput" else "disableoutput"
            line.removePrefix(prefix).trim().toIntOrNull()?.let { enabledOutputs[it] = enable }
            "OK\n"
        }
        line in TRANSPORT_COMMANDS -> "OK\n"
        line == "status" -> buildString {
            append("state: $playbackState\n")
            audio?.let { append("audio: $it\n") }
            append("OK\n")
        }
        line == "currentsong" -> "Title: Song\nArtist: Artist\nOK\n"
        else -> null
    }

    override fun close() {
        server.close()
        worker.join(5_000)
    }

    private companion object {
        val TRANSPORT_COMMANDS = setOf("play", "pause", "pause 1", "stop", "next", "previous")
    }
}
