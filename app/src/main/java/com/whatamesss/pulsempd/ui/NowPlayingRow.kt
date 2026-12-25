package com.whatamesss.pulsempd.ui

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.whatamesss.pulsempd.mpd.HttpSourcePreferences
import com.whatamesss.pulsempd.mpd.MpdClient
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.mpd.NetworkNames
import com.whatamesss.pulsempd.mpd.NowPlaying
import com.whatamesss.pulsempd.service.ServerState
import java.net.InetAddress

/**
 * Drives the "now playing" row on the main screen.
 *
 * The row only exists when MPD is configured, and it polls while the server is
 * listening — that is when this app has the configured MPD output enabled.
 * MPD has no push channel for status changes, so a short timer is the only way
 * to keep the line current.
 */
class NowPlayingRow(
    private val context: Context,
    private val row: View,
    private val text: TextView,
    private val scope: LifecycleCoroutineScope,
    private val onAudioFormat: (String) -> Unit = {},
) {
    private var job: Job? = null
    private var serverState: ServerState = ServerState.Idle
    private var nowPlaying: NowPlaying? = null
    private var streamHostAddresses: Set<String> = emptySet()
    var audioFormat: String = ""
        private set

    fun update(state: ServerState) {
        serverState = state
        val config = MpdPreferences.load(context)
        val listening = state is ServerState.Running ||
            state is ServerState.ClientConnected ||
            state is ServerState.Streaming
        row.isVisible = config.isConfigured

        when {
            !config.isConfigured -> stop()
            !listening -> {
                stop()
                text.text = if (state is ServerState.Starting) "…" else "MPD output off"
                row.alpha = DIMMED_ALPHA
            }
            job?.isActive == true -> applyDim()
            else -> startPolling(config)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        nowPlaying = null
        streamHostAddresses = emptySet()
        audioFormat = ""
        row.alpha = 1f
    }

    private fun startPolling(config: MpdPreferences.Config) {
        nowPlaying = null
        text.text = "…"
        row.alpha = 1f
        job = scope.launch {
            while (isActive) {
                val (result, hosts) = withContext(Dispatchers.IO) {
                    val result = MpdClient.nowPlaying(config)
                    val hosts = streamHostCandidates(config)
                    result to hosts
                }
                streamHostAddresses = hosts
                val current = result.getOrNull()
                nowPlaying = current
                text.text = current?.displayText() ?: "MPD unreachable"
                audioFormat = current?.audioFormat.orEmpty()
                applyDim()
                onAudioFormat(audioFormat)
                delay(REFRESH_MS)
            }
        }
    }

    private fun streamHostCandidates(config: MpdPreferences.Config): Set<String> {
        val hosts = listOf(
            config.host,
            HttpSourcePreferences.load(context).host,
        )
        return hosts.flatMapTo(linkedSetOf()) { NetworkNames.resolvedAddresses(it) }
    }

    private fun matchesStreamHost(clientIp: String): Boolean {
        if (clientIp.isBlank()) return false
        val normalized = runCatching { InetAddress.getByName(clientIp).hostAddress }
            .getOrDefault(clientIp)
        val directHosts = listOf(
            MpdPreferences.load(context).host,
            HttpSourcePreferences.load(context).host,
        )
        return clientIp in streamHostAddresses ||
            normalized in streamHostAddresses ||
            directHosts.any { host ->
                val trimmed = host.trim()
                trimmed.equals(clientIp, ignoreCase = true) ||
                    trimmed.equals(normalized, ignoreCase = true)
            }
    }

    /** Dim the whole row while MPD is playing but this app has no MPD output. */
    private fun applyDim() {
        val client = serverState as? ServerState.ClientConnected
        val connected = serverState is ServerState.Streaming ||
            (client != null && matchesStreamHost(client.ip))
        row.alpha = if (nowPlaying?.state == NowPlaying.State.PLAY && !connected) {
            DIMMED_ALPHA
        } else {
            1f
        }
    }

    private companion object {
        const val REFRESH_MS = 5_000L
        const val DIMMED_ALPHA = 0.45f
    }
}
