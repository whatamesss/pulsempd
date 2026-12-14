package com.whatamesss.pulsempd.mpd

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale

/**
 * Host-name helpers for the zero-configuration MPD defaults.
 *
 * A plain LAN name such as `mpd` only resolves when the router advertises a
 * DNS search domain to Android. `home.arpa` is the reserved home-network
 * domain, so single-label names are retried under it.
 */
object NetworkNames {

    const val HOME_DOMAIN = "home.arpa"

    private val NON_LABEL = Regex("[^a-z0-9-]+")

    /** Connection candidates for a configured MPD server field, in order. */
    fun serverCandidates(host: String): List<String> {
        val name = host.trim().trimEnd('.')
        return when {
            name.isEmpty() -> emptyList()
            name.contains('.') || name.contains(':') -> listOf(name)
            else -> listOf(name, "$name.$HOME_DOMAIN")
        }
    }

    /**
     * The MPD output name for this device: just the host part of the
     * reverse-DNS name of its LAN IPv4 address, falling back to the device
     * name.
     */
    fun defaultOutputName(context: Context): String = runCatching {
        val ip = localIpv4()
        val reverse = ip?.let { address ->
            runCatching { InetAddress.getByName(address).canonicalHostName }.getOrNull()
        }
        outputName(reverse, ip, deviceName(context))
    }.getOrDefault("android")

    internal fun outputName(reverse: String?, ip: String?, deviceName: String): String {
        val name = reverse
            ?.trim()
            ?.trimEnd('.')
            ?.takeIf { it.isNotEmpty() && it != ip && !it.equals("localhost", ignoreCase = true) }
        return hostLabel(name ?: deviceName)
    }

    /**
     * Reverse-DNS host label for [address], or null when the resolver has no
     * name for it. Call from a background thread: this performs a PTR lookup.
     */
    fun hostName(address: String): String? {
        val resolvable = address.isNotBlank() &&
            address != "0.0.0.0" &&
            address != "::1" &&
            !address.startsWith("127.")
        val reverse = if (resolvable) {
            runCatching { InetAddress.getByName(address).canonicalHostName }.getOrNull()
        } else {
            null
        }
        val name = reverse
            ?.trim()
            ?.trimEnd('.')
            ?.takeIf {
                it.isNotEmpty() && it != address && !it.equals("localhost", ignoreCase = true)
            }
        return name?.let(::hostLabel)
    }

    /** Just the host part of a DNS name: `pixel.home.arpa` becomes `pixel`. */
    internal fun hostLabel(name: String): String {
        val label = name
            .lowercase(Locale.ROOT)
            .substringBefore('.')
            .replace(NON_LABEL, "-")
            .trim('-')
        return label.ifEmpty { "android" }
    }

    fun localIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces()
            .asSequence()
            .flatMap { it.inetAddresses.asSequence() }
            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
            ?.hostAddress
    }.getOrNull()

    private fun deviceName(context: Context): String =
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: Build.MODEL
}
