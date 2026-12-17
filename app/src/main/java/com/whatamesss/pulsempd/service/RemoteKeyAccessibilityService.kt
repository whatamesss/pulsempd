package com.whatamesss.pulsempd.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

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

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilitySession.onServiceConnected(this)
    }

    override fun onDestroy() {
        AccessibilitySession.onServiceDestroyed(this)
        super.onDestroy()
    }

    /** Requests key filtering only while the app session is armed. */
    internal fun armKeyFilter() {
        val info = serviceInfo ?: return
        if (info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS != 0) return
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        serviceInfo = info
    }

    internal fun disarmKeyFilter() {
        val info = serviceInfo ?: return
        if (info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS == 0) return
        info.flags = info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    public override fun onKeyEvent(event: KeyEvent): Boolean =
        RemoteKeyHandler.handle(event) { command ->
            RemoteKeyDispatcher.dispatchBackground(command, this)
        }
}
