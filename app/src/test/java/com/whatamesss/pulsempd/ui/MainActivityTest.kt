package com.whatamesss.pulsempd.ui

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.FakeMpdServer
import com.whatamesss.pulsempd.mpd.HttpSource
import com.whatamesss.pulsempd.mpd.HttpSourcePreferences
import com.whatamesss.pulsempd.mpd.HttpSourceProbe
import com.whatamesss.pulsempd.mpd.MpdOutputPreferences
import com.whatamesss.pulsempd.mpd.MpdPreferences
import java.util.concurrent.TimeUnit
import com.whatamesss.pulsempd.service.AccessibilitySession
import com.whatamesss.pulsempd.service.AudioBackend
import com.whatamesss.pulsempd.service.BackendPreferences
import com.whatamesss.pulsempd.service.PulseAudioService
import com.whatamesss.pulsempd.service.RemoteKeyDispatcher
import com.whatamesss.pulsempd.service.ServerRunState
import com.whatamesss.pulsempd.service.ServerState
import io.mockk.every
import io.mockk.mockk
import org.robolectric.shadows.ShadowAudioManager
import org.robolectric.shadows.ShadowBluetoothAdapter

@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass")
class MainActivityTest {

    @After
    fun resetRemoteDispatcher() {
        RemoteKeyDispatcher.resetForTests()
        AccessibilitySession.resetForTests()
        HttpSourceProbe.resetForTests()
        HostNames.clearCacheForTests()
        ServerRunState.markStopped(ApplicationProvider.getApplicationContext())
    }

    @Before
    fun useLightMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("pulsempd_accessibility", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        BackendPreferences.save(context, AudioBackend.PULSEAUDIO)
        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
        MpdPreferences.markDefaultsApplied(context)
        HttpSourceProbe.resolver = { it }
    }

    @Test
    fun stateRenderingUpdatesUiForAllStates() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        assertEquals("Start Pulse server", activity.view<Button>(R.id.btnToggle).text.toString())
        assertEquals("Server stopped", activity.view<TextView>(R.id.tvStatus).text.toString())

        invokeOnStateChanged(activity, ServerState.Starting)
        idleMain()
        assertEquals(
            "Stop Pulse server",
            activity.view<Button>(R.id.btnToggle).text.toString()
        )
        assertEquals("Starting…", activity.view<TextView>(R.id.tvStatus).text.toString())

        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        idleMain()
        assertEquals("127.0.0.1:4713", activity.view<TextView>(R.id.tvAddress).text.toString())
        assertEquals("Client: None", activity.view<TextView>(R.id.tvStatus).text.toString())

        invokeOnStateChanged(activity, ServerState.ClientConnected("127.0.0.1", "127.0.0.1", 4713))
        idleMain()
        assertTrue(activity.view<TextView>(R.id.tvStatus).text.toString().contains("Client: 127.0.0.1"))
        assertEquals("127.0.0.1:4713", activity.view<TextView>(R.id.tvAddress).text.toString())

        invokeOnStateChanged(activity, ServerState.Error("boom"))
        idleMain()
        assertEquals("Error: boom", activity.view<TextView>(R.id.tvStatus).text.toString())
    }

    @Test
    fun clientNoneStatusIsNotGreenButConnectedClientIs() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val status = activity.view<TextView>(R.id.tvStatus)
        val neutral = activity.getColor(R.color.text_primary)
        val green = activity.getColor(R.color.status_ok)

        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        idleMain()
        assertEquals("Client: None", status.text.toString())
        assertEquals(neutral, status.currentTextColor)
        assertNotEquals(green, status.currentTextColor)

        invokeOnStateChanged(
            activity,
            ServerState.ClientConnected("127.0.0.1", "127.0.0.1", 4713)
        )
        idleMain()
        assertEquals(green, status.currentTextColor)
    }

    @Test
    fun cachedHostNamesAvoidRawIpFlashesAcrossStateChanges() {
        HostNames.cacheHost("127.0.0.1", "pixel")
        HostNames.cacheHost("10.0.0.5", "laptop")
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        idleMain()
        assertEquals("pixel:4713", activity.view<TextView>(R.id.tvAddress).text.toString())

        invokeOnStateChanged(
            activity,
            ServerState.ClientConnected("10.0.0.5", "127.0.0.1", 4713, "16:44.1k")
        )
        idleMain()
        assertEquals(
            "Client: laptop 16:44.1k",
            activity.view<TextView>(R.id.tvStatus).text.toString()
        )
        assertEquals("pixel:4713", activity.view<TextView>(R.id.tvAddress).text.toString())
    }

    @Test
    fun connectedClientFormatIsShownRightAfterName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Client: mpd 16:44.1k", clientStatusText(context, "mpd", "16:44.1k").toString())
        assertEquals("Client: mpd", clientStatusText(context, "mpd", "").toString())
        assertEquals("playing 16:44.1k", httpStreamStatus(context, "16:44.1k").toString())
        assertEquals("playing", httpStreamStatus(context, "").toString())

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        invokeOnStateChanged(
            activity,
            ServerState.ClientConnected("127.0.0.1", "127.0.0.1", 4713, "16:44.1k")
        )
        idleMain()
        val status = activity.view<TextView>(R.id.tvStatus).text
        assertTrue(status.toString().contains(" 16:44.1k"))
        val span = (status as android.text.Spanned).getSpans(
            0,
            status.length,
            android.text.style.ForegroundColorSpan::class.java
        ).single()
        assertEquals(
            activity.getColor(R.color.text_secondary),
            span.foregroundColor
        )
    }

    @Test
    fun toggleButtonMentionsMpdOnlyWhenConfigured() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val button = activity.view<Button>(R.id.btnToggle)
        assertEquals("Start Pulse server", button.text.toString())

        activity.view<EditText>(R.id.etMpd).setText("mpd")
        activity.view<EditText>(R.id.etPort).setText("mpd-out:4713")
        idleMain()
        assertEquals("Start Pulse server and enable MPD output", button.text.toString())

        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        idleMain()
        assertEquals("Stop Pulse server and disable MPD output", button.text.toString())

        activity.view<EditText>(R.id.etPort).setText(":4713")
        idleMain()
        assertEquals("Stop Pulse server", button.text.toString())
    }

    @Test
    fun toggleButtonIsFocusedAtLaunch() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        assertTrue(activity.view<Button>(R.id.btnToggle).isFocused)
    }

    @Test
    fun toggleServerWithNoBoundServiceIsNoOp() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setPrivateField(activity, "service", null)

        val m = MainActivity::class.java.getDeclaredMethod("toggleServer")
        m.isAccessible = true
        m.invoke(activity)

        assertTrue(activity.view<TextView>(R.id.tvStatus).text.isNotEmpty())
    }

    @Test
    fun onRequestPermissionsResultDeniedShowsMessage() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.onRequestPermissionsResult(
            100,
            arrayOf("android.permission.POST_NOTIFICATIONS"),
            intArrayOf(PackageManager.PERMISSION_DENIED)
        )
        idleMain()
        assertEquals("Notification permission required", activity.view<TextView>(R.id.tvStatus).text.toString())
    }

    @Test
    fun batteryExemptionRequestedOnLaunch() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, intent.action)
        assertEquals("package:${activity.packageName}", intent.data.toString())
    }

    @Test
    fun batteryExemptionNotRequestedWhenAlreadyExempt() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(powerManager).setIgnoringBatteryOptimizations(app.packageName, true)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun bufferFieldLoadsAndSavesPreference() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BufferPreferences.save(context, 1_500)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val field = activity.view<EditText>(R.id.etBuffer)
        assertEquals("1500", field.text.toString())

        field.setText("2500")
        field.onEditorAction(EditorInfo.IME_ACTION_DONE)
        idleMain()

        assertEquals(2_500, BufferPreferences.load(context))
        assertEquals("2500", field.text.toString())
    }

    @Test
    fun bufferFieldClampsOutOfRangeInput() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BufferPreferences.save(context, 1_000)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val field = activity.view<EditText>(R.id.etBuffer)
        assertEquals("1000", field.text.toString())

        field.setText("9999")
        field.onEditorAction(EditorInfo.IME_ACTION_DONE)
        idleMain()

        assertEquals(3_000, BufferPreferences.load(context))
        assertEquals("3000", field.text.toString())
    }

    @Test
    fun bufferFieldKeepsStoredValueForInvalidInput() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BufferPreferences.save(context, 1_700)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val field = activity.view<EditText>(R.id.etBuffer)

        field.setText("")
        field.onEditorAction(EditorInfo.IME_ACTION_DONE)
        idleMain()

        assertEquals(1_700, BufferPreferences.load(context))
        assertEquals("1700", field.text.toString())
    }

    @Test
    fun recreationRestoresFocusedControlInsteadOfLocalPort() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        activity.view<View>(R.id.cbStartAtBoot).requestFocus()
        idleMain()
        assertTrue(activity.view<View>(R.id.cbStartAtBoot).isFocused)
        val state = Bundle()
        controller.saveInstanceState(state)
        assertEquals(R.id.cbStartAtBoot, state.getInt("focused_view_id"))
        controller.pause().stop().destroy()

        val restored = Robolectric.buildActivity(MainActivity::class.java).setup(state).get()
        idleMain()

        assertTrue(restored.view<View>(R.id.cbStartAtBoot).isFocused)
        assertFalse(restored.view<EditText>(R.id.etPort).isFocused)
    }

    @Test
    fun startAtBootCheckboxLoadsAndSavesPreference() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        StartupPreferences.setEnabled(context, true)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val checkBox = activity.view<CompoundButton>(R.id.cbStartAtBoot)
        assertTrue(checkBox.isChecked)

        checkBox.isChecked = false
        idleMain()
        assertFalse(StartupPreferences.isEnabled(context))
    }

    @Test
    fun mpdOutputSwitchLoadsAndPersistsWithoutChangingMpdConfig() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = MpdPreferences.Config("127.0.0.1", 6600, "Android")
        MpdPreferences.save(context, config)
        MpdPreferences.markDefaultsApplied(context)
        MpdOutputPreferences.setEnabled(context, true)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val checkBox = activity.view<CompoundButton>(R.id.swMpdOutput)
        assertTrue(checkBox.isChecked)

        checkBox.isChecked = false
        idleMain()

        assertFalse(MpdOutputPreferences.isEnabled(context))
        assertEquals(config, MpdPreferences.load(context))
        assertEquals("127.0.0.1", activity.view<EditText>(R.id.etMpd).text.toString())
        assertEquals("Android", activity.view<EditText>(R.id.etPort).text.toString())
        assertEquals(
            "Start Pulse server",
            activity.view<Button>(R.id.btnToggle).text.toString()
        )

        checkBox.isChecked = true
        idleMain()
        assertTrue(MpdOutputPreferences.isEnabled(context))
        assertEquals(config, MpdPreferences.load(context))
        assertEquals(
            "Start Pulse server and enable MPD output",
            activity.view<Button>(R.id.btnToggle).text.toString()
        )
    }

    @Test
    fun mpdOutputSwitchResetsToDefaultOnCleanAppStart() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdOutputPreferences.setEnabled(context, true)
        val firstController = Robolectric.buildActivity(MainActivity::class.java).setup()
        val first = firstController.get()
        val checkBox = first.view<CompoundButton>(R.id.swMpdOutput)
        assertTrue(checkBox.isChecked)

        checkBox.isChecked = false
        idleMain()
        assertFalse(MpdOutputPreferences.isEnabled(context))
        firstController.pause().stop().destroy()

        val second = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(second.view<CompoundButton>(R.id.swMpdOutput).isChecked)
        assertTrue(MpdOutputPreferences.isEnabled(context))
    }

    @Test
    fun mpdOutputSwitchPersistsAcrossActivityRestartWhileServerWanted() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdOutputPreferences.setEnabled(context, true)
        ServerRunState.markStarted(context, 4713)
        val firstController = Robolectric.buildActivity(MainActivity::class.java).setup()
        val first = firstController.get()
        val checkBox = first.view<CompoundButton>(R.id.swMpdOutput)
        assertTrue(checkBox.isChecked)

        checkBox.isChecked = false
        idleMain()
        firstController.pause().stop().destroy()

        val second = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertFalse(second.view<CompoundButton>(R.id.swMpdOutput).isChecked)
        assertFalse(MpdOutputPreferences.isEnabled(context))
    }

    @Test
    fun mpdOutputSwitchCannotEnableWhileTunnelClientIsConnected() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val checkBox = activity.view<CompoundButton>(R.id.swMpdOutput)
        checkBox.isChecked = false
        idleMain()
        assertFalse(MpdOutputPreferences.isEnabled(context))

        invokeOnStateChanged(
            activity,
            ServerState.ClientConnected("10.10.10.10", "127.0.0.1", 4713, "32:48k")
        )
        idleMain()

        assertFalse(checkBox.isChecked)
        assertFalse(checkBox.isEnabled)
        assertFalse(checkBox.isFocusable)
        assertEquals(
            R.id.cbRemoteControl,
            activity.view<View>(R.id.btnToggle).nextFocusDownId
        )
        assertEquals(
            R.id.cbRemoteControl,
            activity.view<View>(R.id.rbPulseAudio).nextFocusUpId
        )
        assertEquals(
            View.NO_ID,
            activity.view<View>(R.id.cbRemoteControl).nextFocusLeftId
        )

        invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
        idleMain()
        assertTrue(checkBox.isEnabled)
        assertTrue(checkBox.isFocusable)
        assertEquals(
            R.id.swMpdOutput,
            activity.view<View>(R.id.btnToggle).nextFocusDownId
        )
    }

    @Test
    fun mpdOutputSwitchStaysEnabledToTurnOffWhileClientIsConnected() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdOutputPreferences.setEnabled(context, true)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val checkBox = activity.view<CompoundButton>(R.id.swMpdOutput)
        assertTrue(checkBox.isChecked)

        invokeOnStateChanged(
            activity,
            ServerState.ClientConnected("10.10.10.10", "127.0.0.1", 4713, "32:48k")
        )
        idleMain()

        assertTrue(checkBox.isChecked)
        assertTrue(checkBox.isEnabled)
        assertTrue(checkBox.isFocusable)
    }

    @Test
    fun mpdOutputCheckboxUnchecksWhenServiceReportsRemoteDisable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdOutputPreferences.setEnabled(context, true)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        val connection = getPrivateField(activity, "connection") as ServiceConnection
        connection.onServiceConnected(ComponentName("p", "c"), service.LocalBinder())
        idleMain()
        val checkBox = activity.view<CompoundButton>(R.id.swMpdOutput)
        assertTrue(checkBox.isChecked)

        MpdOutputPreferences.setEnabled(context, false)
        service.mpdOutputChangedListener?.invoke()
        idleMain()

        assertFalse(checkBox.isChecked)
    }

    @Test
    fun portraitPlaybackButtonIsTallEnoughForBothLabelLines() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val playback = activity.view<Button>(R.id.btnPlayback)

        assertEquals(
            activity.resources.getDimensionPixelSize(R.dimen.transport_primary_height),
            playback.layoutParams.height,
        )
    }

    @Test
    fun touchTransportButtonsSendMpdCommandsWhileServerIsStopped() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
            val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            setPrivateField(activity, "service", service)
            try {
                assertTrue(service.state is ServerState.Idle)

                activity.view<Button>(R.id.btnNext).performClick()
                mpd.awaitCommand("next")

                activity.view<Button>(R.id.btnPlayback).performClick()
                mpd.awaitCommand("stop")

                activity.view<Button>(R.id.btnPrev).performClick()
                mpd.awaitCommand("previous")
            } finally {
                setPrivateField(activity, "service", null)
                service.onDestroy()
            }
        }
    }

    @Test
    fun stoppedSettingsTogglesAreReachableWithTheDpad() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        val toggle = activity.view<View>(R.id.btnToggle)
        val next = activity.view<View>(R.id.btnNext)
        val pulseAudio = activity.view<View>(R.id.rbPulseAudio)
        val http = activity.view<View>(R.id.rbHttp)
        val httpHost = activity.view<EditText>(R.id.etHttpHost)
        val port = activity.view<EditText>(R.id.etPort)
        val mpd = activity.view<EditText>(R.id.etMpd)
        val buffer = activity.view<View>(R.id.etBuffer)
        val startAtBoot = activity.view<View>(R.id.cbStartAtBoot)
        val mpdOutput = activity.view<View>(R.id.swMpdOutput)
        val remoteControl = activity.view<View>(R.id.cbRemoteControl)

        assertTrue(pulseAudio.isEnabled && pulseAudio.isFocusable)
        assertTrue(http.isEnabled && http.isFocusable)
        assertFalse(httpHost.isEnabled)
        assertFalse(httpHost.isFocusable)
        assertTrue(port.isEnabled && port.isFocusable)
        assertTrue(mpd.isEnabled && mpd.isFocusable)
        assertTrue(buffer.isEnabled && buffer.isFocusable)
        assertTrue(startAtBoot.isEnabled)
        assertTrue(mpdOutput.isEnabled)
        assertTrue(remoteControl.isEnabled)
        assertTrue(startAtBoot.isFocusable)
        assertTrue(mpdOutput.isFocusable)
        assertTrue(remoteControl.isFocusable)
        assertEquals(R.id.swMpdOutput, toggle.nextFocusDownId)
        assertEquals(R.id.rbHttp, pulseAudio.nextFocusDownId)
        assertEquals(R.id.etPort, pulseAudio.nextFocusRightId)
        assertEquals(R.id.etPort, http.nextFocusDownId)
        assertEquals(R.id.etMpd, httpHost.nextFocusDownId)
        assertEquals(R.id.etMpd, port.nextFocusDownId)
        assertEquals(R.id.etBuffer, mpd.nextFocusRightId)
        assertEquals(R.id.btnToggle, mpd.nextFocusDownId)
        assertEquals(R.id.etMpd, buffer.nextFocusLeftId)
        assertEquals(View.NO_ID, buffer.nextFocusRightId)
        assertEquals(R.id.etPort, buffer.nextFocusUpId)
        assertEquals(R.id.btnToggle, buffer.nextFocusDownId)
        assertEquals(R.id.swMpdOutput, pulseAudio.nextFocusUpId)
        assertEquals(R.id.cbStartAtBoot, port.nextFocusUpId)
        assertEquals(R.id.btnNext, toggle.nextFocusUpId)
        assertEquals(R.id.btnToggle, next.nextFocusDownId)
    }

    @Test
    fun remoteControlRowIsReachableWithTheDpad() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val toggle = activity.view<View>(R.id.btnToggle)
        val remoteControl = activity.view<CompoundButton>(R.id.cbRemoteControl)
        val startAtBoot = activity.view<CompoundButton>(R.id.cbStartAtBoot)
        val mpdOutput = activity.view<View>(R.id.swMpdOutput)
        val pulseAudio = activity.view<View>(R.id.rbPulseAudio)
        val port = activity.view<View>(R.id.etPort)
        val bluetoothStatus = activity.view<View>(R.id.tvBluetoothStatus)
        val settings = activity.view<View>(R.id.layoutSettings)
        val settingsGroup = settings as android.view.ViewGroup

        assertTrue(mpdOutput.isEnabled && mpdOutput.isFocusable)
        assertTrue(remoteControl.isEnabled && remoteControl.isFocusable)
        assertTrue(startAtBoot.isEnabled && startAtBoot.isFocusable)
        assertFalse(bluetoothStatus.isClickable)
        assertFalse(bluetoothStatus.isFocusable)
        assertEquals("Remote service", remoteControl.text.toString())
        assertEquals(View.LAYOUT_DIRECTION_RTL, remoteControl.layoutDirection)
        assertEquals("Start at boot", startAtBoot.text.toString())
        assertEquals(View.LAYOUT_DIRECTION_RTL, startAtBoot.layoutDirection)
        assertTrue(
            settingsGroup.indexOfChild(activity.findViewById(R.id.layoutRemote)) <
                settingsGroup.indexOfChild(activity.findViewById(R.id.layoutBackend))
        )
        val bluetoothParams = bluetoothStatus.layoutParams as ConstraintLayout.LayoutParams
        val usbParams = activity.view<View>(R.id.tvUsb).layoutParams as ConstraintLayout.LayoutParams
        assertEquals(R.id.tvUsb, bluetoothParams.endToStart)
        assertEquals(R.id.tvBluetoothStatus, usbParams.startToEnd)
        assertEquals(R.id.swMpdOutput, toggle.nextFocusDownId)
        assertEquals(R.id.btnToggle, mpdOutput.nextFocusUpId)
        assertEquals(R.id.cbRemoteControl, mpdOutput.nextFocusRightId)
        assertEquals(R.id.rbPulseAudio, mpdOutput.nextFocusDownId)
        assertEquals(R.id.swMpdOutput, remoteControl.nextFocusLeftId)
        assertEquals(R.id.cbStartAtBoot, remoteControl.nextFocusRightId)
        assertEquals(R.id.btnToggle, remoteControl.nextFocusUpId)
        assertEquals(R.id.rbPulseAudio, remoteControl.nextFocusDownId)
        assertEquals(R.id.cbRemoteControl, startAtBoot.nextFocusLeftId)
        assertEquals(R.id.etBuffer, startAtBoot.nextFocusRightId)
        assertEquals(R.id.btnToggle, startAtBoot.nextFocusUpId)
        assertEquals(R.id.rbPulseAudio, startAtBoot.nextFocusDownId)
        assertEquals(View.NO_ID, bluetoothStatus.nextFocusDownId)
        assertTrue(remoteControl.background is android.graphics.drawable.StateListDrawable)
        assertTrue(startAtBoot.background is android.graphics.drawable.StateListDrawable)
        assertTrue(mpdOutput.background is android.graphics.drawable.StateListDrawable)
        assertEquals(R.id.swMpdOutput, pulseAudio.nextFocusUpId)
        assertEquals(R.id.cbStartAtBoot, port.nextFocusUpId)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun landscapeFocusReachesSettingsTogglesOnlyWhenStopped() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val startAtBoot = activity.view<View>(R.id.cbStartAtBoot)
        val mpdOutput = activity.view<View>(R.id.swMpdOutput)
        val remoteControl = activity.view<View>(R.id.cbRemoteControl)
        val pulseAudio = activity.view<View>(R.id.rbPulseAudio)
        val port = activity.view<View>(R.id.etPort)
        val bluetoothStatus = activity.view<View>(R.id.tvBluetoothStatus)

        assertTrue(startAtBoot.isEnabled)
        assertTrue(mpdOutput.isEnabled)
        assertTrue(remoteControl.isEnabled)
        assertTrue(startAtBoot.isFocusable)
        assertTrue(mpdOutput.isFocusable)
        assertTrue(remoteControl.isFocusable)
        val buffer = activity.view<View>(R.id.etBuffer)
        assertEquals(R.id.etMpd, buffer.nextFocusLeftId)
        assertEquals(View.NO_ID, buffer.nextFocusRightId)
        assertEquals(R.id.etPort, buffer.nextFocusUpId)
        assertEquals(R.id.btnToggle, buffer.nextFocusDownId)
        assertFalse(bluetoothStatus.isFocusable)
        assertEquals(R.id.btnToggle, mpdOutput.nextFocusUpId)
        assertEquals(R.id.cbRemoteControl, mpdOutput.nextFocusRightId)
        assertEquals(R.id.rbPulseAudio, mpdOutput.nextFocusDownId)
        assertEquals(R.id.swMpdOutput, remoteControl.nextFocusLeftId)
        assertEquals(R.id.cbStartAtBoot, remoteControl.nextFocusRightId)
        assertEquals(R.id.btnToggle, remoteControl.nextFocusUpId)
        assertEquals(R.id.rbPulseAudio, remoteControl.nextFocusDownId)
        assertEquals(R.id.cbRemoteControl, startAtBoot.nextFocusLeftId)
        assertEquals(R.id.etBuffer, startAtBoot.nextFocusRightId)
        assertEquals(R.id.btnToggle, startAtBoot.nextFocusUpId)
        assertEquals(R.id.rbPulseAudio, startAtBoot.nextFocusDownId)
        assertEquals(R.id.swMpdOutput, pulseAudio.nextFocusUpId)
        assertEquals(R.id.cbStartAtBoot, port.nextFocusUpId)

        invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
        idleMain()
        assertTrue(startAtBoot.isEnabled)
        assertTrue(mpdOutput.isEnabled)
        assertTrue(remoteControl.isEnabled)

        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        assertTrue(startAtBoot.isEnabled)
        assertTrue(mpdOutput.isEnabled)
        assertTrue(remoteControl.isEnabled)
    }

    @Test
    fun dpadCenterTogglesStartAtBootWhenStopped() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val startAtBoot = activity.view<CompoundButton>(R.id.cbStartAtBoot)
        startAtBoot.requestFocus()
        idleMain()
        assertTrue(startAtBoot.isFocused)

        activity.dispatchKeyEvent(
            KeyEvent(34_000, 34_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        )
        activity.dispatchKeyEvent(
            KeyEvent(34_000, 34_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        )
        idleMain()

        assertTrue(StartupPreferences.isEnabled(context))
        assertTrue(startAtBoot.isChecked)
    }

    @Test
    fun runningServerDisablesSettingsAndMovesFocusBackToStartStop() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val mpd = activity.view<EditText>(R.id.etMpd)
        val toggle = activity.view<Button>(R.id.btnToggle)

        mpd.requestFocus()
        idleMain()
        assertTrue(mpd.isFocused)

        invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
        idleMain()

        assertFalse(mpd.isEnabled)
        assertFalse(mpd.isFocused)
        assertTrue(toggle.isFocused)

        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        assertTrue(mpd.isEnabled)
    }

    @Test
    fun startAtBootCheckboxStaysUsableWhileServerIsActive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val startAtBoot = activity.view<CompoundButton>(R.id.cbStartAtBoot)
        invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
        idleMain()
        assertTrue(startAtBoot.isEnabled)
        assertTrue(startAtBoot.isFocusable)
        assertFalse(startAtBoot.isChecked)

        startAtBoot.isChecked = true
        idleMain()

        assertTrue(StartupPreferences.isEnabled(context))
    }

    @Test
    fun mpdDefaultsFillBlankServerOnce() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        resetMpdPreferences(context)
        MpdPreferences.save(context, MpdPreferences.Config("", 6600, "pixel.home.arpa"))

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        assertEquals("mpd", activity.view<EditText>(R.id.etMpd).text.toString())
        assertEquals(
            "pixel.home.arpa",
            activity.view<EditText>(R.id.etPort).text.toString()
        )
        assertTrue(MpdPreferences.defaultsApplied(context))
        assertEquals("mpd", MpdPreferences.load(context).host)
        assertEquals("pixel.home.arpa", MpdPreferences.load(context).outputName)
    }

    @Test
    fun clearedMpdFieldsAreNotRefilledAfterTheFirstLaunch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        resetMpdPreferences(context)
        MpdPreferences.save(context, MpdPreferences.Config("", 6600, ""))
        MpdPreferences.markDefaultsApplied(context)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        assertEquals("", activity.view<EditText>(R.id.etMpd).text.toString())
        assertEquals("null", activity.view<EditText>(R.id.etMpd).hint.toString())
        assertEquals("", activity.view<EditText>(R.id.etPort).text.toString())
    }

    @Test
    fun portraitNowPlayingAlwaysReservesTwoLines() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val text = activity.view<TextView>(R.id.tvNowPlaying)

        assertEquals(2, text.minLines)
        assertEquals(2, text.maxLines)
    }

    @Test
    fun portraitClientStatusAlwaysReservesTwoLines() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val status = activity.view<TextView>(R.id.tvStatus)

        assertEquals(2, status.minLines)
        assertEquals(2, status.maxLines)
    }

    @Test
    fun nowPlayingRowIsHiddenWithoutMpdConfig() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        assertEquals(View.GONE, activity.view<View>(R.id.layoutNowPlaying).visibility)
    }

    @Test
    fun nowPlayingRowShowsMpdOutputOffWhenServerIsStopped() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", 6600, "Android"))

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idleMain()

        assertEquals(View.VISIBLE, activity.view<View>(R.id.layoutNowPlaying).visibility)
        assertEquals(
            "MPD output off",
            activity.view<TextView>(R.id.tvNowPlaying).text.toString()
        )
        assertEquals(0.32f, activity.view<View>(R.id.layoutNowPlaying).alpha)
    }

    @Test
    fun nowPlayingRowStartsPollingWhenServerRuns() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdPreferences.save(context, MpdPreferences.Config("127.0.0.1", 1, "Android"))

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        idleMain()

        assertEquals(View.VISIBLE, activity.view<View>(R.id.layoutNowPlaying).visibility)
        assertNotEquals(
            "MPD output off",
            activity.view<TextView>(R.id.tvNowPlaying).text.toString()
        )

        controller.pause()
    }

    @Test
    fun nowPlayingRowDimsWhileMpdPlaysWithoutConnectedOutput() {
        FakeMpdServer().use { mpd ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("localhost", mpd.port, "Android")
            )
            HttpSourcePreferences.save(context, HttpSource("10.0.0.99"))
            val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            val row = activity.view<View>(R.id.layoutNowPlaying)
            val text = activity.view<TextView>(R.id.tvNowPlaying)

            invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline &&
                !text.text.toString().startsWith("Playing")
            ) {
                Thread.sleep(10)
                idleMain()
            }
            assertTrue(text.text.toString().startsWith("Playing"))
            assertEquals(0.32f, row.alpha)

            invokeOnStateChanged(
                activity,
                ServerState.ClientConnected("10.0.0.88", "127.0.0.1", 4713, "16:44.1k")
            )
            idleMain()
            assertEquals(0.32f, row.alpha)

            invokeOnStateChanged(
                activity,
                ServerState.ClientConnected("127.0.0.1", "127.0.0.1", 4713, "16:44.1k")
            )
            idleMain()
            assertEquals(1f, row.alpha)

            invokeOnStateChanged(
                activity,
                ServerState.ClientConnected("10.0.0.99", "127.0.0.1", 4713, "16:44.1k")
            )
            idleMain()
            assertEquals(1f, row.alpha)

            invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
            idleMain()
            assertEquals(0.32f, row.alpha)
        }
    }

    @Test
    fun nowPlayingRowStaysBrightWhenMpdPausedAndOutputDisconnected() {
        FakeMpdServer().use { mpd ->
            mpd.playbackState = "pause"
            val context = ApplicationProvider.getApplicationContext<Context>()
            MpdPreferences.save(
                context,
                MpdPreferences.Config("127.0.0.1", mpd.port, "Android")
            )
            val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            val row = activity.view<View>(R.id.layoutNowPlaying)
            val text = activity.view<TextView>(R.id.tvNowPlaying)

            invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline &&
                !text.text.toString().startsWith("Paused")
            ) {
                Thread.sleep(10)
                idleMain()
            }
            assertTrue(text.text.toString().startsWith("Paused"))
            assertEquals(1f, row.alpha)
        }
    }

    @Test
    fun bufferFieldIsDisabledWhileServerIsActive() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val field = activity.view<EditText>(R.id.etBuffer)

        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        idleMain()
        assertFalse(field.isEnabled)

        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        assertTrue(field.isEnabled)
    }

    @Test
    fun serviceConnectionCallbacksUpdateBoundState() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val service = PulseAudioService()
        val connection = getPrivateField(activity, "connection") as ServiceConnection

        connection.onServiceConnected(ComponentName("p", "c"), service.LocalBinder())
        assertEquals(true, getPrivateField(activity, "bound"))

        connection.onServiceDisconnected(ComponentName("p", "c"))
        assertEquals(false, getPrivateField(activity, "bound"))
    }

    @Test
    fun toggleServerStopsWhenServiceRunning() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        setPrivateField(service, "state", ServerState.Running(4713, "127.0.0.1"))
        setPrivateField(activity, "service", service)

        val m = MainActivity::class.java.getDeclaredMethod("toggleServer")
        m.isAccessible = true
        m.invoke(activity)

        assertTrue(service.state is ServerState.Idle)
    }

    @Test
    fun requiredPermissionsArePlaybackOnly() {
        assertFalse(requiredPermissions().contains(android.Manifest.permission.RECORD_AUDIO))
        assertEquals(
            listOf(android.Manifest.permission.POST_NOTIFICATIONS),
            requiredPermissions()
        )
    }

    @Test
    fun onRequestPermissionsResultGrantedInvokesTogglePath() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setPrivateField(activity, "service", null)
        activity.onRequestPermissionsResult(
            100,
            arrayOf("android.permission.POST_NOTIFICATIONS"),
            intArrayOf(PackageManager.PERMISSION_GRANTED)
        )
        idleMain()
        assertTrue(activity.view<TextView>(R.id.tvStatus).text.isNotEmpty())
    }

    @Test
    fun backLeavesTaskInBackgroundWhileServerIsActive() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        idleMain()

        activity.onBackPressedDispatcher.onBackPressed()
        idleMain()

        assertFalse(activity.isFinishing)
    }

    @Test
    fun backExitsAndRemovesTaskWhenServerIsStopped() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()

        activity.onBackPressedDispatcher.onBackPressed()
        idleMain()

        assertTrue(activity.isFinishing)
    }

    @Test
    fun launchArmsAccessibilityFilterAndBackOutReleasesItWhenServerStopped() {
        val context = ApplicationProvider.getApplicationContext<Context>() as android.app.Application
        shadowOf(context).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
        AccessibilitySession.resetForTests()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        assertTrue(enabledAccessibilityServices(context).contains(SELF))

        activity.onBackPressedDispatcher.onBackPressed()
        idleMain()
        controller.pause().stop().destroy()

        assertFalse(enabledAccessibilityServices(context).contains(SELF))
        assertFalse(AccessibilitySession.isArmed(context))
    }

    @Test
    fun startingServerRearmsAccessibilityFilter() {
        val context = ApplicationProvider.getApplicationContext<Context>() as android.app.Application
        shadowOf(context).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 9)
        AccessibilitySession.resetForTests()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        AccessibilitySession.disarm(context)
        idleMain()
        assertFalse(enabledAccessibilityServices(context).contains(SELF))

        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        setPrivateField(activity, "service", service)
        val m = MainActivity::class.java.getDeclaredMethod("toggleServer")
        m.isAccessible = true
        m.invoke(activity)
        idleMain()

        assertTrue(AccessibilitySession.isArmed(context))
        assertTrue(enabledAccessibilityServices(context).contains(SELF))
    }

    @Test
    fun backWithRunningServerKeepsAccessibilityFilterArmed() {
        val context = ApplicationProvider.getApplicationContext<Context>() as android.app.Application
        shadowOf(context).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 8)
        AccessibilitySession.resetForTests()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        idleMain()

        activity.onBackPressedDispatcher.onBackPressed()
        idleMain()

        assertTrue(enabledAccessibilityServices(context).contains(SELF))
        assertTrue(AccessibilitySession.isArmed(context))
    }

    @Test
    fun remoteControlSwitchLoadsAndDisarmsWhenUnchecked() {
        val context = ApplicationProvider.getApplicationContext<Context>() as android.app.Application
        shadowOf(context).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 10)
        AccessibilitySession.resetForTests()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val remoteSwitch = activity.view<CompoundButton>(R.id.cbRemoteControl)
        assertTrue(remoteSwitch.isChecked)
        assertTrue(enabledAccessibilityServices(context).contains(SELF))

        remoteSwitch.isChecked = false
        idleMain()

        assertFalse(AccessibilitySession.isRemoteControlEnabled(context))
        assertFalse(enabledAccessibilityServices(context).contains(SELF))
        assertFalse(remoteSwitch.isChecked)

        remoteSwitch.isChecked = true
        idleMain()

        assertTrue(AccessibilitySession.isRemoteControlEnabled(context))
        assertTrue(enabledAccessibilityServices(context).contains(SELF))
        assertTrue(remoteSwitch.isChecked)
    }

    @Test
    fun remoteControlSwitchWorksWhileServerIsActive() {
        val context = ApplicationProvider.getApplicationContext<Context>() as android.app.Application
        shadowOf(context).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 11)
        AccessibilitySession.resetForTests()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val remoteSwitch = activity.view<CompoundButton>(R.id.cbRemoteControl)
        invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
        idleMain()
        assertTrue(remoteSwitch.isEnabled)
        assertTrue(remoteSwitch.isChecked)

        remoteSwitch.isChecked = false
        idleMain()

        assertTrue(remoteSwitch.isEnabled)
        assertFalse(AccessibilitySession.isRemoteControlEnabled(context))
        assertFalse(enabledAccessibilityServices(context).contains(SELF))

        remoteSwitch.isChecked = true
        idleMain()

        assertTrue(remoteSwitch.isEnabled)
        assertTrue(AccessibilitySession.isRemoteControlEnabled(context))
        assertTrue(enabledAccessibilityServices(context).contains(SELF))
    }

    @Test
    fun bluetoothStatusIsDimWhenOffBrightWhenReadyAndGreenWhenSpeakerConnected() {
        ShadowBluetoothAdapter.setIsBluetoothSupported(true)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val adapter = requireNotNull(
            context.getSystemService(BluetoothManager::class.java)?.adapter
        )
        val audioManager = requireNotNull(context.getSystemService(AudioManager::class.java))
        val shadowAudio = shadowOf(audioManager) as ShadowAudioManager
        shadowAudio.setOutputDevices(emptyList())
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val status = activity.view<TextView>(R.id.tvBluetoothStatus)
        val bright = activity.getColor(R.color.text_primary)
        val dim = activity.getColor(R.color.indicator_inactive)
        val green = activity.getColor(R.color.status_ok)

        assertEquals("BT", status.text.toString())
        assertEquals(bright, status.currentTextColor)
        assertEquals(1f, status.alpha, 0.001f)

        controller.pause()
        val speaker = mockk<AudioDeviceInfo>()
        every { speaker.type } returns AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        shadowAudio.setOutputDevices(listOf(speaker))
        controller.resume()
        idleMain()

        assertEquals("BT", status.text.toString())
        assertEquals(green, status.currentTextColor)
        assertEquals(1f, status.alpha, 0.001f)

        controller.pause()
        shadowAudio.setOutputDevices(emptyList())
        shadowOf(adapter).setState(BluetoothAdapter.STATE_OFF)
        controller.resume()
        idleMain()

        assertEquals("BT", status.text.toString())
        assertEquals(dim, status.currentTextColor)
        assertEquals(1f, status.alpha, 0.001f)
    }

    @Test
    fun mediaKeysAreConsumedWhileTheActivityIsOnScreen() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)
        val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY)
        assertTrue(activity.dispatchKeyEvent(down))
        assertTrue(activity.dispatchKeyEvent(up))
    }

    @Test
    fun remoteNextKeyPressShowsPressedButtonWhileHeld() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val next = activity.view<Button>(R.id.btnNext)
        val down = KeyEvent(
            20_000, 20_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 0
        )
        val up = KeyEvent(
            20_000, 20_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_UP, 0
        )

        assertTrue(activity.dispatchKeyEvent(down))
        idleMain()
        assertTrue(next.isPressed)

        assertTrue(activity.dispatchKeyEvent(up))
        idleMain()
        assertFalse(next.isPressed)
    }

    @Test
    fun remotePlayKeyHighlightsPlaybackButton() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val playback = activity.view<Button>(R.id.btnPlayback)
        val down = KeyEvent(
            21_000, 21_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0
        )
        val up = KeyEvent(
            21_000, 21_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0
        )

        assertTrue(activity.dispatchKeyEvent(down))
        idleMain()
        assertTrue(playback.isPressed)

        assertTrue(activity.dispatchKeyEvent(up))
        idleMain()
        assertFalse(playback.isPressed)
    }

    @Test
    fun remotePressWithoutUpReleaseFlashesAndTimesOut() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val prev = activity.view<Button>(R.id.btnPrev)
        val down = KeyEvent(
            22_000, 22_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, 0
        )

        assertTrue(activity.dispatchKeyEvent(down))
        idleMain()
        assertTrue(prev.isPressed)

        shadowOf(Looper.getMainLooper()).idleFor(900, TimeUnit.MILLISECONDS)
        assertFalse(prev.isPressed)
    }

    @Test
    fun upOnlyRemotePressFlashesButton() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val next = activity.view<Button>(R.id.btnNext)
        val up = KeyEvent(
            23_000, 23_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT, 0
        )

        assertTrue(activity.dispatchKeyEvent(up))
        idleMain()
        assertTrue(next.isPressed)

        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
        assertFalse(next.isPressed)
    }

    private fun resetMpdPreferences(context: Context) {
        context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun invokeOnStateChanged(activity: MainActivity, state: ServerState) {
        val m = MainActivity::class.java.getDeclaredMethod("onStateChanged", ServerState::class.java)
        m.isAccessible = true
        m.invoke(activity, state)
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

    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private inline fun <reified T> MainActivity.view(id: Int): T = findViewById(id)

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
