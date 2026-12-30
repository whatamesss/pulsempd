package com.whatamesss.pulsempd.service

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import com.whatamesss.pulsempd.mpd.FakeMpdServer
import com.whatamesss.pulsempd.mpd.MpdOutputPreferences
import com.whatamesss.pulsempd.mpd.MpdOutputState
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.ui.PortPreferences
import com.whatamesss.pulsempd.ui.StartupPreferences

@RunWith(RobolectricTestRunner::class)
class BootReceiverTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPreferences() {
        app.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun startsServerWhenEnabled() {
        StartupPreferences.setEnabled(app, true)
        PortPreferences.save(app, 4713)

        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        val started = shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(PulseAudioService.ACTION_START, started.action)
        assertEquals(4713, started.getIntExtra(PulseAudioService.EXTRA_PORT, 0))
    }

    @Test
    fun staysStoppedWhenDisabled() {
        StartupPreferences.setEnabled(app, false)

        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun bootDisabledClearsWantedServerState() {
        StartupPreferences.setEnabled(app, false)
        ServerRunState.markStarted(app, 4713)

        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertNull(shadowOf(app).nextStartedService)
        assertFalse(ServerRunState.isWanted(app))
    }

    @Test
    fun wantedServerDoesNotSurviveBootCountChange() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 5)
        ServerRunState.markStarted(app, 4713)
        assertTrue(ServerRunState.isWanted(app))

        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 6)

        assertFalse(ServerRunState.isWanted(app))
    }

    @Test
    fun bootResetsMpdOutputToDefault() {
        StartupPreferences.setEnabled(app, true)
        MpdOutputPreferences.setEnabled(app, false)

        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertTrue(MpdOutputPreferences.isEnabled(app))
    }

    @Test
    fun updateKeepsMpdOutputChoice() {
        MpdOutputPreferences.setEnabled(app, false)

        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        assertFalse(MpdOutputPreferences.isEnabled(app))
    }

    @Test
    fun ignoresOtherBroadcasts() {
        StartupPreferences.setEnabled(app, true)

        BootReceiver().onReceive(app, Intent(Intent.ACTION_TIME_CHANGED))

        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun disablesStaleMpdOutputWhenNotStartingAtBoot() {
        StartupPreferences.setEnabled(app, false)
        FakeMpdServer().use { mpd ->
            val config = MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            MpdPreferences.save(app, config)
            MpdOutputState.markEnabled(app, config)

            BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

            mpd.awaitCommand("disableoutput 1")
            assertNull(shadowOf(app).nextStartedService)
        }
    }

    @Test
    fun restartsServerAfterUpdateWhenItWasRunning() {
        ServerRunState.markStarted(app, 4713)
        PortPreferences.save(app, 4713)

        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        val started = shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(PulseAudioService.ACTION_START, started.action)
        assertEquals(4713, started.getIntExtra(PulseAudioService.EXTRA_PORT, 0))
    }

    @Test
    fun staysStoppedAfterUpdateWhenItWasStopped() {
        ServerRunState.markStopped(app)

        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun bootDisarmsStaleAccessibilityFilterAndPreservesOthers() {
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        StartupPreferences.setEnabled(app, true)
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "com.whatamesss.pulsempd/com.whatamesss.pulsempd.service.RemoteKeyAccessibilityService:com.other/.A"
        )
        Settings.Secure.putInt(
            app.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            1
        )

        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertEquals(
            "com.other/.A",
            Settings.Secure.getString(
                app.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        )
        assertEquals(
            1,
            Settings.Secure.getInt(
                app.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            )
        )
        assertNotNull(shadowOf(app).nextStartedService)
    }
}
