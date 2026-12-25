package com.whatamesss.pulsempd.service

import android.app.Application
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.audio.HttpStreamPlayer
import com.whatamesss.pulsempd.audio.PlaybackFocus
import com.whatamesss.pulsempd.mpd.FakeMpdServer
import com.whatamesss.pulsempd.mpd.HttpSource
import com.whatamesss.pulsempd.mpd.HttpSourcePreferences
import com.whatamesss.pulsempd.mpd.HttpSourceProbe
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.ui.StartupPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class HttpBackendServiceTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val context: Context get() = app

    @Before
    fun resetState() {
        context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ServerRunState.markStopped(context)
        MpdPreferences.markDefaultsApplied(context)
        BackendPreferences.save(context, AudioBackend.PULSEAUDIO)
        AccessibilitySession.resetForTests()
        PlaybackFocus.global.resetForTests()
        HttpSourceProbe.resetForTests()
        HttpSourceProbe.resolver = { it }
        PulseAudioService.resetHttpPlayerFactoryForTests()
    }

    @After
    fun resetHooks() {
        HttpSourceProbe.resetForTests()
        PulseAudioService.resetHttpPlayerFactoryForTests()
        AccessibilitySession.resetForTests()
    }

    @Test
    fun httpBackendStreamsResolvedSourceWithoutOpeningPulseSocket() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        HttpSourcePreferences.save(context, HttpSource("mpd", 8000))
        HttpSourceProbe.resolver = { source -> source.copy(host = "${source.host}.home.arpa") }
        val players = installPlayers()
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        try {
            service.startServer(4713)
            awaitCondition("HTTP stream did not start") { service.state is ServerState.Streaming }

            val state = service.state as ServerState.Streaming
            assertEquals(HttpSource("mpd.home.arpa", 8000), state.source)
            assertEquals("http://mpd.home.arpa:8000", players.single().playUrl)
            assertNull(getPrivateField(service, "serverSocket"))
            assertTrue(ServerRunState.isWanted(context))
            assertTrue(ServerRunState.port(context) == 4713)

            val notification = shadowOf(service).lastForegroundNotification
            assertNotNull(notification)
            assertEquals(
                "HTTP Audio Stream",
                notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
            )

            service.stopServer()
            assertTrue(service.state is ServerState.Idle)
            assertEquals(1, players.single().stopCount)
            assertFalse(ServerRunState.isWanted(context))
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun httpStopImmediatelyReleasesPlayerAndShowsStreamStopped() {
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            BackendPreferences.save(context, AudioBackend.HTTP)
            HttpSourcePreferences.save(context, HttpSource("mpd", 8000))
            val players = installPlayers()
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                service.startServer(4713)
                awaitCondition("HTTP stream did not start") {
                    service.state is ServerState.Streaming
                }
                val player = players.single()

                service.sendRemoteCommand(MpdPlayback.Command.STOP)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1, player.stopCount)
                assertTrue(service.state is ServerState.StreamStopped)

                mpd.awaitCommand("stop")
                awaitCondition("HTTP stop did not finish") {
                    service.state is ServerState.StreamStopped &&
                        !ServerRunState.isWanted(context)
                }
            } finally {
                service.stopServer()
            }
        }
    }

    @Test
    fun httpNextAndPreviousDropConnectionThenReconnectFreshPlayer() {
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            BackendPreferences.save(context, AudioBackend.HTTP)
            HttpSourcePreferences.save(context, HttpSource("mpd", 8000))
            val players = installPlayers()
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                service.startServer(4713)
                awaitCondition("HTTP stream did not start") {
                    service.state is ServerState.Streaming
                }
                val first = players.single()

                service.sendRemoteCommand(MpdPlayback.Command.NEXT)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1, first.stopCount)
                mpd.awaitCommand("next")
                awaitCondition("HTTP player did not reconnect after next") {
                    players.size == 2 && service.state is ServerState.Streaming
                }
                assertEquals("http://mpd:8000", players[1].playUrl)
                assertTrue(ServerRunState.isWanted(context))

                service.sendRemoteCommand(MpdPlayback.Command.PREVIOUS)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1, players[1].stopCount)
                mpd.awaitCommand("previous")
                awaitCondition("HTTP player did not reconnect after previous") {
                    players.size == 3 && service.state is ServerState.Streaming
                }
                assertEquals("http://mpd:8000", players[2].playUrl)
            } finally {
                service.stopServer()
            }
        }
    }

    @Test
    fun unreachableHttpSourceShowsErrorAndNeverCreatesPlayer() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        HttpSourceProbe.resolver = { null }
        val players = installPlayers()
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        try {
            service.startServer(4713)
            awaitCondition("HTTP source failure did not surface") {
                service.state is ServerState.Error
            }

            assertEquals("HTTP source not reachable", (service.state as ServerState.Error).message)
            assertTrue(players.isEmpty())
            assertNull(getPrivateField(service, "serverSocket"))
            assertFalse(ServerRunState.isWanted(context))
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun playerErrorAfterStreamingShowsStreamStoppedAndKeepsSource() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        HttpSourcePreferences.save(context, HttpSource("mpd", 8000))
        val players = installPlayers()
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        try {
            service.startServer(4713)
            awaitCondition("HTTP stream did not start") { service.state is ServerState.Streaming }
            val player = players.single()

            player.fail("HTTP stream ended")
            awaitCondition("Stream stop did not surface") {
                service.state is ServerState.StreamStopped
            }

            val stopped = service.state as ServerState.StreamStopped
            assertEquals(HttpSource("mpd", 8000), stopped.source)
            assertEquals(1, player.stopCount)
            assertFalse(ServerRunState.isWanted(context))
            assertEquals(HttpSource("mpd", 8000), HttpSourcePreferences.load(context))
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun playerErrorWhilePreparingMovesToError() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        val players = installPlayers(autoError = "HTTP player error")
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        try {
            service.startServer(4713)
            awaitCondition("Prepare error did not surface") { service.state is ServerState.Error }

            assertEquals("HTTP player error", (service.state as ServerState.Error).message)
            assertEquals(1, players.single().stopCount)
            assertFalse(ServerRunState.isWanted(context))
        } finally {
            service.stopServer()
        }
    }

    @Test
    fun httpBackendDoesNotEnableMpdPulseOutput() {
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            BackendPreferences.save(context, AudioBackend.HTTP)
            installPlayers()
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            try {
                service.startServer(4713)
                awaitCondition("HTTP stream did not start") {
                    service.state is ServerState.Streaming
                }
                Thread.sleep(100)
                assertTrue(mpd.commands.none { it == "enableoutput 1" })
                mpd.awaitCommand("disableoutput 1")

                service.stopServer()
                assertTrue(service.state is ServerState.Idle)
                assertTrue(mpd.commands.none { it == "enableoutput 1" })
            } finally {
                service.stopServer()
            }
        }
    }

    @Test
    fun stickyRestartResumesSelectedHttpBackend() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        HttpSourcePreferences.save(context, HttpSource("127.0.0.1", 8123))
        val players = installPlayers()
        val first = Robolectric.buildService(PulseAudioService::class.java).create().get()
        first.startServer(4713)
        awaitCondition("First HTTP stream did not start") {
            first.state is ServerState.Streaming
        }
        // An Android kill destroys the service without clearing ServerRunState.
        first.onDestroy()
        assertTrue(first.state is ServerState.Idle)

        val second = Robolectric.buildService(PulseAudioService::class.java).create().get()
        try {
            second.onStartCommand(null, 0, 1)
            awaitCondition("Sticky restart did not resume HTTP") {
                second.state is ServerState.Streaming
            }

            assertEquals(2, players.size)
            assertEquals("http://127.0.0.1:8123", players.last().playUrl)
            assertNull(getPrivateField(second, "serverSocket"))
        } finally {
            second.stopServer()
        }
    }

    @Test
    fun bootCompletedStartsSelectedHttpBackend() {
        assertBootOrUpdateStartsHttp(Intent.ACTION_BOOT_COMPLETED) {
            StartupPreferences.setEnabled(context, true)
        }
    }

    @Test
    fun packageReplacedRestartsSelectedHttpBackendWhenRunning() {
        assertBootOrUpdateStartsHttp(Intent.ACTION_MY_PACKAGE_REPLACED) {
            ServerRunState.markStarted(context, 4713)
        }
    }

    @Test
    fun backingOutRemembersHttpBackendForNextLaunch() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        assertEquals(AudioBackend.HTTP, getPrivateField(service, "activeBackend"))
        service.onDestroy()
    }

    private fun assertBootOrUpdateStartsHttp(action: String, arrange: () -> Unit) {
        arrange()
        BackendPreferences.save(context, AudioBackend.HTTP)
        HttpSourcePreferences.save(context, HttpSource("127.0.0.1", 8123))
        val players = installPlayers()

        BootReceiver().onReceive(context, Intent(action).setPackage(context.packageName))

        val started = shadowOf(app).nextStartedService
        assertNotNull("BootReceiver did not start the service", started)
        assertEquals(PulseAudioService.ACTION_START, started.action)

        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        try {
            service.onStartCommand(started, 0, 1)
            awaitCondition("Selected HTTP backend did not start") {
                service.state is ServerState.Streaming
            }
            assertEquals("http://127.0.0.1:8123", players.single().playUrl)
        } finally {
            service.stopServer()
        }
    }

    private fun installPlayers(
        autoError: String? = null,
    ): MutableList<FakeHttpPlayer> {
        val players = mutableListOf<FakeHttpPlayer>()
        PulseAudioService.httpPlayerFactory = {
            FakeHttpPlayer(autoError).also(players::add)
        }
        return players
    }

    private fun awaitCondition(
        message: String,
        timeoutMs: Long = 5_000,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        if (condition()) return
        fail(message)
    }

    private fun getPrivateField(target: Any, name: String): Any? {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target)
    }

    private class FakeHttpPlayer(
        private val autoError: String? = null,
    ) : HttpStreamPlayer {
        var playUrl: String? = null
            private set
        var stopCount = 0
            private set
        var pauseCount = 0
            private set
        var resumeCount = 0
            private set
        private var onError: ((String) -> Unit)? = null

        override fun play(
            url: String,
            onStarted: () -> Unit,
            onError: (String) -> Unit,
        ) {
            playUrl = url
            this.onError = onError
            if (autoError != null) {
                onError(autoError)
            } else {
                onStarted()
            }
        }

        fun fail(message: String) {
            onError?.invoke(message)
        }

        override fun pause() {
            pauseCount++
        }

        override fun resume() {
            resumeCount++
        }

        override fun stopAndRelease() {
            stopCount++
        }
    }
}
