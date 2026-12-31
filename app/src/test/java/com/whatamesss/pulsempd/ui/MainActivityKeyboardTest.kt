package com.whatamesss.pulsempd.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.mpd.HttpSourceProbe
import com.whatamesss.pulsempd.service.AccessibilitySession
import com.whatamesss.pulsempd.service.AudioBackend
import com.whatamesss.pulsempd.service.BackendPreferences
import com.whatamesss.pulsempd.service.PulseAudioService
import com.whatamesss.pulsempd.service.RemoteKeyDispatcher
import com.whatamesss.pulsempd.service.ServerState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class MainActivityKeyboardTest {

    @After
    fun resetRemoteDispatcher() {
        RemoteKeyDispatcher.resetForTests()
        AccessibilitySession.resetForTests()
        HttpSourceProbe.resetForTests()
    }

    @Before
    fun useLightMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BackendPreferences.save(context, AudioBackend.PULSEAUDIO)
        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
        MpdPreferences.markDefaultsApplied(context)
        HttpSourceProbe.resolver = { it }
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

    @Test
    fun serverStartClearsDisabledFieldFocusAndRestoresShortcuts() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val field = activity.view<EditText>(R.id.etPort)
        field.requestFocus()
        idleMain()
        assertTrue(field.isFocused)

        invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
        idleMain()

        assertFalse(field.isEnabled)
        assertFalse(field.isFocused)
        assertTrue(activity.view<Button>(R.id.btnToggle).isFocused)
        assertShortcutPress(activity, KeyEvent.KEYCODE_P, activity.view<Button>(R.id.btnPrev))
    }

    @Test
    fun spaceBarKeepsStartStopFocusedAcrossStopAndRestart() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val service = Robolectric.buildService(PulseAudioService::class.java).create().get()
        setPrivateField(service, "state", ServerState.Running(4713, "127.0.0.1"))
        setPrivateField(activity, "service", service)
        val field = activity.view<EditText>(R.id.etPort)
        val toggle = activity.view<Button>(R.id.btnToggle)
        invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
        idleMain()

        assertFalse(field.isEnabled)
        assertTrue(toggle.isFocused)

        sendSpace(activity)
        assertTrue(service.state is ServerState.Idle)
        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        assertTrue(field.isEnabled)
        assertFalse(field.isFocused)
        assertTrue(toggle.isFocused)
        assertTrue(hasRequiredPermissions(activity))

        sendSpace(activity)
        assertTrue(shadowOf(app).allStartedServices.any {
            it.action == PulseAudioService.ACTION_START
        })
        assertFalse(field.isFocused)
        assertTrue(toggle.isFocused)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun dpadDownOnBottomStartStopStaysFocused() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val toggle = activity.view<Button>(R.id.btnToggle)
        toggle.requestFocus()
        idleMain()
        assertTrue(toggle.isFocused)
        assertEquals(View.NO_ID, toggle.nextFocusDownId)
        assertNull(toggle.focusSearch(View.FOCUS_DOWN))

        val down = KeyEvent(
            35_000, 35_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0
        )
        val up = KeyEvent(
            35_000, 35_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN, 0
        )
        activity.dispatchKeyEvent(down)
        activity.dispatchKeyEvent(up)
        idleMain()

        assertTrue(toggle.isFocused)
    }

    @Test
    fun dpadArrowsNavigateOutOfSettingsTextFields() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val port = activity.view<EditText>(R.id.etPort)
        val mpd = activity.view<EditText>(R.id.etMpd)
        val buffer = activity.view<EditText>(R.id.etBuffer)
        val startAtBoot = activity.view<View>(R.id.cbStartAtBoot)
        val pulse = activity.view<View>(R.id.rbPulseAudio)
        val toggle = activity.view<Button>(R.id.btnToggle)

        port.requestFocus()
        idleMain()
        sendDpad(activity, KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(mpd.isFocused)
        sendDpad(activity, KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue(buffer.isFocused)
        sendDpad(activity, KeyEvent.KEYCODE_DPAD_UP)
        assertTrue(port.isFocused)
        sendDpad(activity, KeyEvent.KEYCODE_DPAD_UP)
        assertTrue(startAtBoot.isFocused)

        port.requestFocus()
        idleMain()
        sendDpad(activity, KeyEvent.KEYCODE_DPAD_LEFT)
        assertTrue(pulse.isFocused)

        mpd.requestFocus()
        idleMain()
        sendDpad(activity, KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(toggle.isFocused)
    }

    @Test
    fun textFieldsStayTouchFocusableAfterServerStops() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val fields = listOf(
            activity.view<EditText>(R.id.etPort),
            activity.view<EditText>(R.id.etMpd),
            activity.view<EditText>(R.id.etBuffer),
        )

        invokeOnStateChanged(activity, ServerState.Running(4713, "127.0.0.1"))
        idleMain()
        fields.forEach { assertFalse(it.isEnabled) }

        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        fields.forEach { field ->
            assertTrue(field.isEnabled)
            assertTrue(field.isFocusable)
            assertTrue("${field.id} must reopen the soft keyboard", field.isFocusableInTouchMode)
        }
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

    private fun sendDpad(activity: MainActivity, keyCode: Int) {
        assertTrue(
            "D-pad key $keyCode should be handled",
            activity.dispatchKeyEvent(
                KeyEvent(33_500, 33_500, KeyEvent.ACTION_DOWN, keyCode, 0)
            )
        )
        activity.dispatchKeyEvent(
            KeyEvent(33_500, 33_550, KeyEvent.ACTION_UP, keyCode, 0)
        )
        idleMain()
    }

    private fun sendSpace(activity: MainActivity) {
        activity.dispatchKeyEvent(
            KeyEvent(33_000, 33_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, 0)
        )
        activity.dispatchKeyEvent(
            KeyEvent(33_000, 33_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE, 0)
        )
        idleMain()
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

    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private inline fun <reified T> MainActivity.view(id: Int): T = findViewById(id)
}
