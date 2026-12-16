package com.whatamesss.pulsempd.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.core.content.IntentCompat

/**
 * Fallback for TV firmwares and remotes that broadcast media buttons instead
 * of routing them to the active MediaSession. Registered dynamically by
 * [PulseAudioService] while the service exists, so it is not a package-wide
 * media button receiver. Only runs while the server is listening and the main
 * screen is in the background.
 */
class RemoteButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return
        val event = IntentCompat.getParcelableExtra(
            intent,
            Intent.EXTRA_KEY_EVENT,
            KeyEvent::class.java,
        ) ?: return
        RemoteKeyHandler.handle(event) { command ->
            RemoteKeyDispatcher.dispatchBackground(command, context)
        }
    }
}
