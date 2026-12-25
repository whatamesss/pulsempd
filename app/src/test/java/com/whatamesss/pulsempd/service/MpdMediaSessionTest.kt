package com.whatamesss.pulsempd.service

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.session.MediaSession
import android.os.Looper
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.audio.PlaybackFocus
import com.whatamesss.pulsempd.mpd.FakeMpdServer
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.robolectric.shadows.ShadowAudioManager
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass")
class MpdMediaSessionTest {

    @Before
    fun resetPlaybackFocus() {
        PlaybackFocus.global.resetForTests()
    }

    @Test
    fun backgroundTransportWorksAfterTransitionGraceAndIgnoresLauncherStop() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            var now = 1_000L
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope) { now }
            try {
                session.activate()
                idleMain()
                val callbacks = callbacks(session)

                session.uiVisible = true
                session.uiVisible = false
                now += 500
                callbacks.onStop()
                callbacks.onPause()
                Thread.sleep(100)
                idleMain()
                assertFalse("stop" in mpd.commands)
                assertFalse("pause 1" in mpd.commands)

                now += 3_000
                callbacks.onPause()
                mpd.awaitCommand("pause 1")

                callbacks.onSkipToNext()
                mpd.awaitCommand("next")

                callbacks.onSkipToPrevious()
                mpd.awaitCommand("previous")
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun physicalMediaButtonWorksInBackground() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                idleMain()
                val callbacks = callbacks(session)
                val event = KeyEvent(9_000, 9_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, 0)
                val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
                    .putExtra(Intent.EXTRA_KEY_EVENT, event)

                assertTrue(callbacks.onMediaButtonEvent(intent))
                mpd.awaitCommand("next")
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun mediaButtonPlayPauseTogglesOnceForDownAndUp() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                idleMain()
                val callbacks = callbacks(session)
                val down = KeyEvent(7_000, 7_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
                val up = KeyEvent(7_000, 7_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
                val downIntent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, down)
                val upIntent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, up)

                assertTrue(callbacks.onMediaButtonEvent(downIntent))
                mpd.awaitCommand("stop")
                assertTrue(callbacks.onMediaButtonEvent(upIntent))
                Thread.sleep(150)
                assertEquals(1, mpd.commands.count { it == "stop" })
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun mediaButtonPlayKeyTogglesOnceForDownAndUp() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                idleMain()
                val callbacks = callbacks(session)
                val down = KeyEvent(7_500, 7_500, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
                val up = KeyEvent(7_500, 7_550, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
                val downIntent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, down)
                val upIntent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, up)

                assertTrue(callbacks.onMediaButtonEvent(downIntent))
                mpd.awaitCommand("stop")
                assertTrue(callbacks.onMediaButtonEvent(upIntent))
                Thread.sleep(150)
                assertEquals(1, mpd.commands.count { it == "stop" })
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun mediaButtonPlayPauseHandlesUpOnlyEventInBackground() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                idleMain()
                val callbacks = callbacks(session)
                val up = KeyEvent(8_500, 8_550, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
                val upIntent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, up)

                assertTrue(callbacks.onMediaButtonEvent(upIntent))
                mpd.awaitCommand("stop")
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun requestsAudioFocusOnPlayAndAbandonsOnStop() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val audioManager = context.getSystemService(AudioManager::class.java)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                mpd.playbackState = "stop"
                session.activate()
                idleMain()
                assertNull(shadowOf(audioManager).lastAudioFocusRequest)

                session.dispatch(MpdPlayback.Command.PLAY)
                idleMain()
                assertNotNull(shadowOf(audioManager).lastAudioFocusRequest)

                session.dispatch(MpdPlayback.Command.STOP)
                idleMain()
                assertNotNull(shadowOf(audioManager).lastAbandonedAudioFocusRequest)
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun activatesAndRequestsFocusWhenDefaultsResolveAfterActivation() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
                .edit().clear().commit()
            val audioManager = context.getSystemService(AudioManager::class.java)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                idleMain()
                assertFalse(isSessionActive(session))

                MpdPreferences.save(
                    context,
                    MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
                )
                MpdPreferences.markDefaultsApplied(context)

                val deadline = System.currentTimeMillis() + 5_000
                while (System.currentTimeMillis() < deadline &&
                    shadowOf(audioManager).lastAudioFocusRequest == null
                ) {
                    shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
                    Thread.sleep(20)
                    idleMain()
                }
                assertTrue(isSessionActive(session))
                assertNotNull(shadowOf(audioManager).lastAudioFocusRequest)
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun doesNotActivateWhenMpdWasIntentionallyLeftUnconfigured() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        MpdPreferences.markDefaultsApplied(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val session = MpdMediaSession(context, scope)
        try {
            session.activate()
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            idleMain()
            assertFalse(isSessionActive(session))
        } finally {
            session.release()
            scope.cancel()
        }
    }

    @Test
    fun activationMayBeRequestedFromABackgroundThread() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                val worker = Thread { session.activate() }
                worker.start()
                worker.join()
                idleMain()
                callbacks(session).onPlay()
                mpd.awaitCommand("play")
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun focusLossDisablesPlaybackAndReacquiresAfterOtherAppStops() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            shadowAudio.setIsMusicActive(false)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                val first = awaitFocusRequest(shadowAudio)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())

                shadowAudio.setIsMusicActive(true)
                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
                idleMain()
                assertFalse(PlaybackFocus.global.isEnabled())
                assertNotNull(shadowAudio.lastAbandonedAudioFocusRequest)
                val lostRequest = first.audioFocusRequest

                // Do not steal focus back while the other app is still playing.
                advanceMain(1_000)
                assertTrue(shadowAudio.lastAudioFocusRequest.audioFocusRequest === lostRequest)

                shadowAudio.setIsMusicActive(false)
                // A brief silent moment while the other app starts or
                // switches tracks must not let us steal focus right back.
                advanceMain(1_000)
                assertTrue(shadowAudio.lastAudioFocusRequest.audioFocusRequest === lostRequest)
                val second = awaitNewFocusRequest(shadowAudio, lostRequest)
                idleMain()
                assertTrue(second.audioFocusRequest !== lostRequest)
                assertTrue(PlaybackFocus.global.isEnabled())
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun transientFocusLossPausesLocalPlaybackUntilFocusGain() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                val first = awaitFocusRequest(shadowAudio)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())

                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                idleMain()
                assertFalse(PlaybackFocus.global.isEnabled())
                assertNull(shadowAudio.lastAbandonedAudioFocusRequest)

                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun delayedFocusGrantKeepsPlaybackMutedUntilGainCallback() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            shadowAudio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_DELAYED)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                val first = awaitFocusRequest(shadowAudio)
                idleMain()
                assertFalse(PlaybackFocus.global.isEnabled())

                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun stoppingMpdDisablesLocalPlayback() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                awaitFocusRequest(shadowAudio)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())

                session.dispatch(MpdPlayback.Command.STOP)
                idleMain()
                assertFalse(PlaybackFocus.global.isEnabled())
                assertNotNull(shadowAudio.lastAbandonedAudioFocusRequest)
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun pulseClientRequestsFocusWhileMpdIsStopped() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            shadowAudio.setIsMusicActive(false)
            mpd.playbackState = "stop"
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                idleMain()
                assertNull(shadowAudio.lastAudioFocusRequest)
                awaitCondition("Stopped MPD did not disable local playback") {
                    !PlaybackFocus.global.isEnabled()
                }

                session.setClientPlaying(true)
                awaitFocusRequest(shadowAudio)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())

                // The periodic MPD poll must not abandon focus for the client.
                advanceMain(5_500)
                assertTrue(PlaybackFocus.global.isEnabled())

                session.setClientPlaying(false)
                idleMain()
                assertFalse(PlaybackFocus.global.isEnabled())
                assertNotNull(shadowAudio.lastAbandonedAudioFocusRequest)
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun pulseClientReacquiresFocusAfterOtherAppStops() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            shadowAudio.setIsMusicActive(false)
            mpd.playbackState = "stop"
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(context, scope)
            try {
                session.activate()
                session.setClientPlaying(true)
                val first = awaitFocusRequest(shadowAudio)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())

                shadowAudio.setIsMusicActive(true)
                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
                idleMain()
                assertFalse(PlaybackFocus.global.isEnabled())

                advanceMain(1_000)
                assertTrue(
                    shadowAudio.lastAudioFocusRequest.audioFocusRequest ===
                        first.audioFocusRequest
                )

                shadowAudio.setIsMusicActive(false)
                val second = awaitNewFocusRequest(shadowAudio, first.audioFocusRequest)
                idleMain()
                assertTrue(second.audioFocusRequest !== first.audioFocusRequest)
                assertTrue(PlaybackFocus.global.isEnabled())
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun directUsbPlaybackIgnoresFocusLoss() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            shadowAudio.setIsMusicActive(false)
            var direct = false
            val events = mutableListOf<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(
                context,
                scope,
                onFocusLost = { resume -> events += "lost:$resume" },
                onFocusRestored = { resume -> events += "restored:$resume" },
                onFocusResumeCancelled = { events += "cancelled" },
                directUsbActive = { direct },
            )
            try {
                session.activate()
                val first = awaitFocusRequest(shadowAudio)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())

                direct = true
                session.onDirectUsbActiveChanged()
                idleMain()
                assertNotNull(shadowAudio.lastAbandonedAudioFocusRequest)
                assertTrue(PlaybackFocus.global.isEnabled())
                assertTrue("events=$events", events.isEmpty())

                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                first.listener.onAudioFocusChange(
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
                )
                idleMain()
                assertTrue("events=$events", events.isEmpty())
                assertTrue(PlaybackFocus.global.isEnabled())

                advanceMain(5_500)
                assertTrue(
                    shadowAudio.lastAudioFocusRequest?.audioFocusRequest ===
                        first.audioFocusRequest
                )
                assertTrue(PlaybackFocus.global.isEnabled())
                assertTrue("events=$events", events.isEmpty())
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun directUsbEndWaitsForNextStateUpdateToReacquireFocus() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            shadowAudio.setIsMusicActive(false)
            var direct = false
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(
                context,
                scope,
                directUsbActive = { direct },
            )
            try {
                session.activate()
                val first = awaitFocusRequest(shadowAudio)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())

                direct = true
                session.onDirectUsbActiveChanged()
                idleMain()
                assertNotNull(shadowAudio.lastAbandonedAudioFocusRequest)
                assertTrue(PlaybackFocus.global.isEnabled())

                direct = false
                session.onDirectUsbActiveChanged()
                idleMain()
                assertFalse(PlaybackFocus.global.isEnabled())
                assertTrue(
                    shadowAudio.lastAudioFocusRequest?.audioFocusRequest ===
                        first.audioFocusRequest
                )

                advanceMain(5_500)
                val second = awaitNewFocusRequest(shadowAudio, first.audioFocusRequest)
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())
                assertTrue(second.audioFocusRequest !== first.audioFocusRequest)
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun mpdStopOrPauseNotifiesServiceToReleaseDirectOutput() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdPreferences.save(
            context,
            MpdPreferences.Config("127.0.0.1", 1, "Android")
        )
        var releases = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val session = MpdMediaSession(
            context,
            scope,
            onPlaybackInactive = { releases++ },
        )
        try {
            session.dispatch(MpdPlayback.Command.PLAY)
            idleMain()
            assertEquals(0, releases)

            session.dispatch(MpdPlayback.Command.PAUSE)
            idleMain()
            assertEquals(1, releases)

            session.dispatch(MpdPlayback.Command.PAUSE)
            idleMain()
            assertEquals(1, releases)

            session.dispatch(MpdPlayback.Command.PLAY)
            idleMain()
            assertEquals(1, releases)

            session.dispatch(MpdPlayback.Command.STOP)
            idleMain()
            assertEquals(2, releases)
        } finally {
            session.release()
            scope.cancel()
        }
    }

    @Test
    fun paStreamCorkWhileMpdStoppedReleasesDirectOutputWhenItBecomesInactive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", 1, "Android"))
        var releases = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val session = MpdMediaSession(
            context,
            scope,
            onPlaybackInactive = { releases++ },
        )
        try {
            session.dispatch(MpdPlayback.Command.PLAY)
            session.setClientPlaying(true)
            idleMain()
            session.dispatch(MpdPlayback.Command.PAUSE)
            idleMain()
            assertEquals(0, releases)

            // MPD's own PulseAudio stream reports inactive when it corks or
            // closes after the stop/pause, so direct USB can now be released.
            session.setClientPlaying(false)
            idleMain()
            assertEquals(1, releases)
        } finally {
            session.release()
            scope.cancel()
        }
    }

    @Test
    fun focusLossSuppressesOutputAndRestoresAfterMpdAutoPause() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            shadowAudio.setIsMusicActive(false)
            val events = mutableListOf<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(
                context,
                scope,
                onFocusLost = { resume -> events += "lost:$resume" },
                onFocusRestored = { resume -> events += "restored:$resume" },
                onFocusResumeCancelled = { events += "cancelled" },
            )
            try {
                session.activate()
                val first = awaitFocusRequest(shadowAudio)
                idleMain()

                shadowAudio.setIsMusicActive(true)
                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
                idleMain()
                assertEquals(listOf("lost:true"), events)
                assertFalse(PlaybackFocus.global.isEnabled())

                // MPD pauses when its only output is disabled. That must not
                // abandon focus recovery while the other app still owns audio.
                mpd.playbackState = "pause"
                advanceMain(5_500)
                assertEquals(listOf("lost:true"), events)
                assertTrue(shadowAudio.lastAudioFocusRequest.audioFocusRequest === first.audioFocusRequest)

                shadowAudio.setIsMusicActive(false)
                val second = awaitNewFocusRequest(shadowAudio, first.audioFocusRequest)
                idleMain()
                assertTrue("events=$events", "restored:true" in events)
                assertFalse("events=$events", "cancelled" in events)
                assertTrue(PlaybackFocus.global.isEnabled())

                // While the service re-enables the output, a paused poll must
                // keep the restored focus and resume window alive.
                advanceMain(1_000)
                assertFalse("events=$events", "cancelled" in events)
                session.onFocusResumeCompleted()
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())

                // Stopping during a later focus loss cancels the pending
                // resume but still leaves focus handling consistent.
                shadowAudio.setIsMusicActive(true)
                second.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
                idleMain()
                session.dispatch(MpdPlayback.Command.STOP)
                idleMain()
                assertTrue("events=$events", "cancelled" in events)
                assertFalse(PlaybackFocus.global.isEnabled())
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    @Test
    fun transientFocusLossSuppressesOutputAndRestoresOnGain() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", mpd.port, "Android"))
            val audioManager = context.getSystemService(AudioManager::class.java)
            val shadowAudio = shadowOf(audioManager)
            val events = mutableListOf<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = MpdMediaSession(
                context,
                scope,
                onFocusLost = { resume -> events += "lost:$resume" },
                onFocusRestored = { resume -> events += "restored:$resume" },
                onFocusResumeCancelled = { events += "cancelled" },
            )
            try {
                session.activate()
                val first = awaitFocusRequest(shadowAudio)
                idleMain()

                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                idleMain()
                assertEquals(listOf("lost:true"), events)
                assertFalse(PlaybackFocus.global.isEnabled())

                first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
                idleMain()
                assertTrue("events=$events", "restored:true" in events)
                assertTrue(PlaybackFocus.global.isEnabled())

                session.onFocusResumeCompleted()
                idleMain()
                assertTrue(PlaybackFocus.global.isEnabled())
            } finally {
                session.release()
                scope.cancel()
            }
        }
    }

    private fun awaitFocusRequest(
        shadowAudio: ShadowAudioManager,
    ): ShadowAudioManager.AudioFocusRequest {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline &&
            shadowAudio.lastAudioFocusRequest == null
        ) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(20)
            idleMain()
        }
        val request = shadowAudio.lastAudioFocusRequest
        assertNotNull(request)
        return request!!
    }

    private fun awaitNewFocusRequest(
        shadowAudio: ShadowAudioManager,
        oldRequest: android.media.AudioFocusRequest?,
    ): ShadowAudioManager.AudioFocusRequest {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline &&
            shadowAudio.lastAudioFocusRequest?.audioFocusRequest === oldRequest
        ) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(20)
            idleMain()
        }
        val request = shadowAudio.lastAudioFocusRequest
        assertNotNull(request)
        assertFalse(request!!.audioFocusRequest === oldRequest)
        return request
    }

    private fun advanceMain(millis: Long) {
        val step = 100L
        var elapsed = 0L
        while (elapsed < millis) {
            shadowOf(Looper.getMainLooper()).idleFor(step, TimeUnit.MILLISECONDS)
            idleMain()
            elapsed += step
        }
    }

    private fun awaitCondition(message: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(20)
            idleMain()
            if (condition()) return
        }
        throw AssertionError(message)
    }

    private fun isSessionActive(session: MpdMediaSession): Boolean {
        val field = MpdMediaSession::class.java.getDeclaredField("session")
        field.isAccessible = true
        return (field.get(session) as MediaSession).isActive
    }

    private fun callbacks(session: MpdMediaSession): MediaSession.Callback {
        val field = MpdMediaSession::class.java.getDeclaredField("callbacks")
        field.isAccessible = true
        return field.get(session) as MediaSession.Callback
    }

    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
    }
}
