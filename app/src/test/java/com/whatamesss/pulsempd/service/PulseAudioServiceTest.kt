package com.whatamesss.pulsempd.service

import android.Manifest
import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.audio.PlaybackFocus
import com.whatamesss.pulsempd.usb.UsbAudioManager
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import com.whatamesss.pulsempd.mpd.FakeMpdServer
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdOutputPreferences
import com.whatamesss.pulsempd.mpd.MpdPreferences
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass")
class PulseAudioServiceTest {

    @Before
    fun clearRunState() {
        ServerRunState.markStopped(ApplicationProvider.getApplicationContext<Context>())
        AccessibilitySession.resetForTests()
        PlaybackFocus.global.resetForTests()
    }

    @Test
    fun onStartCommandReturnsSticky() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        val startIntent = Intent(service, PulseAudioService::class.java)
            .setAction(PulseAudioService.ACTION_START)
            .putExtra(PulseAudioService.EXTRA_PORT, 0)

        assertEquals(Service.START_STICKY, service.onStartCommand(startIntent, 0, 1))
        service.stopServer()
    }

    @Test
    fun repeatedStartRequestKeepsForegroundNotification() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        service.startServer(0)
        try {
            val firstNotification = shadowOf(service).lastForegroundNotification
            assertNotNull(firstNotification)

            val repeated = Intent(service, PulseAudioService::class.java)
                .setAction(PulseAudioService.ACTION_START)
                .putExtra(PulseAudioService.EXTRA_PORT, 0)
            assertEquals(Service.START_STICKY, service.onStartCommand(repeated, 0, 2))

            assertNotSame(firstNotification, shadowOf(service).lastForegroundNotification)
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun destroyDoesNotStopTheStickyServiceItself() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        service.startServer(0)
        Thread.sleep(150)
        service.onDestroy()

        assertTrue(service.state is ServerState.Idle)
        assertTrue(!shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun stickyRestartResumesWhenServerWasRunning() {
        val first = Robolectric.buildService(PulseAudioService::class.java).create().get()
        first.startServer(0)
        Thread.sleep(100)
        // A system kill destroys the service without clearing the run flag.
        first.onDestroy()

        val restarted = Robolectric.buildService(PulseAudioService::class.java).create().get()
        restarted.onStartCommand(null, 0, 1)
        Thread.sleep(150)
        assertTrue(
            restarted.state is ServerState.Starting || restarted.state is ServerState.Running
        )
        restarted.stopServer()
    }

    @Test
    fun stickyRestartStaysStoppedAfterUserStopped() {
        val first = Robolectric.buildService(PulseAudioService::class.java).create().get()
        first.startServer(0)
        Thread.sleep(100)
        first.stopServer()
        first.onDestroy()

        val restarted = Robolectric.buildService(PulseAudioService::class.java).create().get()
        restarted.onStartCommand(null, 0, 1)
        assertTrue(restarted.state is ServerState.Idle)
        assertTrue(shadowOf(restarted).isStoppedBySelf)
    }

    @Test
    fun stickyRestartWithServerStoppedKeepsArmedAccessibilityForBackgroundKeys() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 11)
        ServerRunState.markStopped(context)
        AccessibilitySession.arm(context)
        assertTrue(AccessibilitySession.isArmed(context))

        val restarted = Robolectric.buildService(PulseAudioService::class.java).create().get()
        restarted.onStartCommand(null, 0, 1)
        shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)

        assertTrue(AccessibilitySession.isArmed(context))
        assertTrue(enabledAccessibilityServices(context).contains(SELF))
        assertFalse(shadowOf(restarted).isStoppedBySelf)
    }

    @Test
    fun destroyWithServerStoppedKeepsAccessibilityFilterArmed() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 12)
        ServerRunState.markStopped(context)
        AccessibilitySession.arm(context)

        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
        service.onDestroy()

        assertTrue(AccessibilitySession.isArmed(context))
        assertTrue(enabledAccessibilityServices(context).contains(SELF))
    }

    @Test
    fun disablingMpdOutputDisconnectsActiveClientAndReturnsToRunning() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            MpdOutputPreferences.setEnabled(context, true)
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                service.startServer(0)
                val port = awaitServerSocket(service).localPort
                Socket("127.0.0.1", port).use {
                    awaitState<ServerState.ClientConnected>(service)
                    service.setMpdOutputEnabled(false)
                    mpd.awaitCommand("disableoutput 1")
                    awaitState<ServerState.Running>(service)
                    awaitNoActiveClient(service)
                }
            } finally {
                service.stopServer()
            }
        }
    }

    @Test
    fun remoteMpdOutputDisableDisconnectsClientAndNotifiesUi() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            MpdOutputPreferences.setEnabled(context, true)
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            var notified = false
            service.mpdOutputChangedListener = { notified = true }
            try {
                service.startServer(0)
                val port = awaitServerSocket(service).localPort
                Socket("127.0.0.1", port).use {
                    awaitState<ServerState.ClientConnected>(service)
                    mpd.setOutputEnabled(1, false)
                    val method = PulseAudioService::class.java
                        .getDeclaredMethod("onMpdOutputRemotelyDisabled")
                    method.isAccessible = true
                    method.invoke(service)
                    awaitState<ServerState.Running>(service)
                    awaitNoActiveClient(service)
                    assertTrue(notified)
                }
            } finally {
                service.stopServer()
            }
        }
    }

    @Test
    fun disablingMpdOutputDoesNotCloseUnrelatedTunnelClient() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.2", mpd.port, "Android")
            )
            MpdOutputPreferences.setEnabled(context, true)
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                service.startServer(0)
                val port = awaitServerSocket(service).localPort
                Socket("127.0.0.1", port).use {
                    awaitState<ServerState.ClientConnected>(service)
                    mpd.setOutputEnabled(1, false)
                    val method = PulseAudioService::class.java
                        .getDeclaredMethod("onMpdOutputRemotelyDisabled")
                    method.isAccessible = true
                    method.invoke(service)
                    Thread.sleep(1_000)
                    assertTrue(service.state is ServerState.ClientConnected)
                }
            } finally {
                service.stopServer()
            }
        }
    }

    @Test
    fun externalMpdEnableRestoresPreferenceAndNotifiesUi() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            MpdOutputPreferences.setEnabled(context, false)
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            var notified = false
            service.mpdOutputChangedListener = { notified = true }
            try {
                service.startServer(0)
                val port = awaitServerSocket(service).localPort
                mpd.awaitCommand("disableoutput 1")
                mpd.setOutputEnabled(1, true)

                Socket("127.0.0.1", port).use {
                    awaitState<ServerState.ClientConnected>(service)
                    awaitCondition("MPD output preference was not restored") {
                        notified && MpdOutputPreferences.isEnabled(context)
                    }
                }
            } finally {
                MpdOutputPreferences.setEnabled(context, true)
                service.stopServer()
            }
        }
    }

    @Test
    fun staleExternalEnableSyncDoesNotUndoLocalDisable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            MpdOutputPreferences.setEnabled(context, true)
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            var notified = false
            service.mpdOutputChangedListener = { notified = true }
            val syncIn = CountDownLatch(1)
            val releaseSync = CountDownLatch(1)
            try {
                service.startServer(0)
                val port = awaitServerSocket(service).localPort
                mpd.awaitCommand("enableoutput 1")
                val outputsSeen = AtomicInteger(0)
                mpd.outputsHook = {
                    if (outputsSeen.incrementAndGet() == 1) {
                        syncIn.countDown()
                        releaseSync.await()
                    }
                }

                Socket("127.0.0.1", port).use {
                    awaitState<ServerState.ClientConnected>(service)
                    assertTrue("sync query did not start", syncIn.await(5, TimeUnit.SECONDS))

                    MpdOutputPreferences.setEnabled(context, false)
                    service.setMpdOutputEnabled(false)
                    mpd.awaitCommand("disableoutput 1")

                    releaseSync.countDown()
                    Thread.sleep(400)

                    assertFalse(MpdOutputPreferences.isEnabled(context))
                    assertFalse(notified)
                    assertEquals(
                        1,
                        mpd.commands.count { it == "enableoutput 1" }
                    )
                }
            } finally {
                releaseSync.countDown()
                MpdOutputPreferences.setEnabled(context, true)
                service.stopServer()
            }
        }
    }

    @Test
    fun staleExternalEnableSyncDoesNotReenableAfterServerStop() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            MpdOutputPreferences.setEnabled(context, true)
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            val syncIn = CountDownLatch(1)
            val releaseSync = CountDownLatch(1)
            try {
                service.startServer(0)
                val port = awaitServerSocket(service).localPort
                mpd.awaitCommand("enableoutput 1")
                val outputsSeen = AtomicInteger(0)
                mpd.outputsHook = {
                    if (outputsSeen.incrementAndGet() == 1) {
                        syncIn.countDown()
                        releaseSync.await()
                    }
                }

                val client = Socket("127.0.0.1", port)
                try {
                    awaitState<ServerState.ClientConnected>(service)
                    assertTrue("sync query did not start", syncIn.await(5, TimeUnit.SECONDS))

                    service.stopServer()
                    mpd.awaitCommand("disableoutput 1")

                    releaseSync.countDown()
                    Thread.sleep(400)

                    assertEquals(
                        1,
                        mpd.commands.count { it == "enableoutput 1" }
                    )
                } finally {
                    runCatching { client.close() }
                }
            } finally {
                releaseSync.countDown()
                service.stopServer()
            }
        }
    }

    @Test
    fun onStatusTransitionsStateForConnectedAndDisconnected() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()

        invokeOnStatus(service, "Client connected: 10.0.0.5")
        assertTrue(service.state is ServerState.ClientConnected)

        val ss = ServerSocket(0)
        setPrivateField(service, "serverSocket", ss)
        invokeOnStatus(service, "Client disconnected")
        assertTrue(service.state is ServerState.Running)

        ss.close()
        setPrivateField(service, "serverSocket", null)
        invokeOnStatus(service, "Client disconnected")
        assertTrue(service.state is ServerState.Idle)
    }

    @Test
    fun playingFormatUpdatesConnectedState() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()

        invokeOnStatus(service, "Client connected: 10.0.0.5")
        invokeOnPlaybackFormat(service, "16:44.1")

        val state = service.state as ServerState.ClientConnected
        assertEquals("10.0.0.5", state.ip)
        assertEquals("16:44.1", state.format)
    }

    @Test
    fun onStartCommandStopMovesToIdle() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        val stopIntent = Intent(service, PulseAudioService::class.java).setAction(PulseAudioService.ACTION_STOP)
        service.onStartCommand(stopIntent, 0, 1)
        assertTrue(service.state is ServerState.Idle)
    }

    @Test
    fun startAndStopServerTransitionsState() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()

        // Port 0 lets the OS pick a free port; 4713 may be occupied by another
        // PulseAudio instance on the machine running the tests.
        service.startServer(0)
        Thread.sleep(150)
        assertTrue(service.state is ServerState.Starting || service.state is ServerState.Running)

        service.stopServer()
        assertTrue(service.state is ServerState.Idle)
    }

    @Test
    fun remoteCommandsWorkWhileServerIsStopped() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                assertTrue(service.state is ServerState.Idle)

                service.sendRemoteCommand(MpdPlayback.Command.NEXT)
                mpd.awaitCommand("next")

                service.sendRemoteCommand(MpdPlayback.Command.TOGGLE)
                mpd.awaitCommand("stop")

                service.sendRemoteCommand(MpdPlayback.Command.PREVIOUS)
                mpd.awaitCommand("previous")
            } finally {
                service.onDestroy()
            }
        }
    }

    @Test
    fun onStartCommandStartThenDestroyEndsIdle() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        val startIntent = Intent(service, PulseAudioService::class.java)
            .setAction(PulseAudioService.ACTION_START)
            .putExtra(PulseAudioService.EXTRA_PORT, 0)
        service.onStartCommand(startIntent, 0, 1)
        Thread.sleep(100)
        assertTrue(service.state is ServerState.Starting || service.state is ServerState.Running)

        service.onDestroy()
        assertTrue(service.state is ServerState.Idle)
    }

    @Test
    fun onlyOneClientIsAcceptedAtATime() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        service.startServer(0)
        try {
            val port = awaitServerSocket(service).localPort

            Socket("127.0.0.1", port).use { first ->
                awaitState<ServerState.ClientConnected>(service)

                Socket("127.0.0.1", port).use { second ->
                    second.soTimeout = 10_000
                    // The server refuses the second connection by closing it.
                    assertEquals(-1, second.getInputStream().read())
                }
                assertTrue(service.state is ServerState.ClientConnected)
                assertTrue(!first.isClosed)
            }

            awaitState<ServerState.Running>(service)
            awaitNoActiveClient(service)
            Socket("127.0.0.1", port).use {
                awaitState<ServerState.ClientConnected>(service)
            }
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun clearedOrNullMpdConfigDisconnectsLastKnownOutputAtStartup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            MpdPreferences.save(
                context,
                MpdPreferences.Config("null", MpdPreferences.DEFAULT_PORT, "Android")
            )
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                service.startServer(0)
                awaitServerSocket(service)
                mpd.awaitCommand("disableoutput 1")
                Thread.sleep(300)
                assertTrue(
                    "MPD must stay off: ${mpd.commands}",
                    mpd.commands.none { it.startsWith("enableoutput") }
                )
            } finally {
                service.stopServer()
            }
        }
    }

    @Test
    fun mpdOutputSwitchOffDisablesOutputAtStartupAndCanBeTurnedOnLive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            MpdOutputPreferences.setEnabled(context, false)
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                service.startServer(0)
                awaitServerSocket(service)
                mpd.awaitCommand("disableoutput 1")
                Thread.sleep(300)
                assertTrue(
                    "MPD output must stay off with the switch off: ${mpd.commands}",
                    mpd.commands.none { it.startsWith("enableoutput") }
                )

                MpdOutputPreferences.setEnabled(context, true)
                service.setMpdOutputEnabled(true)
                mpd.awaitCommand("enableoutput 1")

                service.setMpdOutputEnabled(false)
                mpd.awaitCommand("disableoutput 1")
            } finally {
                MpdOutputPreferences.setEnabled(context, true)
                service.stopServer()
            }
        }
    }

    @Test
    fun onBindReturnsLocalBinderAndHelperIpIsAvailable() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        val binder = service.onBind(Intent(service, PulseAudioService::class.java))
        assertTrue(binder is PulseAudioService.LocalBinder)

        val m = PulseAudioService::class.java.getDeclaredMethod("getLocalIpAddress")
        m.isAccessible = true
        val ip = m.invoke(service) as String
        assertTrue(ip.isNotBlank())

        val buildNotification = PulseAudioService::class.java.getDeclaredMethod("buildNotification", String::class.java)
        buildNotification.isAccessible = true
        val notification = buildNotification.invoke(service, "hello")
        assertNotNull(notification)
    }

    @Test
    fun stopServerDisablesMpdOutput() {
        withRunningMpdService { service, mpd ->
            service.stopServer()

            mpd.awaitCommand("disableoutput 1")
        }
    }

    @Test
    fun onDestroyDisablesMpdOutput() {
        withRunningMpdService { service, mpd ->
            service.onDestroy()

            mpd.awaitCommand("disableoutput 1")
        }
    }

    @Test
    fun shutdownBroadcastDisablesMpdOutputAndClearsRunState() {
        withRunningMpdService { service, mpd ->
            service.sendBroadcast(Intent(Intent.ACTION_SHUTDOWN))
            shadowOf(Looper.getMainLooper()).idle()

            mpd.awaitCommand("disableoutput 1")
            assertFalse(ServerRunState.isWanted(service))
        }
    }

    @Test
    fun shutdownBroadcastDisarmsAccessibilityFilter() {
        val context = ApplicationProvider.getApplicationContext<Context>() as Application
        shadowOf(context).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 9)
        AccessibilitySession.arm(context)
        assertTrue(enabledAccessibilityServices(context).contains(SELF))
        withRunningMpdService { service, mpd ->
            service.sendBroadcast(Intent(Intent.ACTION_SHUTDOWN))
            shadowOf(Looper.getMainLooper()).idle()

            mpd.awaitCommand("disableoutput 1")
            assertFalse(enabledAccessibilityServices(context).contains(SELF))
            assertFalse(AccessibilitySession.isArmed(context))
        }
    }

    @Test
    fun taskRemovedDisarmsAccessibilityFilterWhenServerStopped() {
        val context = ApplicationProvider.getApplicationContext<Context>() as Application
        shadowOf(context).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 10)
        AccessibilitySession.arm(context)
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()

        service.onTaskRemoved(Intent())

        assertFalse(enabledAccessibilityServices(context).contains(SELF))
        assertFalse(AccessibilitySession.isArmed(context))
    }

    @Test
    fun taskRemovedKeepsRunningWhenServerWasStarted() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        service.startServer(0)
        Thread.sleep(100)
        try {
            service.onTaskRemoved(Intent())
            assertTrue(service.state is ServerState.Starting || service.state is ServerState.Running)
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun taskRemovedKeepsActiveServerEvenWithoutRunFlag() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        service.startServer(0)
        Thread.sleep(100)
        try {
            ServerRunState.markStopped(service)
            service.onTaskRemoved(Intent())
            assertTrue(service.state is ServerState.Starting || service.state is ServerState.Running)
            assertTrue(!shadowOf(service).isStoppedBySelf)
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun taskRemovedStopsServiceWhenServerIsStopped() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        service.onTaskRemoved(Intent())
        assertTrue(service.state is ServerState.Idle)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun staleMpdOutputIsDisabledWhenTheServiceIsCreated() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            // Simulates a process that died without running onDestroy.
            val previous = Robolectric.buildService(PulseAudioService::class.java).create().get()
            previous.startServer(0)
            mpd.awaitCommand("enableoutput 1")

            Robolectric.buildService(PulseAudioService::class.java).create()

            mpd.awaitCommand("disableoutput 1")
            previous.stopServer()
        }
    }

    @Test
    fun unexpectedAcceptLoopExitDisablesMpdOutput() {
        withRunningMpdService { service, mpd ->
            awaitServerSocket(service).close()

            mpd.awaitCommand("disableoutput 1")
            assertTrue(service.state is ServerState.Error)
        }
    }

    @Test
    fun bindingResumesWantedServerAfterProcessRestart() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
        MpdPreferences.markDefaultsApplied(context)
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        ServerRunState.markStarted(service, 0)
        try {
            val binder = service.onBind(Intent(service, PulseAudioService::class.java))
            assertTrue(binder is PulseAudioService.LocalBinder)
            awaitCondition("Wanted server did not resume") {
                service.state is ServerState.Starting || service.state is ServerState.Running
            }
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun bindingDoesNotResumeWantedServerAfterReboot() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
        MpdPreferences.markDefaultsApplied(context)
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 5)
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        ServerRunState.markStarted(service, 0)
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 6)
        try {
            val binder = service.onBind(Intent(service, PulseAudioService::class.java))
            assertTrue(binder is PulseAudioService.LocalBinder)
            assertTrue(service.state is ServerState.Idle)
            assertNull(getPrivateField(service, "serverJob"))
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun focusLossDisablesMpdOutputWithoutStoppingServerAndFocusRestoresPlayback() {
        withRunningMpdService { service, mpd ->
            val audioManager = service.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            shadowAudio.setIsMusicActive(false)

            awaitCondition("Media session did not request audio focus") {
                shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
                Thread.sleep(20)
                shadowAudio.lastAudioFocusRequest != null
            }
            val lostRequest = shadowAudio.lastAudioFocusRequest!!.audioFocusRequest
            val first = shadowAudio.lastAudioFocusRequest!!

            shadowAudio.setIsMusicActive(true)
            first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            shadowOf(Looper.getMainLooper()).idle()
            mpd.awaitCommand("disableoutput 1")

            val socket = getPrivateField(service, "serverSocket") as ServerSocket
            assertFalse(socket.isClosed)
            assertTrue(
                "Server state should remain running: ${service.state}",
                service.state is ServerState.Running ||
                    service.state is ServerState.ClientConnected
            )

            // MPD pauses itself when all outputs are disabled; focus returns
            // and the service re-enables the output and resumes playback.
            mpd.playbackState = "pause"
            shadowAudio.setIsMusicActive(false)
            awaitCondition("Media session did not reacquire audio focus") {
                shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
                Thread.sleep(20)
                shadowAudio.lastAudioFocusRequest?.audioFocusRequest !== lostRequest
            }
            awaitCondition("MPD output was not re-enabled") {
                shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
                Thread.sleep(20)
                mpd.commands.count { it == "enableoutput 1" } >= 2
            }
            mpd.awaitCommand("play")
            assertFalse(service.state is ServerState.Idle)
        }
    }

    @Test
    fun clientDisconnectDoesNotOverwriteServerError() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        setPrivateField(service, "state", ServerState.Error("broken"))
        setPrivateField(service, "serverSocket", null)

        invokeOnStatus(service, "Client disconnected")

        ServerSocket(0).use { open ->
            setPrivateField(service, "serverSocket", open)
            invokeOnStatus(service, "Client disconnected")
        }

        val state = service.state
        assertTrue(state is ServerState.Error)
        assertEquals("broken", (state as ServerState.Error).message)
    }

    @Test
    fun usbIndicatorGreenOnlyWhenDirectActiveOrDacReadyAndIdle() {
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        val manager = mockk<UsbAudioManager>(relaxed = true)
        every { manager.isReady } returns false
        every { manager.isDirectActive } returns false
        setPrivateField(service, "usbAudioManager", manager)

        every { manager.dacModel } returns null
        assertEquals("USB:", service.usbIndicatorLabel())
        every { manager.dacModel } returns "SMSL USB AUDIO"
        assertEquals("USB: SMSL USB AUDIO", service.usbIndicatorLabel())
        assertFalse(service.isUsbIndicatorGreen())

        every { manager.isReady } returns true
        assertTrue(service.isUsbIndicatorGreen())

        setPrivateField(
            service,
            "state",
            ServerState.ClientConnected("127.0.0.1", "127.0.0.1", 4713)
        )
        assertFalse(service.isUsbIndicatorGreen())

        every { manager.isDirectActive } returns true
        assertTrue(service.isUsbIndicatorGreen())
    }

    private fun awaitCondition(message: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        fail(message)
    }

    /**
     * Starts a service with a fake MPD host configured, waits until the output
     * was enabled, and closes everything afterwards.
     */
    private fun withRunningMpdService(
        block: (PulseAudioService, FakeMpdServer) -> Unit,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                service.startServer(0)
                mpd.awaitCommand("enableoutput 1")
                block(service, mpd)
            } finally {
                service.stopServer()
            }
        }
    }

    private fun invokeOnStatus(service: PulseAudioService, msg: String) {
        val m = PulseAudioService::class.java.getDeclaredMethod("onStatus", String::class.java)
        m.isAccessible = true
        m.invoke(service, msg)
    }

    private fun invokeOnPlaybackFormat(service: PulseAudioService, summary: String) {
        val m = PulseAudioService::class.java.getDeclaredMethod(
            "onPlaybackFormat",
            String::class.java
        )
        m.isAccessible = true
        m.invoke(service, summary)
    }

    private fun awaitServerSocket(service: PulseAudioService): ServerSocket {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            val ss = getPrivateField(service, "serverSocket") as ServerSocket?
            if (ss != null) return ss
            Thread.sleep(20)
        }
        fail("Server socket did not open")
        error("unreachable")
    }

    private inline fun <reified T : ServerState> awaitState(
        service: PulseAudioService,
        timeoutMs: Long = 10_000
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (service.state is T) return
            Thread.sleep(20)
        }
        fail("State never became ${T::class.simpleName}: ${service.state}")
    }

    private fun awaitNoActiveClient(service: PulseAudioService, timeoutMs: Long = 10_000) {
        val ref = getPrivateField(service, "activeClient")
            as java.util.concurrent.atomic.AtomicReference<*>
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (ref.get() == null) return
            Thread.sleep(20)
        }
        fail("Active client was not released")
    }

    private fun setPrivateField(target: Any, name: String, value: Any?) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.set(target, value)
    }

    private fun getPrivateField(target: Any, name: String): Any? {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(target)
    }

    private fun enabledAccessibilityServices(context: Context): String =
        Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()

    private companion object {
        const val SELF =
            "com.whatamesss.pulsempd/com.whatamesss.pulsempd.service.RemoteKeyAccessibilityService"
    }
}
