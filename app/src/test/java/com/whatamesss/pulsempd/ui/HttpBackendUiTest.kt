package com.whatamesss.pulsempd.ui

import android.content.Context
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.FakeMpdServer
import com.whatamesss.pulsempd.mpd.HttpSource
import com.whatamesss.pulsempd.mpd.HttpSourcePreferences
import com.whatamesss.pulsempd.mpd.HttpSourceProbe
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.service.AccessibilitySession
import com.whatamesss.pulsempd.service.AudioBackend
import com.whatamesss.pulsempd.service.BackendPreferences
import com.whatamesss.pulsempd.service.PulseAudioService
import com.whatamesss.pulsempd.service.RemoteKeyDispatcher
import com.whatamesss.pulsempd.service.ServerState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class HttpBackendUiTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun resetState() {
        context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
        MpdPreferences.markDefaultsApplied(context)
        BackendPreferences.save(context, AudioBackend.PULSEAUDIO)
        HttpSourceProbe.resolver = { it }
    }

    @After
    fun resetHooks() {
        RemoteKeyDispatcher.resetForTests()
        AccessibilitySession.resetForTests()
        HttpSourceProbe.resetForTests()
        PulseAudioService.resetHttpPlayerFactoryForTests()
    }

    @Test
    fun pulseAudioIsDefaultAndHttpHostIsDisabledBesideItsRadio() {
        val activity = launch()

        val pulse = activity.view<RadioButton>(R.id.rbPulseAudio)
        val http = activity.view<RadioButton>(R.id.rbHttp)
        val host = activity.view<EditText>(R.id.etHttpHost)

        assertTrue(pulse.isChecked)
        assertFalse(http.isChecked)
        assertTrue(pulse.isEnabled && pulse.isFocusable)
        assertTrue(http.isEnabled && http.isFocusable)
        assertEquals("HTTP source", http.text.toString())
        assertEquals(View.VISIBLE, host.visibility)
        assertEquals("mpd", host.text.toString())
        assertFalse(host.isEnabled)
        assertFalse(host.isFocusable)
        assertEquals("PULSEAUDIO STATUS", activity.view<TextView>(R.id.tvStatusLabel).text.toString())
        assertEquals("LOCAL ADDRESS", activity.view<TextView>(R.id.tvAddressLabel).text.toString())
        assertEquals("Start Pulse server", activity.view<Button>(R.id.btnToggle).text.toString())
        assertEquals("MPD output", activity.view<TextView>(R.id.tvPortLabel).text.toString())
        val pulseRow = activity.view<View>(R.id.layoutPulseRow)
        val portRow = activity.view<View>(R.id.layoutPort)
        assertEquals(pulseRow, pulse.parent)
        assertEquals(pulseRow, portRow.parent)
        assertEquals(portRow, activity.view<View>(R.id.etPort).parent)
        assertTrue(activity.view<EditText>(R.id.etPort).isEnabled)
        assertTrue(activity.view<EditText>(R.id.etMpd).isEnabled)
        val mpdBufferRow = activity.view<View>(R.id.layoutMpdBuffer)
        assertTrue(mpdBufferRow is LinearLayout)
        assertEquals(LinearLayout.VERTICAL, (mpdBufferRow as LinearLayout).orientation)
        assertEquals(activity.view<View>(R.id.layoutMpdRow), activity.view<View>(R.id.etMpd).parent)
        assertEquals(activity.view<View>(R.id.layoutBufferRow), activity.view<View>(R.id.etBuffer).parent)
        assertEquals("MPD server", activity.view<TextView>(R.id.tvMpdLabel).text.toString())
        assertEquals("Buffer (ms)", activity.view<TextView>(R.id.tvBufferLabel).text.toString())
    }

    @Test
    fun selectingHttpPersistsAndEnablesOnlyTheRelevantSettings() {
        val activity = launch()
        val pulse = activity.view<RadioButton>(R.id.rbPulseAudio)
        val http = activity.view<RadioButton>(R.id.rbHttp)
        val host = activity.view<EditText>(R.id.etHttpHost)
        val port = activity.view<EditText>(R.id.etPort)
        val portRow = activity.view<View>(R.id.layoutPort)
        val mpdOutput = activity.view<android.widget.CompoundButton>(R.id.swMpdOutput)

        http.performClick()
        idleMain()

        assertEquals(AudioBackend.HTTP, BackendPreferences.load(context))
        assertTrue(http.isChecked)
        assertFalse(pulse.isChecked)
        assertTrue(host.isEnabled && host.isFocusable)
        assertFalse(port.isEnabled)
        assertFalse(port.isFocusable)
        assertEquals(0.32f, portRow.alpha)
        assertFalse(mpdOutput.isChecked)
        assertFalse(mpdOutput.isEnabled)
        assertFalse(mpdOutput.isFocusable)
        assertEquals(0.32f, mpdOutput.alpha)
        assertEquals("HTTP STREAM STATUS", activity.view<TextView>(R.id.tvStatusLabel).text.toString())
        assertEquals("REMOTE ADDRESS", activity.view<TextView>(R.id.tvAddressLabel).text.toString())
        assertEquals("playback stopped", activity.view<TextView>(R.id.tvStatus).text.toString())
        assertEquals("Play HTTP stream", activity.view<Button>(R.id.btnToggle).text.toString())

        // Tapping the selected radio again must not leave both radios unchecked.
        http.performClick()
        idleMain()
        assertTrue(http.isChecked)
        assertFalse(pulse.isChecked)
        assertEquals(AudioBackend.HTTP, BackendPreferences.load(context))

        pulse.performClick()
        idleMain()
        assertEquals(AudioBackend.PULSEAUDIO, BackendPreferences.load(context))
        assertTrue(pulse.isChecked)
        assertFalse(http.isChecked)
        assertFalse(host.isEnabled)
        assertTrue(port.isEnabled)
        assertEquals(1f, portRow.alpha)
        assertTrue(mpdOutput.isChecked)
        assertTrue(mpdOutput.isEnabled)
        assertEquals(1f, mpdOutput.alpha)
        assertEquals("LOCAL ADDRESS", activity.view<TextView>(R.id.tvAddressLabel).text.toString())
        assertEquals("Server stopped", activity.view<TextView>(R.id.tvStatus).text.toString())
    }

    @Test
    fun selectingHttpDisconnectsTheMpdOutput() {
        FakeMpdServer().use { mpd ->
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            val activity = launch()
            activity.view<RadioButton>(R.id.rbHttp).performClick()
            idleMain()

            mpd.awaitCommand("disableoutput 1")
            assertFalse(activity.view<android.widget.CompoundButton>(R.id.swMpdOutput).isChecked)
        }
    }

    @Test
    fun failedHttpProbeShowsSetHostPortInAmberUntilEdited() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        HttpSourceProbe.resolver = { null }
        val activity = launch()
        val host = activity.view<EditText>(R.id.etHttpHost)

        awaitMain { host.text.isNullOrEmpty() }

        assertEquals("set host:port", host.hint.toString())
        assertEquals(
            ContextCompat.getColor(activity, R.color.source_error),
            host.currentHintTextColor
        )
        assertNotEquals(ContextCompat.getColor(activity, R.color.text_secondary), host.currentHintTextColor)
        assertTrue(host.isEnabled && host.isFocusable)
        assertEquals("Play HTTP stream", activity.view<Button>(R.id.btnToggle).text.toString())

        host.setText("mpd.home.arpa:8123")
        idleMain()

        assertEquals("host:port", host.hint.toString())
        assertEquals(
            ContextCompat.getColor(activity, R.color.text_secondary),
            host.currentHintTextColor
        )
    }

    @Test
    fun streamingStatusShowsPlayingAndAudioFormat() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        HttpSourcePreferences.save(context, HttpSource("mpd", 8000))
        FakeMpdServer().use { mpd ->
            mpd.audio = "32000:f:2"
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "hisense"),
            )
            val activity = launch()

            invokeOnStateChanged(activity, ServerState.Streaming(HttpSource("mpd", 8000)))
            awaitMain {
                activity.view<TextView>(R.id.tvStatus).text.toString() ==
                    "playing 32:32k"
            }

            assertEquals(
                "playing 32:32k",
                activity.view<TextView>(R.id.tvStatus).text.toString(),
            )
            assertEquals(1f, activity.view<View>(R.id.layoutNowPlaying).alpha)
            assertEquals(
                "REMOTE ADDRESS",
                activity.view<TextView>(R.id.tvAddressLabel).text.toString(),
            )
            assertEquals(
                "http://mpd:8000",
                activity.view<TextView>(R.id.tvAddress).text.toString(),
            )
        }
    }

    @Test
    fun streamStoppingKeepsHttpSourceAndShowsYellowWarning() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        HttpSourcePreferences.save(context, HttpSource("mpd", 8000))
        val activity = launch()
        val host = activity.view<EditText>(R.id.etHttpHost)
        val status = activity.view<TextView>(R.id.tvStatus)

        invokeOnStateChanged(activity, ServerState.Streaming(HttpSource("mpd", 8000)))
        idleMain()
        invokeOnStateChanged(activity, ServerState.StreamStopped(HttpSource("mpd", 8000)))
        idleMain()

        assertEquals("stream stopped", status.text.toString())
        assertEquals(
            ContextCompat.getColor(activity, R.color.source_error),
            status.currentTextColor,
        )
        assertEquals("HTTP STREAM STATUS", activity.view<TextView>(R.id.tvStatusLabel).text.toString())
        assertEquals("REMOTE ADDRESS", activity.view<TextView>(R.id.tvAddressLabel).text.toString())
        assertEquals("http://mpd:8000", activity.view<TextView>(R.id.tvAddress).text.toString())
        assertEquals("mpd", host.text.toString())
        assertEquals("host:port", host.hint.toString())
        assertEquals(
            ContextCompat.getColor(activity, R.color.text_secondary),
            host.currentHintTextColor,
        )
        assertTrue(host.isEnabled && host.isFocusable && host.isFocusableInTouchMode)
        assertEquals("Play HTTP stream", activity.view<Button>(R.id.btnToggle).text.toString())
    }

    @Test
    fun nowPlayingRowDimsWhenHttpStreamIsNotPlaying() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        MpdPreferences.save(
            context,
            MpdPreferences.Config("127.0.0.1", 6600, "hisense")
        )
        val activity = launch()

        assertEquals(View.VISIBLE, activity.view<View>(R.id.layoutNowPlaying).visibility)
        assertEquals("MPD output off", activity.view<TextView>(R.id.tvNowPlaying).text.toString())
        assertEquals(0.32f, activity.view<View>(R.id.layoutNowPlaying).alpha)
    }

    @Test
    fun streamErrorsAlsoShowFailureHint() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        val activity = launch()
        val host = activity.view<EditText>(R.id.etHttpHost)

        invokeOnStateChanged(activity, ServerState.Error("HTTP stream failed"))
        idleMain()

        assertTrue(host.text.isNullOrEmpty())
        assertEquals("set host:port", host.hint.toString())
        assertEquals(
            ContextCompat.getColor(activity, R.color.source_error),
            host.currentHintTextColor
        )
        assertEquals(
            "Error: HTTP stream failed",
            activity.view<TextView>(R.id.tvStatus).text.toString()
        )
    }

    @Test
    fun streamingLocksSettingsAndMovesFocusToStopButton() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        val activity = launch()
        val host = activity.view<EditText>(R.id.etHttpHost)
        val pulse = activity.view<RadioButton>(R.id.rbPulseAudio)
        val http = activity.view<RadioButton>(R.id.rbHttp)
        val port = activity.view<EditText>(R.id.etPort)
        val mpd = activity.view<EditText>(R.id.etMpd)
        val buffer = activity.view<EditText>(R.id.etBuffer)
        val boot = activity.view<View>(R.id.cbStartAtBoot)
        val remote = activity.view<View>(R.id.cbRemoteControl)
        val toggle = activity.view<Button>(R.id.btnToggle)

        host.requestFocus()
        idleMain()
        assertTrue(host.isFocused)

        invokeOnStateChanged(activity, ServerState.Streaming(HttpSource("mpd", 8000)))
        idleMain()

        assertEquals("playing", activity.view<TextView>(R.id.tvStatus).text.toString())
        assertEquals("http://mpd:8000", activity.view<TextView>(R.id.tvAddress).text.toString())
        assertEquals("Stop HTTP stream", toggle.text.toString())
        assertTrue(toggle.isFocused)

        listOf(pulse, http, host, port, mpd, buffer).forEach { view ->
            assertFalse("${view.id} should be disabled", view.isEnabled)
            assertFalse("${view.id} should not be focusable", view.isFocusable)
        }
        assertTrue(boot.isEnabled && boot.isFocusable)
        val found = toggle.focusSearch(View.FOCUS_DOWN) ?: toggle.focusSearch(View.FOCUS_UP)
        assertFalse(found === host || found === port || found === mpd || found === buffer)

        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()

        assertTrue(pulse.isEnabled && pulse.isFocusable)
        assertTrue(http.isEnabled && http.isFocusable)
        assertTrue(host.isEnabled && host.isFocusable)
        assertTrue(host.isFocusableInTouchMode)
        assertFalse(port.isEnabled)
        assertTrue(mpd.isEnabled && mpd.isFocusable)
        assertTrue(mpd.isFocusableInTouchMode)
        assertTrue(buffer.isEnabled && buffer.isFocusable)
        assertTrue(buffer.isFocusableInTouchMode)
        assertTrue(remote.isEnabled && remote.isFocusable)
        assertTrue(boot.isEnabled && boot.isFocusable)
        assertEquals("playback stopped", activity.view<TextView>(R.id.tvStatus).text.toString())
        assertEquals("Play HTTP stream", toggle.text.toString())
    }

    @Test
    fun dpadSelectsBackendAndSkipsTheDisabledHttpHostInPulseMode() {
        val activity = launch()
        val pulse = activity.view<RadioButton>(R.id.rbPulseAudio)
        val http = activity.view<RadioButton>(R.id.rbHttp)
        val host = activity.view<EditText>(R.id.etHttpHost)
        val port = activity.view<EditText>(R.id.etPort)
        val mpd = activity.view<EditText>(R.id.etMpd)

        assertEquals(R.id.rbHttp, pulse.nextFocusDownId)
        assertEquals(R.id.etPort, pulse.nextFocusRightId)
        assertEquals(R.id.etPort, http.nextFocusDownId)
        assertEquals(View.NO_ID, http.nextFocusRightId)
        assertEquals(R.id.etMpd, host.nextFocusDownId)
        assertEquals(R.id.etMpd, port.nextFocusDownId)
        assertEquals(R.id.etPort, mpd.nextFocusUpId)
        assertEquals(
            R.id.etPort,
            activity.view<View>(R.id.etBuffer).nextFocusUpId
        )

        http.requestFocus()
        idleMain()
        dispatchCenter(activity)
        awaitMain { http.isChecked }

        assertEquals(AudioBackend.HTTP, BackendPreferences.load(context))
        assertEquals(R.id.etMpd, http.nextFocusDownId)
        assertEquals(R.id.etHttpHost, http.nextFocusRightId)
        assertEquals(View.NO_ID, pulse.nextFocusRightId)
        assertEquals(R.id.etHttpHost, mpd.nextFocusUpId)
        assertEquals(
            R.id.etHttpHost,
            activity.view<View>(R.id.etBuffer).nextFocusUpId
        )
        assertEquals(R.id.rbPulseAudio, host.nextFocusUpId)

        // A second center press on the selected radio keeps it selected.
        dispatchCenter(activity)
        idleMain()
        assertTrue(http.isChecked)
        assertFalse(pulse.isChecked)

        pulse.requestFocus()
        idleMain()
        dispatchCenter(activity)
        awaitMain { pulse.isChecked }
        assertEquals(AudioBackend.PULSEAUDIO, BackendPreferences.load(context))
    }

    @Test
    fun httpSelectionSurvivesActivityRecreation() {
        val firstController = Robolectric.buildActivity(MainActivity::class.java).setup()
        firstController.get().view<RadioButton>(R.id.rbHttp).performClick()
        awaitMain { firstController.get().view<RadioButton>(R.id.rbHttp).isChecked }
        firstController.pause().stop().destroy()

        val second = launch()

        assertEquals(AudioBackend.HTTP, BackendPreferences.load(context))
        assertTrue(second.view<RadioButton>(R.id.rbHttp).isChecked)
        assertTrue(second.view<EditText>(R.id.etHttpHost).isEnabled)
        assertFalse(second.view<EditText>(R.id.etPort).isEnabled)
    }

    @Test
    fun onPauseSavesServerOutputPortAndHttpSource() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        var controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        idleMain()

        activity.view<EditText>(R.id.etHttpHost).setText("http://other:9000/stream")
        activity.view<EditText>(R.id.etMpd).setText("mpd.home.arpa:6601")
        activity.view<EditText>(R.id.etPort).setText("hisense:4714")
        controller.pause()
        idleMain()

        assertEquals(HttpSource("other", 9000), HttpSourcePreferences.load(context))
        val mpd = MpdPreferences.load(context)
        assertEquals("mpd.home.arpa", mpd.host)
        assertEquals(6601, mpd.port)
        assertEquals("hisense", mpd.outputName)
        assertEquals("mpd.home.arpa:6601", activity.view<EditText>(R.id.etMpd).text.toString())
        assertEquals(4714, PortPreferences.load(context))
    }

    @Test
    fun onPauseAcceptsDefaultMpdServerPortWithoutShowingIt() {
        var controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        idleMain()

        activity.view<EditText>(R.id.etMpd).setText("mpd:6600")
        controller.pause()
        idleMain()

        val mpd = MpdPreferences.load(context)
        assertEquals("mpd", mpd.host)
        assertEquals(MpdPreferences.DEFAULT_PORT, mpd.port)
        assertEquals("mpd", activity.view<EditText>(R.id.etMpd).text.toString())
    }

    @Test
    fun portraitMpdAndBufferUseOwnRowsAndDimTogether() {
        val activity = launch()
        val row = activity.view<LinearLayout>(R.id.layoutMpdBuffer)
        val mpdRow = activity.view<LinearLayout>(R.id.layoutMpdRow)
        val bufferRow = activity.view<LinearLayout>(R.id.layoutBufferRow)
        val port = activity.view<View>(R.id.etPort)
        val mpd = activity.view<View>(R.id.etMpd)
        val buffer = activity.view<View>(R.id.etBuffer)
        val bufferLabel = activity.view<View>(R.id.tvBufferLabel)
        val mpdLabel = activity.view<View>(R.id.tvMpdLabel)

        assertEquals(LinearLayout.VERTICAL, row.orientation)
        assertEquals(2, row.childCount)
        assertTrue(row.getChildAt(0) === mpdRow)
        assertTrue(row.getChildAt(1) === bufferRow)
        assertEquals(LinearLayout.HORIZONTAL, mpdRow.orientation)
        assertTrue(mpdRow.getChildAt(0) === mpdLabel)
        assertTrue(mpdRow.getChildAt(1) === mpd)
        assertEquals(LinearLayout.HORIZONTAL, bufferRow.orientation)
        assertTrue(bufferRow.getChildAt(0) === bufferLabel)
        assertTrue(bufferRow.getChildAt(1) === buffer)
        assertTrue(mpd.width > 0)
        assertTrue(buffer.right <= row.right)
        assertEquals(
            activity.view<TextView>(R.id.tvPortLabel).textSize,
            activity.view<TextView>(R.id.tvBufferLabel).textSize,
        )
        assertEquals(
            activity.view<EditText>(R.id.etPort).textSize,
            activity.view<EditText>(R.id.etBuffer).textSize,
        )
        assertEquals(1f, bufferLabel.alpha)
        assertEquals(1f, mpdLabel.alpha)

        invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
        idleMain()
        assertEquals(0.32f, bufferLabel.alpha)
        assertEquals(0.32f, buffer.alpha)
        assertEquals(0.32f, mpdLabel.alpha)
        assertEquals(0.32f, mpd.alpha)
        assertEquals(0.32f, activity.view<View>(R.id.layoutPort).alpha)
        assertEquals(1f, port.alpha)

        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        assertEquals(1f, bufferLabel.alpha)
        assertEquals(1f, mpdLabel.alpha)
        assertTrue(port.isEnabled)
    }

    @Test
    fun portraitSubtitleIsCenteredOnScreen() {
        val activity = launch()
        assertSubtitleCenteredOnScreen(activity)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun landscapeSubtitleIsCenteredOnScreenNotBetweenTitleAndUsb() {
        val activity = launch()
        assertSubtitleCenteredOnScreen(activity)
    }

    private fun assertSubtitleCenteredOnScreen(activity: MainActivity) {
        val subtitle = activity.view<TextView>(R.id.tvSubtitle)
        val params = subtitle.layoutParams as ConstraintLayout.LayoutParams
        assertEquals(ConstraintLayout.LayoutParams.PARENT_ID, params.startToStart)
        assertEquals(ConstraintLayout.LayoutParams.PARENT_ID, params.endToEnd)
        assertEquals(ConstraintLayout.LayoutParams.UNSET, params.startToEnd)
        assertEquals(ConstraintLayout.LayoutParams.UNSET, params.endToStart)
        assertEquals(Gravity.CENTER_HORIZONTAL, subtitle.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    @Test
    fun portraitTogglesAndMpdBufferRowKeepControlsOrdered() {
        val activity = launch()
        val remoteRow = activity.view<LinearLayout>(R.id.layoutRemote)
        val optionsRow = activity.view<WrappingRowLayout>(R.id.layoutRemoteOptions)
        val mpdBufferRow = activity.view<LinearLayout>(R.id.layoutMpdBuffer)

        assertEquals(LinearLayout.VERTICAL, remoteRow.orientation)
        assertTrue(remoteRow.getChildAt(0) === activity.view<View>(R.id.swMpdOutput))
        assertTrue(remoteRow.getChildAt(1) === optionsRow)
        assertTrue(optionsRow.getChildAt(0) === activity.view<View>(R.id.cbRemoteControl))
        assertTrue(optionsRow.getChildAt(1) === activity.view<View>(R.id.cbStartAtBoot))
        assertEquals(2, optionsRow.childCount)
        val mpdSwitch = activity.view<androidx.appcompat.widget.SwitchCompat>(R.id.swMpdOutput)
        assertTrue(mpdSwitch.thumbTintList != null)
        assertTrue(mpdSwitch.trackTintList != null)
        assertEquals(LinearLayout.VERTICAL, mpdBufferRow.orientation)
        val mpdRow = activity.view<LinearLayout>(R.id.layoutMpdRow)
        val bufferRow = activity.view<LinearLayout>(R.id.layoutBufferRow)
        assertTrue(mpdBufferRow.getChildAt(0) === mpdRow)
        assertTrue(mpdBufferRow.getChildAt(1) === bufferRow)
        assertEquals("MPD server", (mpdRow.getChildAt(0) as TextView).text.toString())
        assertTrue(mpdRow.getChildAt(1) === activity.view<View>(R.id.etMpd))
        assertEquals("Buffer (ms)", (bufferRow.getChildAt(0) as TextView).text.toString())
        assertTrue(bufferRow.getChildAt(1) === activity.view<View>(R.id.etBuffer))
        assertEquals("Remote service", activity.view<TextView>(R.id.cbRemoteControl).text.toString())
        assertEquals("Start at boot", activity.view<TextView>(R.id.cbStartAtBoot).text.toString())
        assertEquals("MPD output", activity.view<TextView>(R.id.swMpdOutput).text.toString())
        val minHeight = activity.resources.getDimensionPixelSize(R.dimen.remote_row_min_height)
        assertTrue(activity.view<View>(R.id.swMpdOutput).height >= minHeight)
        assertTrue(activity.view<View>(R.id.cbRemoteControl).height >= minHeight)
        assertTrue(activity.view<View>(R.id.cbStartAtBoot).height >= minHeight)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun landscapeCompactRowKeepsMpdAndBufferTogether() {
        val activity = launch()
        val row = activity.view<LinearLayout>(R.id.layoutMpdBuffer)

        assertEquals("MPD server", (row.getChildAt(0) as TextView).text.toString())
        assertTrue(row.getChildAt(1) === activity.view<View>(R.id.etMpd))
        assertEquals("Buffer (ms)", (row.getChildAt(2) as TextView).text.toString())
        assertTrue(row.getChildAt(3) === activity.view<View>(R.id.etBuffer))
        assertEquals(4, row.childCount)
        val remoteRow = activity.view<WrappingRowLayout>(R.id.layoutRemote)
        assertEquals(3, remoteRow.childCount)
        assertTrue(remoteRow.getChildAt(0) === activity.view<View>(R.id.swMpdOutput))
        assertTrue(remoteRow.getChildAt(1) === activity.view<View>(R.id.cbRemoteControl))
        assertTrue(remoteRow.getChildAt(2) === activity.view<View>(R.id.cbStartAtBoot))
        val minHeight = activity.resources.getDimensionPixelSize(R.dimen.remote_row_min_height)
        assertTrue(activity.view<View>(R.id.swMpdOutput).height >= minHeight)
        assertTrue(activity.view<View>(R.id.cbRemoteControl).height >= minHeight)
        assertTrue(activity.view<View>(R.id.cbStartAtBoot).height >= minHeight)
        val mpdSwitch = activity.view<androidx.appcompat.widget.SwitchCompat>(R.id.swMpdOutput)
        assertTrue(mpdSwitch.thumbTintList != null)
        assertTrue(mpdSwitch.trackTintList != null)
        assertEquals(
            activity.view<TextView>(R.id.tvPortLabel).textSize,
            activity.view<TextView>(R.id.tvBufferLabel).textSize,
        )
        assertEquals(
            activity.view<EditText>(R.id.etPort).textSize,
            activity.view<EditText>(R.id.etBuffer).textSize,
        )
    }

    @Test
    @Config(qualifiers = "w100dp-h600dp-port")
    fun portraitRemoteOptionsWrapOntoNewLineWhenTooNarrow() {
        val activity = launch()
        val options = activity.view<WrappingRowLayout>(R.id.layoutRemoteOptions)
        val remote = activity.view<View>(R.id.cbRemoteControl)
        val startAtBoot = activity.view<View>(R.id.cbStartAtBoot)

        assertTrue(options.width > 0)
        assertTrue(
            "ow=${options.width} rw=${remote.width} sw=${startAtBoot.width} " +
                "rt=${remote.top} st=${startAtBoot.top}",
            startAtBoot.top > remote.top
        )
        assertTrue(remote.left >= options.left && remote.right <= options.right)
        assertTrue(startAtBoot.left >= options.left && startAtBoot.right <= options.right)
    }

    private fun launch(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idleMain()
        return activity
    }

    private fun dispatchCenter(activity: MainActivity) {
        activity.dispatchKeyEvent(
            KeyEvent(40_000, 40_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        )
        activity.dispatchKeyEvent(
            KeyEvent(40_000, 40_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        )
    }

    private fun invokeOnStateChanged(activity: MainActivity, state: ServerState) {
        val method = MainActivity::class.java.getDeclaredMethod(
            "onStateChanged",
            ServerState::class.java
        )
        method.isAccessible = true
        method.invoke(activity, state)
    }

    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awaitMain(timeoutMs: Long = 3_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idleMain()
            if (condition()) return
            Thread.sleep(10)
        }
        idleMain()
        assertTrue("UI condition was not met", condition())
    }

    private inline fun <reified T : View> MainActivity.view(id: Int): T = findViewById(id)
}
