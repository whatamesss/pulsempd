package com.whatamesss.pulsempd.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.mpd.MpdOutputController
import com.whatamesss.pulsempd.mpd.MpdOutputPreferences
import com.whatamesss.pulsempd.mpd.MpdOutputState
import com.whatamesss.pulsempd.ui.PortPreferences
import com.whatamesss.pulsempd.ui.StartupPreferences

private const val TAG = "BootReceiver"

/**
 * Starts the server after a reboot when the user enabled "Start at boot", and
 * after an app update when the server was running before it.
 *
 * ACTION_BOOT_COMPLETED is one of the broadcasts that may start a foreground
 * service from the background on Android 12 and later. Some TV firmware still
 * blocks the broadcast for apps it does not list in its own startup manager.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Never arm remote key filtering at boot or after an app update. This
        // also removes a stale accessibility entry left by an unclean
        // shutdown, preserving any other enabled accessibility services.
        AccessibilitySession.onBoot(context)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            MpdOutputPreferences.resetForNewSession(context)
        }
        val shouldStart = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> StartupPreferences.isEnabled(context)
            Intent.ACTION_MY_PACKAGE_REPLACED ->
                // An update kills the process; resume if the user left it running.
                ServerRunState.isWanted(context)
            else -> false
        }
        if (!shouldStart) {
            ServerRunState.markStopped(context)
            disableStaleMpdOutput(context)
            return
        }

        val port = PortPreferences.load(context)
        val start = Intent(context, PulseAudioService::class.java)
            .setAction(PulseAudioService.ACTION_START)
            .putExtra(PulseAudioService.EXTRA_PORT, port)

        runCatching { ContextCompat.startForegroundService(context, start) }
            .onFailure { Log.w(TAG, "Could not start the server", it) }
    }

    /**
     * A hard kill or power loss can leave the MPD output enabled. When the
     * server is not starting at boot no service is created to clean that up,
     * so send the disable command here. The broadcast is held open while a
     * background thread performs the network call.
     */
    private fun disableStaleMpdOutput(context: Context) {
        if (!MpdOutputState.mayBeEnabled(context)) return
        val pending = goAsync()
        Thread {
            runCatching { MpdOutputController(context).disableStaleBlocking() }
                .onFailure { Log.w(TAG, "Stale MPD output cleanup failed", it) }
            pending?.finish()
        }.start()
    }
}
