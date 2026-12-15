package com.whatamesss.pulsempd.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

private const val TAG = "RemoteKeyService"

/**
 * Optional global key filter for TV firmwares that send remote transport keys
 * only to the foreground window. It only consumes transport keys while the
 * server is running and the main screen is in the background; every other key
 * is left alone.
 */
class RemoteKeyAccessibilityService : AccessibilityService() {
    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "accessibility key filter created")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "accessibility key filter bound")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    public override fun onKeyEvent(event: KeyEvent): Boolean = RemoteKeyHandler.handle(event)

    override fun onUnbind(intent: Intent?): Boolean {
        Log.i(TAG, "accessibility key filter unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Log.i(TAG, "accessibility key filter destroyed")
        super.onDestroy()
    }
}
