package com.whatamesss.pulsempd.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.whatamesss.pulsempd.mpd.MpdPlayback

private const val TAG = "RemoteKeyService"

/**
 * Optional global key filter for TV firmwares that send remote transport keys
 * only to the foreground window. It only consumes transport keys while the main
 * screen is in the background and MPD is configured, whether or not the
 * PulseAudio server is running; every other key is left alone.
 *
 * This is the only pre-dispatch route for channel keys: Kodi maps channel
 * up/down to Page Up/Page Down and consumes them as navigation, while an
 * Android MediaSession only receives the standard `KEYCODE_MEDIA_*` keys.
 */
class RemoteKeyAccessibilityService : AccessibilityService() {
    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "accessibility key filter created")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val info = serviceInfo
        if (info != null) {
            if (info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS == 0) {
                info.flags = info.flags or
                    AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                serviceInfo = info
            }
            val canFilter = info.capabilities and
                AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS != 0
            Log.i(
                TAG,
                "accessibility key filter bound; key filter=$canFilter flags=0x" +
                    info.flags.toString(16),
            )
        } else {
            Log.i(TAG, "accessibility key filter bound")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    public override fun onKeyEvent(event: KeyEvent): Boolean {
        val mapped = MpdPlayback.commandFor(event.keyCode) != null
        val handled = RemoteKeyHandler.handle(event) { command ->
            RemoteKeyDispatcher.dispatchBackground(command, this)
        }
        if (mapped) logKey(event, handled)
        return handled
    }

    private fun logKey(event: KeyEvent, handled: Boolean) {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return
        Log.i(
            TAG,
            "${KeyEvent.keyCodeToString(event.keyCode)} source=0x" +
                event.source.toString(16) + " handled=$handled",
        )
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Log.i(TAG, "accessibility key filter unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Log.i(TAG, "accessibility key filter destroyed")
        super.onDestroy()
    }
}
