package com.whatamesss.pulsempd.service

import com.whatamesss.pulsempd.mpd.MpdPlayback

/**
 * Connects the optional accessibility service to the running media session.
 *
 * The activity handles remote keys directly while it is on screen. When it is
 * backgrounded, some TV firmwares still deliver the remote's transport keys
 * only to the focused window instead of routing them through MediaSession.
 * The accessibility key filter calls this dispatcher to forward those keys
 * while the server is listening.
 */
internal object RemoteKeyDispatcher {
    @Volatile
    private var service: PulseAudioService? = null

    fun register(service: PulseAudioService) {
        this.service = service
    }

    fun unregister(service: PulseAudioService) {
        if (this.service === service) this.service = null
    }

    /** Returns true when [command] was consumed and sent to MPD. */
    fun dispatchBackground(command: MpdPlayback.Command): Boolean {
        val current = service ?: return false
        val state = current.state
        val listening = state is ServerState.Running || state is ServerState.ClientConnected
        val handled = !current.uiVisible && listening
        if (handled) current.sendRemoteCommand(command)
        return handled
    }
}
