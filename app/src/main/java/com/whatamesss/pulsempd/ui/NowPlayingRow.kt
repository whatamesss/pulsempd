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
import com.whatamesss.pulsempd.mpd.MpdClient
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.mpd.NowPlaying
import com.whatamesss.pulsempd.service.ServerState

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
        audioFormat = ""
        row.alpha = 1f
    }

    private fun startPolling(config: MpdPreferences.Config) {
        nowPlaying = null
        text.text = "…"
        row.alpha = 1f
        job = scope.launch {
            while (isActive) {
                val result = withContext(Dispatchers.IO) {
                    MpdClient.nowPlaying(config)
                }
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

    /** Dim the whole row while MPD is playing but this app has no MPD output. */
    private fun applyDim() {
        val connected = serverState is ServerState.Streaming ||
            (serverState as? ServerState.ClientConnected)?.isMpdClient == true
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
