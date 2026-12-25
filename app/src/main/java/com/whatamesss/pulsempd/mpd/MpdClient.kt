package com.whatamesss.pulsempd.mpd

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException

/**
 * Minimal MPD control client. Speaks the MPD protocol directly instead of
 * pulling in libmpdclient: greeting, `outputs` to resolve a name to an id,
 * then `enableoutput`/`disableoutput`. `status` and `currentsong` feed the
 * now-playing line on the main screen.
 */
@Suppress("TooManyFunctions")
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

    /** Reports whether the configured MPD output is currently enabled. */
    fun isOutputEnabled(config: MpdPreferences.Config): Result<Boolean> =
        isOutputEnabled(config.host, config.port, config.outputName)

    fun isOutputEnabled(
        host: String,
        port: Int,
        outputName: String,
    ): Result<Boolean> = runCatching {
        withConnection(host, port) { reader, writer ->
            findOutput(reader, writer, outputName).enabled
        }
    }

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
    ): T = openSocket(host, port).use { socket ->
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
     * Resolves and connects, retrying a single-label host under `home.arpa`
     * when the plain name does not resolve. A refused connection on a name
     * that did resolve is reported as-is instead of trying another host.
     */
    private fun openSocket(host: String, port: Int): Socket {
        var unknownHost: UnknownHostException? = null
        for (candidate in NetworkNames.serverCandidates(host)) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(candidate, port), CONNECT_TIMEOUT_MS)
                return socket
            } catch (e: UnknownHostException) {
                runCatching { socket.close() }
                unknownHost = e
            } catch (e: IOException) {
                runCatching { socket.close() }
                throw e
            }
        }
        throw unknownHost ?: UnknownHostException(host)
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

    private data class OutputInfo(val id: Int, val enabled: Boolean)

    private fun findOutput(
        reader: BufferedReader,
        writer: BufferedWriter,
        outputName: String,
    ): OutputInfo {
        writer.write("outputs\n")
        writer.flush()

        var currentId: Int? = null
        var currentName: String? = null
        var currentEnabled: Boolean? = null
        var matched: OutputInfo? = null
        fun finishOutput() {
            val id = currentId ?: return
            if (currentName == outputName) {
                matched = OutputInfo(id, currentEnabled == true)
            }
        }
        while (true) {
            val line = reader.readLine() ?: error("MPD closed the connection")
            when {
                line == "OK" -> {
                    finishOutput()
                    break
                }
                line.startsWith("ACK ") -> error("MPD: $line")
                line.startsWith("outputid: ") -> {
                    finishOutput()
                    currentId = line.removePrefix("outputid: ").trim().toIntOrNull()
                    currentName = null
                    currentEnabled = null
                }
                line.startsWith("outputname: ") ->
                    currentName = line.removePrefix("outputname: ").trim()
                line.startsWith("outputenabled: ") ->
                    currentEnabled = line.removePrefix("outputenabled: ").trim() == "1"
            }
        }
        return matched ?: error("MPD output '$outputName' not found")
    }

    private fun findOutputId(
        reader: BufferedReader,
        writer: BufferedWriter,
        outputName: String,
    ): Int = findOutput(reader, writer, outputName).id
}
