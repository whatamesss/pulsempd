package com.whatamesss.pulsempd.mpd

import java.io.BufferedReader
import java.io.BufferedWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Minimal MPD control client. Speaks the MPD protocol directly instead of
 * pulling in libmpdclient: greeting, `outputs` to resolve a name to an id,
 * then `enableoutput`/`disableoutput`. `status` and `currentsong` feed the
 * now-playing line on the main screen.
 */
object MpdClient {

    private const val CONNECT_TIMEOUT_MS = 1_000
    private const val READ_TIMEOUT_MS    = 1_000

    fun setOutputEnabled(config: MpdPreferences.Config, enabled: Boolean): Result<Unit> =
        setOutputEnabled(config.host, config.port, config.outputName, enabled)

    fun setOutputEnabled(
        host: String,
        port: Int,
        outputName: String,
        enabled: Boolean,
    ): Result<Unit> = runCatching {
        withConnection(host, port) { reader, writer ->
            val outputId = findOutputId(reader, writer, outputName)
            val command = if (enabled) "enableoutput" else "disableoutput"
            writer.write("$command $outputId\n")
            writer.flush()

            val reply = reader.readLine()
            check(reply == "OK") { "MPD rejected $command: $reply" }
        }
    }

    /** Reads what MPD is currently playing, or returns [NowPlaying] with "stop". */
    fun nowPlaying(config: MpdPreferences.Config): Result<NowPlaying> =
        nowPlaying(config.host, config.port)

    fun nowPlaying(host: String, port: Int): Result<NowPlaying> = runCatching {
        withConnection(host, port) { reader, writer ->
            val status = query(reader, writer, "status")
            val song = query(reader, writer, "currentsong")
            NowPlaying.from(status, song)
        }
    }

    /** Sends a transport-style command that MPD answers with a bare `OK`. */
    fun sendCommand(config: MpdPreferences.Config, command: String): Result<Unit> =
        sendCommand(config.host, config.port, command)

    fun sendCommand(host: String, port: Int, command: String): Result<Unit> = runCatching {
        withConnection(host, port) { reader, writer ->
            writer.write("$command\n")
            writer.flush()

            val reply = reader.readLine()
            check(reply == "OK") { "MPD rejected $command: $reply" }
        }
    }

    private fun <T> withConnection(
        host: String,
        port: Int,
        block: (BufferedReader, BufferedWriter) -> T,
    ): T = Socket().use { socket ->
        socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        socket.soTimeout = READ_TIMEOUT_MS

        val reader = socket.getInputStream().bufferedReader()
        val writer = socket.getOutputStream().bufferedWriter()

        val greeting = reader.readLine()
        require(greeting != null && greeting.startsWith("OK MPD")) {
            "Not an MPD server: $greeting"
        }
        block(reader, writer)
    }

    /**
     * Sends a command and returns its `key: value` reply with lower-case keys.
     * MPD terminates every reply with `OK` or an `ACK` error line.
     */
    private fun query(
        reader: BufferedReader,
        writer: BufferedWriter,
        command: String,
    ): Map<String, String> {
        writer.write("$command\n")
        writer.flush()

        val values = mutableMapOf<String, String>()
        while (true) {
            val line = reader.readLine() ?: error("MPD closed the connection")
            when {
                line == "OK" -> break
                line.startsWith("ACK ") -> error("MPD: $line")
                else -> {
                    val separator = line.indexOf(": ")
                    if (separator > 0) {
                        values[line.substring(0, separator).lowercase()] =
                            line.substring(separator + 2)
                    }
                }
            }
        }
        return values
    }

    private fun findOutputId(
        reader: BufferedReader,
        writer: BufferedWriter,
        outputName: String,
    ): Int {
        writer.write("outputs\n")
        writer.flush()

        var currentId: Int? = null
        var matchedId: Int? = null
        while (true) {
            val line = reader.readLine() ?: error("MPD closed the connection")
            when {
                line == "OK" -> break
                line.startsWith("ACK ") -> error("MPD: $line")
                line.startsWith("outputid: ") ->
                    currentId = line.removePrefix("outputid: ").trim().toIntOrNull()
                line.startsWith("outputname: ") -> {
                    val name = line.removePrefix("outputname: ").trim()
                    if (name == outputName) matchedId = currentId
                }
            }
        }
        return matchedId ?: error("MPD output '$outputName' not found")
    }
}
