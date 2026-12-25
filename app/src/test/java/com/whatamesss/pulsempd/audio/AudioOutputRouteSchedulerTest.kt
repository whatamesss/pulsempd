package com.whatamesss.pulsempd.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AudioOutputRouteSchedulerTest {

    private class FakeOutput(
        var current: Int?,
        var available: MutableSet<Int> = mutableSetOf(SPEAKER, SPDIF, USB),
    ) : SystemAudioOutput {
        val setCalls = mutableListOf<Int>()
        var onCurrentSink: (() -> Unit)? = null

        override fun currentSink(): Int? {
            onCurrentSink?.invoke()
            return current
        }

        override fun isAvailable(device: Int): Boolean = device in available

        override fun setSink(device: Int): Boolean {
            setCalls += device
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
    fun requestUpdateRunsOffCallerThreadAndCoalescesWhileRouteIsBusy() {
        val output = FakeOutput(USB)
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        output.onCurrentSink = {
            entered.countDown()
            assertTrue(unblock.await(5, TimeUnit.SECONDS))
        }
        val store = FakeStore()
        val scheduler = AudioOutputRouteScheduler(
            router = AudioOutputRouter(output, store),
            desiredActive = { true },
        )
        try {
            scheduler.requestUpdate()
            assertTrue("Route update did not run off the caller thread", entered.await(5, TimeUnit.SECONDS))
            // A second callback while the worker is blocked must still return
            // immediately and coalesce into another background pass.
            scheduler.requestUpdate()
            unblock.countDown()
            awaitCondition { output.current == SPDIF && store.previous == USB }
            assertEquals(listOf(SPDIF), output.setCalls)
        } finally {
            unblock.countDown()
            scheduler.shutdown()
        }
    }

    @Test
    fun restoreStaleRecoversPersistedRouteOnWorker() {
        val output = FakeOutput(SPDIF)
        val store = FakeStore(previous = USB)
        val scheduler = AudioOutputRouteScheduler(
            router = AudioOutputRouter(output, store),
            desiredActive = { false },
        )
        try {
            scheduler.restoreStale()
            awaitCondition { output.current == USB && store.previous == null }
            assertEquals(listOf(USB), output.setCalls)
        } finally {
            scheduler.shutdown()
        }
    }

    @Test
    fun releaseRestoresSynchronouslyAndQueuedUpdateCannotUndoIt() {
        val output = FakeOutput(USB)
        var desired = true
        val store = FakeStore()
        val scheduler = AudioOutputRouteScheduler(
            router = AudioOutputRouter(output, store),
            desiredActive = { desired },
        )
        try {
            scheduler.requestUpdate()
            awaitCondition { output.current == SPDIF && store.previous == USB }

            desired = false
            scheduler.release()
            assertEquals(USB, output.current)
            assertNull(store.previous)

            scheduler.requestUpdate()
            Thread.sleep(150)
            assertEquals(USB, output.current)
            assertNull(store.previous)
        } finally {
            scheduler.shutdown()
        }
    }

    private fun awaitCondition(
        message: String = "Condition not reached",
        timeoutMs: Long = 5_000,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError(message)
    }

    private companion object {
        const val SPEAKER = -2147483647
        const val SPDIF = HS_DEVICE_OUT_SPDIF
        const val USB = -2147483584
    }
}
