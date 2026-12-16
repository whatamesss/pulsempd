package com.whatamesss.pulsempd.service

import android.content.Context
import android.util.Log
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val TAG = "RemoteKey"

/**
 * Connects the optional accessibility service to the running media session.
 *
 * The activity handles remote keys directly while it is on screen. When it is
 * backgrounded, some TV firmwares still deliver the remote's transport keys
 * only to the focused window instead of routing them through MediaSession.
 * The accessibility key filter calls this dispatcher to forward those keys
 * while the server is listening.
 *
 * The accessibility service can outlive a destroyed [PulseAudioService]
 * instance (and the sticky service can be recreated after it), so when no live
 * service is accepting clients the dispatcher falls back to the durable
 * "server should be running" marker and sends the command straight to MPD.
 * That keeps channel keys from falling through to a foreground Kodi while the
 * service recovers.
 */
internal object RemoteKeyDispatcher {
    @Volatile
    private var service: PulseAudioService? = null

    @Volatile
    private var uiVisible = false

    private val fallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun setUiVisible(visible: Boolean) {
        uiVisible = visible
    }

    fun register(service: PulseAudioService) {
        this.service = service
    }

    fun unregister(service: PulseAudioService) {
        if (this.service === service) this.service = null
    }

    /** Clears process-wide state between tests. */
    internal fun resetForTests() {
        service = null
        uiVisible = false
    }

    /** Returns true when [command] was consumed and sent to MPD. */
    fun dispatchBackground(
        command: MpdPlayback.Command,
        context: Context? = null,
    ): Boolean {
        val current = service ?: return dispatchFallback(command, context)
        val state = current.state
        return when {
            state is ServerState.Running || state is ServerState.ClientConnected ->
                consumeLive(current, command)
            current.uiVisible || uiVisible || state is ServerState.Error -> false
            // The service exists but is not accepting clients yet: fall back
            // to MPD directly while it starts up.
            else -> dispatchFallback(command, context)
        }
    }

    private fun consumeLive(current: PulseAudioService, command: MpdPlayback.Command): Boolean {
        if (current.uiVisible || uiVisible) return false
        current.sendRemoteCommand(command)
        return true
    }

    private fun dispatchFallback(
        command: MpdPlayback.Command,
        context: Context?,
    ): Boolean {
        val appContext = context?.applicationContext
        val config = appContext
            ?.takeIf { !uiVisible && ServerRunState.isWanted(it) }
            ?.let { MpdPreferences.load(it) }
            ?.takeIf { it.isConfigured }
        if (config == null) return false

        Log.i(TAG, "remote $command sent while service is restarting")
        fallbackScope.launch {
            MpdPlayback.perform(config, command)
                .onSuccess { Log.i(TAG, "MPD $command sent") }
                .onFailure { Log.w(TAG, "MPD $command failed", it) }
        }
        return true
    }
}
