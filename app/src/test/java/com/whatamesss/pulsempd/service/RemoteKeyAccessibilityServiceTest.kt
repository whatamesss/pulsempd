package com.whatamesss.pulsempd.service

import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.mpd.FakeMpdServer
import com.whatamesss.pulsempd.mpd.MpdPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class RemoteKeyAccessibilityServiceTest {

    @Before
    fun clearDispatcher() {
        RemoteKeyDispatcher.resetForTests()
    }

    @After
    fun resetDispatcher() {
        RemoteKeyDispatcher.resetForTests()
        ServerRunState.markStopped(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun forwardsTransportKeysWhileServerRunsInBackground() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val remote = accessibilityService()
            val down = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, 100)
            val up = keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT, 150, 100)

            assertTrue(remote.onKeyEvent(down))
            mpd.awaitCommand("next")
            assertTrue(remote.onKeyEvent(up))
        }
    }

    @Test
    fun forwardsChannelKeysWhileServerRunsInBackground() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val remote = accessibilityService()
            val channelUp = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 500)
            val channelDown = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, 600)

            assertTrue(remote.onKeyEvent(channelUp))
            mpd.awaitCommand("next")
            assertTrue(remote.onKeyEvent(channelDown))
            mpd.awaitCommand("previous")
        }
    }

    @Test
    fun forwardsPageKeysWhileServerRunsInBackground() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val remote = accessibilityService()

            assertTrue(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_UP, 700)
            ))
            mpd.awaitCommand("next")
            assertTrue(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, 800)
            ))
            mpd.awaitCommand("previous")
        }
    }

    @Test
    fun accessibilityPlayPauseKeyTogglesPlaybackInBackground() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val remote = accessibilityService()
            val down = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 1_000)
            val up = keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 1_050, 1_000)

            assertTrue(remote.onKeyEvent(down))
            mpd.awaitCommand("stop")
            assertTrue(remote.onKeyEvent(up))
            Thread.sleep(150)
            assertEquals(1, mpd.commands.count { it == "stop" })
        }
    }

    @Test
    fun accessibilityPlayKeyTogglesPlaybackInBackground() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val remote = accessibilityService()
            val down = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 1_100)
            val up = keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 1_150, 1_100)

            assertTrue(remote.onKeyEvent(down))
            mpd.awaitCommand("stop")
            assertTrue(remote.onKeyEvent(up))
            Thread.sleep(150)
            assertEquals(1, mpd.commands.count { it == "stop" })
        }
    }

    @Test
    fun accessibilityHandlesUpOnlyPlayPauseKey() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val remote = accessibilityService()
            val up = keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 2_000)

            assertTrue(remote.onKeyEvent(up))
            mpd.awaitCommand("stop")
        }
    }

    @Test
    fun sameKeyFromAccessibilityAndBroadcastIsSentOnce() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val remote = accessibilityService()
            val down = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 3_000)
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, down)

            assertTrue(remote.onKeyEvent(down))
            RemoteButtonReceiver().onReceive(service, intent)
            mpd.awaitCommand("stop")
            Thread.sleep(150)
            assertEquals(1, mpd.commands.count { it == "stop" })
        }
    }

    @Test
    fun repeatedDownWithoutUpStillTogglesEveryPress() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val remote = accessibilityService()

            assertTrue(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 4_000)
            ))
            mpd.awaitCommand("stop")
            assertTrue(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 5_000)
            ))
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && mpd.commands.count { it == "stop" } < 2) {
                Thread.sleep(20)
            }
            assertEquals(2, mpd.commands.count { it == "stop" })
        }
    }

    @Test
    fun systemBindResumesWantedServerWithoutWaitingForStickyRestart() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        ServerRunState.markStarted(context, 4713)
        val remote = accessibilityService()

        remote.resumeWantedServer()

        val started = shadowOf(context).nextStartedService
        assertEquals(PulseAudioService::class.java.name, started.component?.className)
        assertEquals(PulseAudioService.ACTION_START, started.action)
        assertEquals(4713, started.getIntExtra(PulseAudioService.EXTRA_PORT, -1))
    }

    @Test
    fun systemBindLeavesStoppedServerStopped() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        ServerRunState.markStopped(context)
        val remote = accessibilityService()

        remote.resumeWantedServer()

        assertEquals(null, shadowOf(context).nextStartedService)
    }

    @Test
    fun mediaButtonBroadcastFallbackForwardsTransportKeys() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val down = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 6_000)
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, down)

            RemoteButtonReceiver().onReceive(service, intent)

            mpd.awaitCommand("stop")
        }
    }

    @Test
    fun forwardsChannelKeysToMpdWhileServiceIsRestarting() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            ServerRunState.markStarted(context, 4713)
            RemoteKeyDispatcher.resetForTests()
            val remote = accessibilityService()

            assertTrue(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 9_000)
            ))
            mpd.awaitCommand("next")

            assertTrue(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, 9_100)
            ))
            mpd.awaitCommand("previous")
        }
    }

    @Test
    fun fallbackLeavesKeysAloneWhenServerIsNotWanted() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            ServerRunState.markStopped(context)
            RemoteKeyDispatcher.resetForTests()
            val remote = accessibilityService()

            assertFalse(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 9_200)
            ))
        }
    }

    @Test
    fun fallbackLeavesKeysAloneWhileActivityIsVisible() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            ServerRunState.markStarted(context, 4713)
            RemoteKeyDispatcher.resetForTests()
            RemoteKeyDispatcher.setUiVisible(true)
            val remote = accessibilityService()

            assertFalse(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 9_300)
            ))
        }
    }

    @Test
    fun leavesKeysToTheActivityWhileScreenIsVisible() {
        withRunningServer { service, _ ->
            service.uiVisible = true
            val remote = accessibilityService()
            val down = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 7_000)

            assertFalse(remote.onKeyEvent(down))
        }
    }

    @Test
    fun forwardsKeysWhileServerIsStopped() {
        withRunningServer { service, mpd ->
            service.stopServer()
            service.uiVisible = false
            val remote = accessibilityService()

            assertTrue(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 10_000)
            ))
            mpd.awaitCommand("next")

            assertTrue(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 10_100)
            ))
            mpd.awaitCommand("stop")

            assertTrue(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, 10_200)
            ))
            mpd.awaitCommand("previous")
        }
    }

    @Test
    fun releasesKeysAfterServiceIsDestroyedWithServerStopped() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            ServerRunState.markStopped(context)
            val controller = Robolectric.buildService(PulseAudioService::class.java).create()
            val service = controller.get()
            service.stopServer()
            service.onDestroy()
            val remote = accessibilityService()

            assertFalse(remote.onKeyEvent(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 10_300)
            ))
        }
    }

    @Test
    fun ignoresNonTransportKeys() {
        withRunningServer { service, _ ->
            service.uiVisible = false
            val remote = accessibilityService()
            val down = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 8_000)

            assertFalse(remote.onKeyEvent(down))
        }
    }

    private fun withRunningServer(block: (PulseAudioService, FakeMpdServer) -> Unit) {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                service.startServer(0)
                val deadline = System.currentTimeMillis() + 10_000
                while (System.currentTimeMillis() < deadline &&
                    service.state !is ServerState.Running &&
                    service.state !is ServerState.ClientConnected
                ) {
                    Thread.sleep(20)
                }
                assertTrue(service.state is ServerState.Running)
                block(service, mpd)
            } finally {
                service.stopServer()
                service.onDestroy()
            }
        }
    }

    private fun accessibilityService(): RemoteKeyAccessibilityService =
        Robolectric.buildService(RemoteKeyAccessibilityService::class.java).create().get()

    private fun keyEvent(
        action: Int,
        keyCode: Int,
        time: Long,
        downTime: Long = time,
    ): KeyEvent = KeyEvent(downTime, time, action, keyCode, 0)
}
