package com.whatamesss.pulsempd.service

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.whatamesss.pulsempd.mpd.MpdPlayback

private const val TAG = "RemoteKeyService"

/**
 * Optional global key filter for TV firmwares that send remote transport keys
 * only to the foreground window. It only consumes transport keys while the
 * server is running and the main screen is in the background; every other key
 * is left alone.
 */
class RemoteKeyAccessibilityService : AccessibilityService() {
    private val pressedKeys = mutableSetOf<Int>()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    public override fun onKeyEvent(event: KeyEvent): Boolean {
        val command = MpdPlayback.commandFor(event.keyCode) ?: return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> handleDown(event, command)
            KeyEvent.ACTION_UP -> handleUp(event.keyCode, command)
            else -> false
        }
    }

    private fun handleDown(event: KeyEvent, command: MpdPlayback.Command): Boolean {
        if (event.repeatCount > 0) return pressedKeys.contains(event.keyCode)
        val handled = RemoteKeyDispatcher.dispatchBackground(command)
        if (handled) {
            pressedKeys.add(event.keyCode)
            Log.i(TAG, "background remote ${KeyEvent.keyCodeToString(event.keyCode)}")
        }
        return handled
    }

    private fun handleUp(keyCode: Int, command: MpdPlayback.Command): Boolean {
        if (pressedKeys.remove(keyCode)) return true
        // Some remotes send only the up event.
        val handled = RemoteKeyDispatcher.dispatchBackground(command)
        if (handled) Log.i(TAG, "background remote ${KeyEvent.keyCodeToString(keyCode)}")
        return handled
    }
}
