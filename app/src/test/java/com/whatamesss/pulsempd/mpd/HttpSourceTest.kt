package com.whatamesss.pulsempd.mpd

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HttpSourceTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun parsesHostWithDefaultAndCustomPorts() {
        assertEquals(HttpSource("mpd", 8000), HttpSource.parse("mpd"))
        assertEquals(HttpSource("mpd", 8000), HttpSource.parse(" mpd:8000 "))
        assertEquals(HttpSource("mpd.home.arpa", 8123), HttpSource.parse("mpd.home.arpa:8123"))
        assertEquals(
            HttpSource("mpd.home.arpa", 8123),
            HttpSource.parse("http://mpd.home.arpa:8123/stream")
        )
        assertEquals(HttpSource("192.168.1.5", 8000), HttpSource.parse("192.168.1.5"))
    }

    @Test
    fun rejectsInvalidSources() {
        assertNull(HttpSource.parse(null))
        assertNull(HttpSource.parse(""))
        assertNull(HttpSource.parse("   "))
        assertNull(HttpSource.parse("mpd:"))
        assertNull(HttpSource.parse("mpd:0"))
        assertNull(HttpSource.parse("mpd:65536"))
        assertNull(HttpSource.parse("mpd:abc"))
        assertNull(HttpSource.parse("https://mpd:8000"))
        assertNull(HttpSource.parse("fe80::1"))
    }

    @Test
    fun sourceBuildsDisplayAndUrl() {
        val source = HttpSource("mpd.home.arpa", 8123)
        assertEquals("mpd.home.arpa:8123", source.display)
        assertEquals("http://mpd.home.arpa:8123", source.url)
        assertEquals("mpd:8000", HttpSource.DEFAULT.display)
        assertEquals("http://mpd:8000", HttpSource.DEFAULT.url)
    }

    @Test
    fun fallsBackToHomeArpaOnlyWhenBareNameDoesNotResolve() {
        val attempted = mutableListOf<String>()
        val result = HttpSource.resolveWith(HttpSource("mpd")) { host, _, _ ->
            attempted += host
            if (host == "mpd") throw UnknownHostException(host)
        }

        assertEquals(HttpSource("mpd.home.arpa", 8000), result)
        assertEquals(listOf("mpd", "mpd.home.arpa"), attempted)
    }

    @Test
    fun resolvedButRefusedHostDoesNotTryHomeArpa() {
        val attempted = mutableListOf<String>()
        val result = HttpSource.resolveWith(HttpSource("mpd")) { host, _, _ ->
            attempted += host
            throw ConnectException("refused")
        }

        assertNull(result)
        assertEquals(listOf("mpd"), attempted)
    }

    @Test
    fun timeoutAfterResolutionDoesNotTryHomeArpa() {
        val attempted = mutableListOf<String>()
        val result = HttpSource.resolveWith(HttpSource("mpd")) { host, _, _ ->
            attempted += host
            throw IOException("timed out")
        }

        assertNull(result)
        assertEquals(listOf("mpd"), attempted)
    }

    @Test
    fun qualifiedHostDoesNotGetHomeArpaFallback() {
        val attempted = mutableListOf<String>()
        val result = HttpSource.resolveWith(HttpSource("mpd.home.arpa")) { host, _, _ ->
            attempted += host
            throw UnknownHostException(host)
        }

        assertNull(result)
        assertEquals(listOf("mpd.home.arpa"), attempted)
    }

    @Test
    fun usesConfiguredPortWhenResolving() {
        var connectedPort = 0
        val result = HttpSource.resolveWith(HttpSource("mpd", 8123)) { _, port, _ ->
            connectedPort = port
        }

        assertEquals(8123, connectedPort)
        assertEquals("mpd", result?.host)
    }

    @Test
    fun preferencesDefaultToMpd8000AndPersist() {
        assertEquals(HttpSource.DEFAULT, HttpSourcePreferences.load(context))

        HttpSourcePreferences.save(context, HttpSource("mpd.home.arpa", 8123))

        assertEquals(HttpSource("mpd.home.arpa", 8123), HttpSourcePreferences.load(context))
        assertTrue(HttpSourcePreferences.load(context).display == "mpd.home.arpa:8123")
    }
}
