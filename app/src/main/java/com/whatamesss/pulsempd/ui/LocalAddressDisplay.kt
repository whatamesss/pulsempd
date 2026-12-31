package com.whatamesss.pulsempd.ui

import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope

/**
 * Renders the LAN address clients use to reach this device. It prefers a
 * verified host name (one that forward-resolves back to the LAN address) and
 * falls back to the IP address, never to the Android device name. A token
 * discards stale host-name lookups when the state changes before they finish.
 */
class LocalAddressDisplay(
    private val scope: LifecycleCoroutineScope,
    private val text: TextView,
    private val preferredHost: () -> String?,
) {

    private var token = 0

    /**
     * Shows the resolved host name, or the IP address while no verified name
     * is known. The local port is shown in the settings field, so it is not
     * repeated here.
     */
    fun show(ip: String?) {
        val current = ++token
        if (ip.isNullOrBlank() || ip == "0.0.0.0") {
            text.text = "—"
            return
        }
        text.text = HostNames.cachedHost(ip) ?: ip
        HostNames.resolve(scope, ip, preferredHost()) { host ->
            if (current == token) text.text = host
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
            if (current == token) show(ip)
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
