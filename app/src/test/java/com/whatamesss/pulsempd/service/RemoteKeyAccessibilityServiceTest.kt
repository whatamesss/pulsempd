package com.whatamesss.pulsempd.service

import android.content.Context
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.mpd.FakeMpdServer
import com.whatamesss.pulsempd.mpd.MpdPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RemoteKeyAccessibilityServiceTest {

    @Test
    fun forwardsTransportKeysWhileServerRunsInBackground() {
        withRunningServer { service, mpd ->
            service.uiVisible = false
            val remote = accessibilityService()
            val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT)
            val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT)

            assertTrue(remote.onKeyEvent(down))
            mpd.awaitCommand("next")
            assertTrue(remote.onKeyEvent(up))
        }
    }

    @Test
    fun leavesKeysToTheActivityWhileScreenIsVisible() {
        withRunningServer { service, _ ->
            service.uiVisible = true
            val remote = accessibilityService()
            val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)

            assertFalse(remote.onKeyEvent(down))
        }
    }

    @Test
    fun leavesKeysAloneWhenServerIsStopped() {
        withRunningServer { service, _ ->
            service.stopServer()
            val remote = accessibilityService()
            val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)

            assertFalse(remote.onKeyEvent(down))
        }
    }

    @Test
    fun ignoresNonTransportKeys() {
        withRunningServer { service, _ ->
            service.uiVisible = false
            val remote = accessibilityService()
            val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)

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
}
