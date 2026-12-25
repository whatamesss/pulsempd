package com.whatamesss.pulsempd.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioOutputRouterTest {

    private class FakeOutput(
        var current: Int?,
        var available: MutableSet<Int> = mutableSetOf(SPEAKER, SPDIF, USB),
        var setResult: Boolean = true,
        override val isSupported: Boolean = true,
    ) : SystemAudioOutput {
        val setCalls = mutableListOf<Int>()

        override fun currentSink(): Int? = current

        override fun isAvailable(device: Int): Boolean = device in available

        override fun setSink(device: Int): Boolean {
            setCalls += device
            if (!setResult) return false
            current = device
            return true
        }
    }

    private class FakeStore(var previous: Int? = null) : AudioRouteStore {
        override fun loadPreviousSink(): Int? = previous

        override fun savePreviousSink(sink: Int) {
            previous = sink
        }

        override fun clear() {
            previous = null
        }
    }

    @Test
    fun directUsbRoutesToSpdifAndRestoresPreviousSink() {
        val output = FakeOutput(USB)
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = true)
        router.update(directUsbActive = true)

        assertEquals(SPDIF, output.current)
        assertEquals(USB, store.previous)
        assertEquals(listOf(SPDIF), output.setCalls)

        router.update(directUsbActive = false)
        router.update(directUsbActive = false)

        assertEquals(USB, output.current)
        assertNull(store.previous)
        assertEquals(listOf(SPDIF, USB), output.setCalls)
    }

    @Test
    fun alreadyOnSpdifLeavesTheSelectionAlone() {
        val output = FakeOutput(SPDIF)
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = true)
        router.update(directUsbActive = false)

        assertEquals(SPDIF, output.current)
        assertNull(store.previous)
        assertEquals(emptyList<Int>(), output.setCalls)
    }

    @Test
    fun doesNotRouteWhenSpdifIsUnavailable() {
        val output = FakeOutput(USB, available = mutableSetOf(SPEAKER, USB))
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = true)

        assertEquals(USB, output.current)
        assertNull(store.previous)
        assertEquals(emptyList<Int>(), output.setCalls)
    }

    @Test
    fun doesNotRouteWhenCurrentSinkCannotBeRead() {
        val output = FakeOutput(null)
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = true)

        assertNull(output.current)
        assertNull(store.previous)
        assertEquals(emptyList<Int>(), output.setCalls)
    }

    @Test
    fun restoreRecoversPersistedRouteAfterProcessDeath() {
        val output = FakeOutput(SPDIF)
        val store = FakeStore(previous = USB)
        val router = AudioOutputRouter(output, store)

        router.restore()

        assertEquals(USB, output.current)
        assertNull(store.previous)
        assertEquals(listOf(USB), output.setCalls)
    }

    @Test
    fun restoreClearsStaleStateWhenCurrentSinkIsNoLongerSpdif() {
        val output = FakeOutput(SPEAKER)
        val store = FakeStore(previous = USB)
        val router = AudioOutputRouter(output, store)

        router.restore()

        assertEquals(SPEAKER, output.current)
        assertNull(store.previous)
        assertEquals(emptyList<Int>(), output.setCalls)
    }

    @Test
    fun restoreDoesNotOverrideAUserChangeDuringDirectUsb() {
        val output = FakeOutput(USB)
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = true)
        output.current = SPEAKER
        router.update(directUsbActive = false)

        assertEquals(SPEAKER, output.current)
        assertNull(store.previous)
        assertEquals(listOf(SPDIF), output.setCalls)
    }

    @Test
    fun restoreLeavesSpdifWhenPreviousDeviceDisappeared() {
        val output = FakeOutput(SPDIF, available = mutableSetOf(SPDIF, SPEAKER))
        val store = FakeStore(previous = USB)
        val router = AudioOutputRouter(output, store)

        router.restore()

        assertEquals(SPDIF, output.current)
        assertNull(store.previous)
        assertEquals(emptyList<Int>(), output.setCalls)
    }

    @Test
    fun failedRouteClearsOwnershipAndDoesNotRestore() {
        val output = FakeOutput(USB, setResult = false)
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = true)
        router.update(directUsbActive = false)

        assertEquals(USB, output.current)
        assertNull(store.previous)
        assertEquals(listOf(SPDIF), output.setCalls)
    }

    @Test
    fun failedRestoreKeepsStateForRetry() {
        val output = FakeOutput(SPDIF, setResult = false)
        val store = FakeStore(previous = USB)
        val router = AudioOutputRouter(output, store)

        router.restore()
        assertEquals(SPDIF, output.current)
        assertEquals(USB, store.previous)

        output.setResult = true
        router.restore()

        assertEquals(USB, output.current)
        assertNull(store.previous)
        assertEquals(listOf(USB, USB), output.setCalls)
    }

    @Test
    fun restoreWithoutOwnedRouteDoesNothing() {
        val output = FakeOutput(USB)
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.restore()

        assertEquals(USB, output.current)
        assertNull(store.previous)
        assertEquals(emptyList<Int>(), output.setCalls)
    }

    @Test
    fun dacPowerOffSwitchesUsbSelectionBackToSpdif() {
        val output = FakeOutput(USB, available = mutableSetOf(SPEAKER, SPDIF))
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = false)

        assertEquals(SPDIF, output.current)
        assertEquals(listOf(SPDIF), output.setCalls)
        assertNull(store.previous)
    }

    @Test
    fun dacPowerOffWhileRoutingLeavesSpdifSelected() {
        val output = FakeOutput(USB)
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = true)
        output.available.remove(USB)
        router.update(directUsbActive = false)

        assertEquals(SPDIF, output.current)
        assertEquals(listOf(SPDIF), output.setCalls)
        assertNull(store.previous)
    }

    @Test
    fun unsupportedVendorServiceLeavesAudioRoutingAlone() {
        val output = FakeOutput(USB, isSupported = false)
        val store = FakeStore(previous = USB)
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = true)
        router.update(directUsbActive = false)
        router.restore()

        assertEquals(USB, output.current)
        assertEquals(USB, store.previous)
        assertEquals(emptyList<Int>(), output.setCalls)
    }

    @Test
    fun missingUsbDoesNotOverrideSpeakerSelection() {
        val output = FakeOutput(SPEAKER, available = mutableSetOf(SPEAKER, SPDIF))
        val store = FakeStore()
        val router = AudioOutputRouter(output, store)

        router.update(directUsbActive = false)

        assertEquals(SPEAKER, output.current)
        assertEquals(emptyList<Int>(), output.setCalls)
    }

    private companion object {
        const val SPEAKER = -2147483647 // 0x80000001
        const val SPDIF = HS_DEVICE_OUT_SPDIF
        const val USB = -2147483584 // 0x80000040
    }
}
