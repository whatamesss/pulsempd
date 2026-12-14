package com.whatamesss.pulsempd.mpd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkNamesTest {

    @Test
    fun singleLabelHostTriesHomeArpa() {
        assertEquals(listOf("mpd", "mpd.home.arpa"), NetworkNames.serverCandidates("mpd"))
        assertEquals(listOf("mpd", "mpd.home.arpa"), NetworkNames.serverCandidates(" mpd. "))
    }

    @Test
    fun qualifiedHostIsUsedAsWritten() {
        assertEquals(listOf("mpd.home.arpa"), NetworkNames.serverCandidates("mpd.home.arpa"))
        assertEquals(listOf("192.168.1.5"), NetworkNames.serverCandidates("192.168.1.5"))
        assertEquals(listOf("fe80::1"), NetworkNames.serverCandidates("fe80::1"))
    }

    @Test
    fun blankHostHasNoCandidates() {
        assertTrue(NetworkNames.serverCandidates("  ").isEmpty())
    }

    @Test
    fun loopbackHasNoHostName() {
        assertNull(NetworkNames.hostName("127.0.0.1"))
        assertNull(NetworkNames.hostName("0.0.0.0"))
        assertNull(NetworkNames.hostName(""))
    }

    @Test
    fun reverseNameIsReducedToItsHostPart() {
        assertEquals(
            "pixel",
            NetworkNames.outputName("pixel.home.arpa", "192.168.1.5", "Pixel")
        )
        assertEquals(
            "pixel",
            NetworkNames.outputName("pixel.lan", "192.168.1.5", "Pixel")
        )
        assertEquals(
            "pixel",
            NetworkNames.outputName("Pixel.Home.Arpa", "192.168.1.5", "Pixel")
        )
    }

    @Test
    fun shortReverseNameIsUsedAsTheHost() {
        assertEquals(
            "pixel",
            NetworkNames.outputName("pixel", "192.168.1.5", "Pixel")
        )
    }

    @Test
    fun missingReverseNameFallsBackToDeviceName() {
        assertEquals(
            "pixel-7",
            NetworkNames.outputName("192.168.1.5", "192.168.1.5", "Pixel 7")
        )
        assertEquals(
            "pixel-7",
            NetworkNames.outputName(null, null, "Pixel 7")
        )
        assertEquals(
            "android",
            NetworkNames.outputName("localhost", "192.168.1.5", "!!!")
        )
    }
}
