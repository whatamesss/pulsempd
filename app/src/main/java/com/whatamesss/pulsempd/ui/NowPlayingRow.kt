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
    var audioFormat: String = ""
        private set

    fun update(state: ServerState) {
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
            }
            job?.isActive == true -> Unit
            else -> startPolling(config)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        audioFormat = ""
    }

    private fun startPolling(config: MpdPreferences.Config) {
        text.text = "…"
        job = scope.launch {
            while (isActive) {
                val result = withContext(Dispatchers.IO) {
                    MpdClient.nowPlaying(config)
                }
                text.text = result.fold(
                    onSuccess = { it.displayText() },
                    onFailure = { "MPD unreachable" },
                )
                audioFormat = result.getOrNull()?.audioFormat.orEmpty()
                onAudioFormat(audioFormat)
                delay(REFRESH_MS)
            }
        }
    }

    private companion object {
        const val REFRESH_MS = 5_000L
    }
}
