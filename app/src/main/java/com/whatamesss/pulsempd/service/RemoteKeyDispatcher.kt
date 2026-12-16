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
 * while the app is alive and MPD is configured, even if the PulseAudio server
 * is stopped. When the service is destroyed, remote control is released.
 *
 * The accessibility service can outlive a destroyed [PulseAudioService]
 * instance (and the sticky service can be recreated after it), so while the
 * durable "server should be running" marker is set the dispatcher falls back
 * to sending the command straight to MPD. That keeps channel keys from falling
 * through to a foreground Kodi while the service recovers.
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
        return consumeLive(current, command)
    }

    private fun consumeLive(current: PulseAudioService, command: MpdPlayback.Command): Boolean =
        when {
            current.uiVisible || uiVisible -> {
                Log.d(TAG, "left $command for foreground: app visible")
                false
            }
            !isConfigured(current) -> {
                Log.d(TAG, "left $command for foreground: MPD not configured")
                false
            }
            else -> {
                current.sendRemoteCommand(command)
                true
            }
        }

    private fun dispatchFallback(
        command: MpdPlayback.Command,
        context: Context?,
    ): Boolean {
        val appContext = context?.applicationContext
        val active = appContext != null && !uiVisible && ServerRunState.isWanted(appContext)
        val config = if (active) loadConfig(appContext!!) else null
        if (config == null) {
            val reason = if (active) "MPD not configured" else "server not active"
            Log.d(TAG, "left $command for foreground: $reason")
            return false
        }

        Log.i(TAG, "remote $command sent while service is restarting")
        fallbackScope.launch {
            MpdPlayback.perform(config, command)
                .onSuccess { Log.i(TAG, "MPD $command sent") }
                .onFailure { Log.w(TAG, "MPD $command failed", it) }
        }
        return true
    }

    private fun isConfigured(context: Context): Boolean = loadConfig(context) != null

    private fun loadConfig(context: Context): MpdPreferences.Config? =
        runCatching { MpdPreferences.load(context) }
            .getOrNull()
            ?.takeIf { it.isConfigured }
}
