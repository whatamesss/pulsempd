package us.foxtek.pulseserver.ui

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import us.foxtek.pulseserver.R
import us.foxtek.pulseserver.mpd.MpdPreferences
import us.foxtek.pulseserver.service.PulseAudioService
import us.foxtek.pulseserver.service.ServerState

@RunWith(RobolectricTestRunner::class)
class MainActivityTest {

    @Before
    fun useLightMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppearancePreferences.setDark(context, false)
        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
    }

    @Test
    fun stateRenderingUpdatesUiForAllStates() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        assertEquals("Start Server", activity.view<Button>(R.id.btnToggle).text.toString())
        assertEquals("Server stopped", activity.view<TextView>(R.id.tvStatus).text.toString())

        invokeOnStateChanged(activity, ServerState.Starting)
        idleMain()
        assertEquals("Stop Server", activity.view<Button>(R.id.btnToggle).text.toString())
        assertEquals("Starting…", activity.view<TextView>(R.id.tvStatus).text.toString())

        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "10.0.0.2"))
        idleMain()
        assertEquals("10.0.0.2:4713", activity.view<TextView>(R.id.tvAddress).text.toString())

        invokeOnStateChanged(activity, ServerState.ClientConnected("10.0.0.9"))
        idleMain()
        assertTrue(activity.view<TextView>(R.id.tvStatus).text.toString().contains("Client connected: 10.0.0.9"))

        invokeOnStateChanged(activity, ServerState.Error("boom"))
        idleMain()
        assertEquals("Error: boom", activity.view<TextView>(R.id.tvStatus).text.toString())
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
    fun bufferSliderLoadsAndSavesPreference() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BufferPreferences.save(context, 1_500)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val seekBar = activity.view<SeekBar>(R.id.sbBuffer)
        assertEquals(300, seekBar.max)
        assertEquals(150, seekBar.progress)
        assertEquals("1500 ms", activity.view<TextView>(R.id.tvBufferValue).text.toString())

        seekBar.progress = 250
        idleMain()

        assertEquals(2_500, BufferPreferences.load(context))
        assertEquals("2500 ms", activity.view<TextView>(R.id.tvBufferValue).text.toString())
    }

    @Test
    fun bufferSliderMovesInTenMillisecondSteps() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BufferPreferences.save(context, 1_000)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val seekBar = activity.view<SeekBar>(R.id.sbBuffer)
        assertEquals(100, seekBar.progress)

        seekBar.progress = 151
        idleMain()

        assertEquals(1_510, BufferPreferences.load(context))
        assertEquals("1510 ms", activity.view<TextView>(R.id.tvBufferValue).text.toString())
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
        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "10.0.0.2"))
        idleMain()

        assertEquals(View.VISIBLE, activity.view<View>(R.id.layoutNowPlaying).visibility)
        assertNotEquals(
            "MPD output off",
            activity.view<TextView>(R.id.tvNowPlaying).text.toString()
        )

        controller.pause()
    }

    @Test
    fun bufferSliderIsDisabledWhileServerIsActive() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val seekBar = activity.view<SeekBar>(R.id.sbBuffer)

        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "10.0.0.2"))
        idleMain()
        assertFalse(seekBar.isEnabled)

        invokeOnStateChanged(activity, ServerState.Idle)
        idleMain()
        assertTrue(seekBar.isEnabled)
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
        setPrivateField(service, "state", ServerState.Running(4713, "10.0.0.8"))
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
    fun mediaKeysAreConsumedWhileTheActivityIsOnScreen() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)
        val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY)
        assertTrue(activity.dispatchKeyEvent(down))
        assertTrue(activity.dispatchKeyEvent(up))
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
}
