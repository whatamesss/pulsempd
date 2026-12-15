package com.whatamesss.pulsempd.service

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Optional global key filter for TV firmwares that send remote transport keys
 * only to the foreground window. It only consumes transport keys while the
 * server is running and the main screen is in the background; every other key
 * is left alone.
 */
class RemoteKeyAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    public override fun onKeyEvent(event: KeyEvent): Boolean = RemoteKeyHandler.handle(event)
}
