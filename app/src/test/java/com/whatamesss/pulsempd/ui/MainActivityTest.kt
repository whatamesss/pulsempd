package com.whatamesss.pulsempd.ui

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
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
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.FakeMpdServer
import com.whatamesss.pulsempd.mpd.MpdPreferences
import java.util.concurrent.TimeUnit
import com.whatamesss.pulsempd.service.AccessibilitySession
import com.whatamesss.pulsempd.service.PulseAudioService
import com.whatamesss.pulsempd.service.RemoteKeyDispatcher
import com.whatamesss.pulsempd.service.ServerState

@RunWith(RobolectricTestRunner::class)
class MainActivityTest {

    @After
    fun resetRemoteDispatcher() {
        RemoteKeyDispatcher.resetForTests()
        AccessibilitySession.resetForTests()
    }

    @Before
    fun useLightMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppearancePreferences.setDark(context, false)
        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
        MpdPreferences.markDefaultsApplied(context)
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
    fun connectedClientFormatIsShownRightAfterName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Client: mpd 16:44.1k", clientStatusText(context, "mpd", "16:44.1k").toString())
        assertEquals("Client: mpd", clientStatusText(context, "mpd", "").toString())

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
            androidx.core.content.ContextCompat.getColor(context, R.color.text_secondary),
            span.foregroundColor
        )
    }

    @Test
    fun toggleButtonMentionsMpdOnlyWhenConfigured() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val button = activity.view<Button>(R.id.btnToggle)
        assertEquals("Start Pulse server", button.text.toString())

        activity.view<EditText>(R.id.etMpdHost).setText("mpd")
        activity.view<EditText>(R.id.etMpdOutput).setText("mpd-out")
        idleMain()
        assertEquals("Start Pulse server and enable MPD output", button.text.toString())

        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        idleMain()
        assertEquals("Stop Pulse server and disable MPD output", button.text.toString())

        activity.view<EditText>(R.id.etMpdOutput).setText("")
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
    fun darkModeToggleStartsOff() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        assertFalse(activity.view<CompoundButton>(R.id.swDarkMode).isChecked)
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
    fun remoteFocusSkipsTouchOnlyToggles() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        val toggle = activity.view<View>(R.id.btnToggle)
        val next = activity.view<View>(R.id.btnNext)
        val darkMode = activity.view<View>(R.id.swDarkMode)
        val startAtBoot = activity.view<View>(R.id.cbStartAtBoot)

        assertFalse(darkMode.isFocusable)
        assertFalse(startAtBoot.isFocusable)
        assertEquals(R.id.btnNext, toggle.nextFocusUpId)
        assertEquals(R.id.btnToggle, next.nextFocusDownId)
    }

    @Test
    fun mpdDefaultsFillBlankServerOnce() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        resetMpdPreferences(context)
        MpdPreferences.save(context, MpdPreferences.Config("", 6600, "pixel.home.arpa"))

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        assertEquals("mpd", activity.view<EditText>(R.id.etMpdHost).text.toString())
        assertEquals("pixel.home.arpa", activity.view<EditText>(R.id.etMpdOutput).text.toString())
        assertTrue(MpdPreferences.defaultsApplied(context))
        assertEquals("mpd", MpdPreferences.load(context).host)
    }

    @Test
    fun clearedMpdFieldsAreNotRefilledAfterTheFirstLaunch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        resetMpdPreferences(context)
        MpdPreferences.save(context, MpdPreferences.Config("", 6600, ""))
        MpdPreferences.markDefaultsApplied(context)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        assertEquals("", activity.view<EditText>(R.id.etMpdHost).text.toString())
        assertEquals("", activity.view<EditText>(R.id.etMpdOutput).text.toString())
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

    @Test
    fun letterShortcutsHighlightMatchingTransportButtons() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val playback = activity.view<Button>(R.id.btnPlayback)
        val prev = activity.view<Button>(R.id.btnPrev)
        val next = activity.view<Button>(R.id.btnNext)

        assertShortcutPress(activity, KeyEvent.KEYCODE_P, prev)
        assertShortcutPress(activity, KeyEvent.KEYCODE_N, next)
        assertShortcutPress(activity, KeyEvent.KEYCODE_S, playback)
    }

    @Test
    fun spaceBarTogglesServerButton() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        setPrivateField(service, "state", ServerState.Running(4713, "127.0.0.1"))
        setPrivateField(activity, "service", service)
        val toggle = activity.view<Button>(R.id.btnToggle)

        val down = KeyEvent(
            31_000, 31_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, 0
        )
        val up = KeyEvent(
            31_000, 31_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE, 0
        )

        assertTrue(activity.dispatchKeyEvent(down))
        idleMain()
        assertTrue(toggle.isPressed)
        assertTrue(service.state is ServerState.Idle)

        assertTrue(activity.dispatchKeyEvent(up))
        idleMain()
        assertFalse(toggle.isPressed)
    }

    @Test
    fun keyboardShortcutsYieldToTextFields() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        setPrivateField(service, "state", ServerState.Running(4713, "127.0.0.1"))
        setPrivateField(activity, "service", service)
        val field = activity.view<EditText>(R.id.etPort)
        field.requestFocus()
        idleMain()
        assertTrue(field.isFocused)

        for ((index, keyCode) in listOf(
            KeyEvent.KEYCODE_P,
            KeyEvent.KEYCODE_N,
            KeyEvent.KEYCODE_S,
            KeyEvent.KEYCODE_SPACE,
        ).withIndex()) {
            val down = KeyEvent(
                32_000L + index,
                32_000L + index,
                KeyEvent.ACTION_DOWN,
                keyCode,
                0
            )
            val up = KeyEvent(
                32_000L + index,
                32_050L + index,
                KeyEvent.ACTION_UP,
                keyCode,
                0
            )
            activity.dispatchKeyEvent(down)
            activity.dispatchKeyEvent(up)
            idleMain()
        }

        assertTrue(service.state is ServerState.Running)
        assertFalse(activity.view<Button>(R.id.btnToggle).isPressed)
        assertFalse(activity.view<Button>(R.id.btnPlayback).isPressed)
        assertFalse(activity.view<Button>(R.id.btnPrev).isPressed)
        assertFalse(activity.view<Button>(R.id.btnNext).isPressed)
    }

    private fun assertShortcutPress(
        activity: MainActivity,
        keyCode: Int,
        button: Button,
    ) {
        val down = KeyEvent(
            30_000, 30_000, KeyEvent.ACTION_DOWN, keyCode, 0
        )
        val up = KeyEvent(
            30_000, 30_050, KeyEvent.ACTION_UP, keyCode, 0
        )

        assertTrue(activity.dispatchKeyEvent(down))
        idleMain()
        assertTrue(button.isPressed)

        assertTrue(activity.dispatchKeyEvent(up))
        idleMain()
        assertFalse(button.isPressed)
    }

    private fun resetMpdPreferences(context: Context) {
        context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        // clear() also drops the light-mode preference set by useLightMode();
        // keep these UI tests in light mode now that dark is the default.
        AppearancePreferences.setDark(context, false)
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
