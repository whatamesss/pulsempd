package com.whatamesss.pulsempd.ui

import androidx.lifecycle.LifecycleCoroutineScope
import com.whatamesss.pulsempd.mpd.NetworkNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Replaces IP addresses with their host-only reverse-DNS name when known. */
object HostNames {

    private val resolvedHosts = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Verified host already resolved for [ip], if any. */
    fun cachedHost(ip: String): String? = resolvedHosts[ip]

    internal fun cacheHost(ip: String, host: String) {
        resolvedHosts[ip] = host
    }

    internal fun clearCacheForTests() {
        resolvedHosts.clear()
    }

    fun resolve(
        scope: LifecycleCoroutineScope,
        ip: String,
        preferredHost: String?,
        apply: (String) -> Unit,
    ) {
        scope.launch {
            val host = withContext(Dispatchers.IO) {
                NetworkNames.hostName(ip, preferredHost)
            }
            if (host != null) {
                cacheHost(ip, host)
                apply(host)
            }
        }
    }

    /** Looks up this device's LAN IPv4 address off the main thread. */
    fun localIpv4(scope: LifecycleCoroutineScope, apply: (String?) -> Unit) {
        scope.launch {
            val ip = withContext(Dispatchers.IO) { NetworkNames.localIpv4() }
            apply(ip)
        }
    }
}
