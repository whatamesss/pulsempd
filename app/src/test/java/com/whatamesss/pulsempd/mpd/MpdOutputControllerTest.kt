package com.whatamesss.pulsempd.mpd

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class MpdOutputControllerTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun retriesEnableAfterInitialFailure() {
        FakeMpdServer(failFirstOutputs = true).use { mpd ->
            saveConfig(mpd)
            MpdOutputController(context).enable()

            mpd.awaitCommand("enableoutput 1")
        }
    }

    @Test
    fun disableBlockingStopsOutput() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val controller = MpdOutputController(context)
            controller.enable()
            mpd.awaitCommand("enableoutput 1")

            controller.disableBlocking()

            assertTrue("commands=${mpd.commands}", "disableoutput 1" in mpd.commands)
        }
    }

    @Test
    fun disableBlockingStillRunsWhenEnableNeverSucceeded() {
        FakeMpdServer(failFirstOutputs = true).use { mpd ->
            saveConfig(mpd)
            val controller = MpdOutputController(context)
            controller.enable()
            mpd.awaitCommand("outputs")

            controller.disableBlocking()

            assertTrue("commands=${mpd.commands}", "disableoutput 1" in mpd.commands)
        }
    }

    @Test
    fun asyncDisableStopsOutput() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val controller = MpdOutputController(context)
            controller.enable()
            mpd.awaitCommand("enableoutput 1")

            controller.disable()

            mpd.awaitCommand("disableoutput 1")
        }
    }

    @Test
    fun disableStaleOutputWhenPreviousRunLeftItEnabled() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val previous = MpdOutputController(context)
            previous.enable()
            mpd.awaitCommand("enableoutput 1")

            // A fresh controller behaves like a restarted process.
            MpdOutputController(context).disableStaleOutput()

            mpd.awaitCommand("disableoutput 1")
        }
    }

    @Test
    fun disableKnownOutputStillReachesLastEndpointAfterConfigCleared() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val controller = MpdOutputController(context)
            controller.enable()
            mpd.awaitCommand("enableoutput 1")

            MpdPreferences.save(
                context,
                MpdPreferences.Config("null", MpdPreferences.DEFAULT_PORT, "Android")
            )
            MpdOutputController(context).disableKnownOutput()

            mpd.awaitCommand("disableoutput 1")
        }
    }

    @Test
    fun disableStaleOutputStillReachesLastEndpointAfterConfigCleared() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val controller = MpdOutputController(context)
            controller.enable()
            mpd.awaitCommand("enableoutput 1")

            MpdPreferences.save(
                context,
                MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, "")
            )
            MpdOutputController(context).disableStaleOutput()

            mpd.awaitCommand("disableoutput 1")
        }
    }

    @Test
    fun disableStaleBlockingStopsOutput() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val previous = MpdOutputController(context)
            previous.enable()
            mpd.awaitCommand("enableoutput 1")

            MpdOutputController(context).disableStaleBlocking()

            assertTrue("commands=${mpd.commands}", "disableoutput 1" in mpd.commands)
        }
    }

    @Test
    fun disableStaleOutputDoesNothingWhenItWasAlreadyDisabled() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)

            MpdOutputController(context).disableStaleOutput()

            Thread.sleep(300)
            assertTrue(
                "commands=${mpd.commands}",
                mpd.commands.none { it.startsWith("disableoutput") }
            )
        }
    }

    @Test
    fun enableWaitsForDefaultsResolvedAfterServerStart() {
        FakeMpdServer().use { mpd ->
            clearPreferences()
            val controller = MpdOutputController(context)
            controller.enable()
            Thread.sleep(300)

            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            MpdPreferences.markDefaultsApplied(context)

            mpd.awaitCommand("enableoutput 1")
            controller.disableBlocking()
        }
    }

    @Test
    fun enableLeavesMpdOffWhenConfigWasClearedAfterDefaults() {
        FakeMpdServer().use { mpd ->
            clearPreferences()
            MpdPreferences.markDefaultsApplied(context)
            val controller = MpdOutputController(context)

            controller.enable()
            Thread.sleep(400)
            controller.disableBlocking()

            assertTrue(
                "commands=${mpd.commands}",
                mpd.commands.none { it.startsWith("enableoutput") }
            )
        }
    }

    @Test
    fun disabledMpdOutputPreferenceLeavesOutputOff() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            MpdOutputPreferences.setEnabled(context, false)
            try {
                val controller = MpdOutputController(context)
                controller.enable()

                Thread.sleep(300)
                assertTrue(
                    "commands=${mpd.commands}",
                    mpd.commands.none { it.startsWith("enableoutput") }
                )
                controller.disableKnownOutput()
            } finally {
                MpdOutputPreferences.setEnabled(context, true)
            }
        }
    }

    @Test
    fun focusSuppressionDisablesAndRestoreEnablesOutput() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val controller = MpdOutputController(context)
            controller.enable()
            mpd.awaitCommand("enableoutput 1")

            controller.suppressForFocus()
            mpd.awaitCommand("disableoutput 1")

            var restored = false
            controller.restoreAfterFocus { restored = true }
            awaitCondition("output was not re-enabled") {
                mpd.commands.count { it == "enableoutput 1" } >= 2
            }
            awaitCondition("restore callback was not invoked") { restored }
        }
    }

    @Test
    fun focusSuppressionWhileStoppedDoesNotBlockNextStart() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val controller = MpdOutputController(context)
            controller.suppressForFocus()
            controller.enable()

            mpd.awaitCommand("enableoutput 1")
        }
    }

    @Test
    fun serverStopClearsFocusSuppressionSoRestartReEnablesOutput() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val controller = MpdOutputController(context)
            controller.enable()
            mpd.awaitCommand("enableoutput 1")

            controller.suppressForFocus()
            mpd.awaitCommand("disableoutput 1")
            controller.disable()

            controller.enable()
            awaitCondition("output was not re-enabled after restart") {
                mpd.commands.count { it == "enableoutput 1" } >= 2
            }
        }
    }

    @Test
    fun remoteDisableClearsOutputPreferenceAndNotifies() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            try {
                var notified = false
                val controller = MpdOutputController(
                    context,
                    onRemoteDisabled = { notified = true },
                    monitorIntervalMs = 50,
                )
                controller.enable()
                mpd.awaitCommand("enableoutput 1")

                mpd.setOutputEnabled(1, false)
                awaitCondition("remote disable did not update preference") {
                    notified && !MpdOutputPreferences.isEnabled(context)
                }

                assertTrue(notified)
                assertFalse(MpdOutputPreferences.isEnabled(context))
                controller.disableBlocking()
            } finally {
                MpdOutputPreferences.setEnabled(context, true)
            }
        }
    }

    @Test
    fun focusSuppressionDoesNotClearOutputPreference() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            var notified = false
            val controller = MpdOutputController(
                context,
                onRemoteDisabled = { notified = true },
                monitorIntervalMs = 50,
            )
            controller.enable()
            mpd.awaitCommand("enableoutput 1")

            controller.suppressForFocus()
            mpd.awaitCommand("disableoutput 1")
            Thread.sleep(200)

            assertTrue(MpdOutputPreferences.isEnabled(context))
            assertFalse(notified)
            controller.disableBlocking()
        }
    }

    @Test
    fun stoppingServerWhileFocusSuppressedIsNotUndoneByFocusRestore() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            val controller = MpdOutputController(context)
            controller.enable()
            mpd.awaitCommand("enableoutput 1")

            controller.suppressForFocus()
            mpd.awaitCommand("disableoutput 1")
            controller.disableBlocking()
            controller.restoreAfterFocus()

            Thread.sleep(400)
            assertEquals(1, mpd.commands.count { it == "enableoutput 1" })
        }
    }

    @Test
    fun staleMonitorDoesNotDisableOutputAfterQuickReenable() {
        FakeMpdServer().use { mpd ->
            saveConfig(mpd)
            var notified = false
            val controller = MpdOutputController(
                context,
                onRemoteDisabled = { notified = true },
                monitorIntervalMs = 300,
            )
            val outputsSeen = AtomicInteger(0)
            val firstMonitorIn = CountDownLatch(1)
            val enableWaiting = CountDownLatch(1)
            val releaseMonitor = CountDownLatch(1)
            val releaseEnable = CountDownLatch(1)
            mpd.outputsHook = {
                when (outputsSeen.incrementAndGet()) {
                    2 -> {
                        firstMonitorIn.countDown()
                        releaseMonitor.await()
                    }
                    4 -> {
                        enableWaiting.countDown()
                        releaseEnable.await()
                    }
                }
            }
            try {
                controller.enable()
                mpd.awaitCommand("enableoutput 1")
                mpd.setOutputEnabled(1, false)
                assertTrue("monitor did not query outputs", firstMonitorIn.await(5, TimeUnit.SECONDS))

                controller.disableKnownOutput()
                controller.enable()
                assertTrue("reenable did not reach outputs", enableWaiting.await(5, TimeUnit.SECONDS))

                releaseMonitor.countDown()
                Thread.sleep(200)
                releaseEnable.countDown()

                awaitCondition("output was not re-enabled") {
                    mpd.commands.count { it == "enableoutput 1" } >= 2
                }
                assertTrue(MpdOutputPreferences.isEnabled(context))
                assertFalse(notified)
            } finally {
                releaseMonitor.countDown()
                releaseEnable.countDown()
                controller.disableBlocking()
            }
        }
    }

    private fun awaitCondition(message: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError(message)
    }

    private fun clearPreferences() {
        context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun saveConfig(mpd: FakeMpdServer) {
        MpdPreferences.save(
            context,
            MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
        )
        MpdOutputPreferences.setEnabled(context, true)
    }
}
