package com.whatamesss.pulsempd.ui

import android.content.Context
import android.os.Looper
import android.view.View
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

@RunWith(RobolectricTestRunner::class)
class UsbIndicatorUiTest {

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppearancePreferences.setDark(context, false)
        BackendPreferences.save(context, AudioBackend.PULSEAUDIO)
        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
        MpdPreferences.markDefaultsApplied(context)
        HttpSourceProbe.resolver = { it }
    }

    @Test
    fun titleAndUsbIndicatorReflectServerAndDirectUsbState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val title = activity.findViewById<TextView>(R.id.tvTitle)
        val usb = activity.findViewById<TextView>(R.id.tvUsb)
        val primary = context.getColor(R.color.text_primary)
        val grey = context.getColor(R.color.usb_inactive)
        val green = context.getColor(R.color.status_ok)

        assertEquals("PulseMPD", title.text.toString())
        assertEquals(primary, title.currentTextColor)
        assertEquals("USB:", usb.text.toString())
        assertEquals(grey, usb.currentTextColor)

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
        assertEquals(grey, usb.currentTextColor)

        val resampling = activity.findViewById<TextView>(R.id.tvResampling)
        assertEquals(View.GONE, resampling.visibility)
        every { service.isUsbResampling() } returns true
        invokeOnStateChanged(
            activity,
            ServerState.ClientConnected("127.0.0.1", "127.0.0.1", 4713, "16:32k")
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, resampling.visibility)
        assertEquals("resampling", resampling.text.toString())
        assertEquals(context.getColor(R.color.colorError), resampling.currentTextColor)

        every { service.isUsbResampling() } returns false
        invokeOnStateChanged(activity, ServerState.Idle)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, resampling.visibility)
        assertEquals(primary, title.currentTextColor)
    }

    private fun invokeOnStateChanged(activity: MainActivity, state: ServerState) {
        val m = MainActivity::class.java.getDeclaredMethod("onStateChanged", ServerState::class.java)
        m.isAccessible = true
        m.invoke(activity, state)
    }
}
