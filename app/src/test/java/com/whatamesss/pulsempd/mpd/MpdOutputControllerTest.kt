package com.whatamesss.pulsempd.mpd

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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

    private fun saveConfig(mpd: FakeMpdServer) {
        MpdPreferences.save(
            context,
            MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
        )
    }
}
