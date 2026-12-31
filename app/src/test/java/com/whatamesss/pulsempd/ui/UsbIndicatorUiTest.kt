package com.whatamesss.pulsempd.ui

import android.content.Context
import android.os.Looper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.HttpSourceProbe
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.service.AudioBackend
import com.whatamesss.pulsempd.service.BackendPreferences
import com.whatamesss.pulsempd.service.PulseAudioService
import com.whatamesss.pulsempd.service.ServerState
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.view.ViewGroup
import androidx.constraintlayout.widget.ConstraintLayout
import org.junit.Assert.assertTrue

@RunWith(RobolectricTestRunner::class)
class UsbIndicatorUiTest {

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BackendPreferences.save(context, AudioBackend.PULSEAUDIO)
        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
        MpdPreferences.markDefaultsApplied(context)
        HttpSourceProbe.resolver = { it }
    }

    @Test
    fun titleAndUsbIndicatorReflectServerAndDirectUsbState() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val title = activity.findViewById<TextView>(R.id.tvTitle)
        val usb = activity.findViewById<TextView>(R.id.tvUsb)
        val primary = activity.getColor(R.color.text_primary)
        val inactive = activity.getColor(R.color.indicator_inactive)
        val green = activity.getColor(R.color.status_ok)
        val red = activity.getColor(R.color.colorError)

        assertEquals("PulseMPD", title.text.toString())
        assertEquals(primary, title.currentTextColor)
        assertEquals("USB:", usb.text.toString())
        assertEquals(inactive, usb.currentTextColor)

        val service = mockk<PulseAudioService>(relaxed = true)
        every { service.isUsbIndicatorGreen() } returns true
        every { service.usbIndicatorLabel() } returns "USB: SMSL USB AUDIO"
        val serviceField = MainActivity::class.java.getDeclaredField("service")
        serviceField.isAccessible = true
        serviceField.set(activity, service)
        invokeOnStateChanged(activity, ServerState.Running(port = 4713, ip = "127.0.0.1"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(green, title.currentTextColor)
        assertEquals(green, usb.currentTextColor)
        assertEquals("USB: SMSL USB AUDIO", usb.text.toString())

        every { service.isUsbIndicatorGreen() } returns false
        invokeOnStateChanged(
            activity,
            ServerState.ClientConnected("127.0.0.1", "127.0.0.1", 4713, "16:44.1k")
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(primary, usb.currentTextColor)

        every { service.isUsbResampling() } returns true
        invokeOnStateChanged(
            activity,
            ServerState.ClientConnected("127.0.0.1", "127.0.0.1", 4713, "16:32k")
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(red, usb.currentTextColor)
        assertEquals("USB: SMSL USB AUDIO", usb.text.toString())

        every { service.isUsbResampling() } returns false
        invokeOnStateChanged(activity, ServerState.Idle)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(primary, usb.currentTextColor)
        assertEquals(primary, title.currentTextColor)

        every { service.usbIndicatorLabel() } returns "USB:"
        invokeOnStateChanged(activity, ServerState.Idle)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(inactive, usb.currentTextColor)
    }

    @Test
    fun versionSitsBesideTitleInSmallerDimmedGreyType() {
        assertVersionLabel(Robolectric.buildActivity(MainActivity::class.java).setup().get())
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun landscapeVersionSitsBesideTitleInSmallerDimmedGreyType() {
        assertVersionLabel(Robolectric.buildActivity(MainActivity::class.java).setup().get())
    }

    private fun assertVersionLabel(activity: MainActivity) {
        val title = activity.findViewById<TextView>(R.id.tvTitle)
        val version = activity.findViewById<TextView>(R.id.tvVersion)
        val bluetooth = activity.findViewById<TextView>(R.id.tvBluetoothStatus)
        val usb = activity.findViewById<TextView>(R.id.tvUsb)

        assertEquals("PulseMPD", title.text.toString())
        assertEquals("v1.1.5", version.text.toString())
        assertEquals(activity.getColor(R.color.usb_inactive), version.currentTextColor)
        assertTrue(version.textSize < bluetooth.textSize)
        assertTrue(version.textSize < usb.textSize)

        val titleParams = title.layoutParams as ConstraintLayout.LayoutParams
        val versionParams = version.layoutParams as ConstraintLayout.LayoutParams
        val bluetoothParams = bluetooth.layoutParams as ConstraintLayout.LayoutParams
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, versionParams.width)
        assertEquals(R.id.tvTitle, versionParams.startToEnd)
        assertEquals(R.id.tvTitle, versionParams.baselineToBaseline)
        assertEquals(R.id.tvVersion, bluetoothParams.startToEnd)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, titleParams.width)
    }

    private fun invokeOnStateChanged(activity: MainActivity, state: ServerState) {
        val m = MainActivity::class.java.getDeclaredMethod("onStateChanged", ServerState::class.java)
        m.isAccessible = true
        m.invoke(activity, state)
    }
}
