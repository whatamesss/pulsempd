package com.whatamesss.pulsempd.audio

import android.os.IBinder

/**
 * Looks up platform binder services through NDK binder without touching the
 * hidden `ServiceManager` API (which is restricted for apps targeting current
 * Android versions). The native library is loaded lazily and returns null on
 * devices without `libbinder_ndk`.
 */
internal object BinderServiceNative {
    @Volatile
    private var libraryLoaded = false

    @Volatile
    private var loadAttempted = false

    @Synchronized
    private fun ensureLoaded(): Boolean {
        if (!loadAttempted) {
            loadAttempted = true
            libraryLoaded = runCatching { System.loadLibrary("pulsempd_usb") }.isSuccess
        }
        return libraryLoaded
    }

    fun getService(name: String): IBinder? {
        if (!ensureLoaded()) return null
        return runCatching { nativeGetService(name) }.getOrNull()
    }

    private external fun nativeGetService(name: String): IBinder?
}
