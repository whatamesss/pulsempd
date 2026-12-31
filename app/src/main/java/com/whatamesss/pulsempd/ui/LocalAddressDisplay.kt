package com.whatamesss.pulsempd.ui

import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope

/**
 * Renders the address clients use to reach this device. It prefers a verified
 * LAN host name (one that forward-resolves back to the LAN address) over the
 * IP address, never the Android device name, and appends the local port. A
 * token discards stale host-name lookups when the state changes before they
 * finish.
 */
class LocalAddressDisplay(
    private val scope: LifecycleCoroutineScope,
    private val text: TextView,
    private val preferredHost: () -> String?,
    private val savedPort: () -> Int,
) {

    private var token = 0

    /** Shows the host name, or [ip]:[port] when no verified name is known. */
    fun show(ip: String?, port: Int) {
        val current = ++token
        if (ip.isNullOrBlank() || ip == "0.0.0.0") {
            text.text = "—"
            return
        }
        val cached = HostNames.cachedHost(ip)
        text.text = "${cached ?: ip}:$port"
        HostNames.resolve(scope, ip, preferredHost()) { host ->
            if (current == token) text.text = "$host:$port"
        }
    }

    /**
     * Shows the address clients would use even before the server starts, so
     * the line is not blank while the server is stopped. The LAN lookup runs
     * off the main thread.
     */
    fun showLocal() {
        val current = ++token
        text.text = "—"
        HostNames.localIpv4(scope) { ip ->
            if (current == token) show(ip, savedPort())
        }
    }

    /** Placeholder while the server socket is being opened. */
    fun showPending() {
        token++
        text.text = "…"
    }

    /** Shows a fixed address such as the active HTTP stream URL. */
    fun showText(value: String) {
        token++
        text.text = value
    }
}
