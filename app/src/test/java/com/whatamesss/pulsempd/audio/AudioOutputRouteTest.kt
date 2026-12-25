package com.whatamesss.pulsempd.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.AudioDeviceInfoBuilder

@RunWith(RobolectricTestRunner::class)
class AudioOutputRouteTest {
    @Test
    fun prefersConnectedUsbDacOverSpdif() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(AudioManager::class.java)
        val spdif = device(AudioDeviceInfo.TYPE_LINE_DIGITAL)
        val usb = device(AudioDeviceInfo.TYPE_USB_HEADSET)
        shadowOf(manager).setOutputDevices(listOf(spdif, usb))

        assertEquals(usb, preferredFallbackDevice(context, vendorRoutingSupported = true))
    }

    @Test
    fun acceptsUsbDeviceTypeWhenUsbHeadsetIsAbsent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(AudioManager::class.java)
        val usb = device(AudioDeviceInfo.TYPE_USB_DEVICE)
        shadowOf(manager).setOutputDevices(listOf(device(AudioDeviceInfo.TYPE_LINE_DIGITAL), usb))

        assertEquals(usb, preferredFallbackDevice(context, vendorRoutingSupported = true))
    }

    @Test
    fun fallsBackToSpdifWithoutUsbDac() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(AudioManager::class.java)
        val spdif = device(AudioDeviceInfo.TYPE_LINE_DIGITAL)
        shadowOf(manager).setOutputDevices(
            listOf(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), spdif)
        )

        assertEquals(spdif, preferredFallbackDevice(context, vendorRoutingSupported = true))
    }

    @Test
    fun fallsBackToBuiltInSpeakerWithoutUsbOrSpdif() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(AudioManager::class.java)
        val speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        shadowOf(manager).setOutputDevices(listOf(speaker))

        assertEquals(speaker, preferredFallbackDevice(context, vendorRoutingSupported = true))
    }

    @Test
    fun leavesAndroidRoutingAloneWithoutVendorAudioService() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(AudioManager::class.java)
        shadowOf(manager).setOutputDevices(
            listOf(
                device(AudioDeviceInfo.TYPE_USB_HEADSET),
                device(AudioDeviceInfo.TYPE_LINE_DIGITAL),
                device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
            )
        )

        assertNull(preferredFallbackDevice(context, vendorRoutingSupported = false))
    }

    @Test
    fun returnsNullWhenNoOutputDeviceIsAvailable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(AudioManager::class.java)
        shadowOf(manager).setOutputDevices(emptyList())

        assertNull(preferredFallbackDevice(context, vendorRoutingSupported = true))
    }

    private fun device(type: Int): AudioDeviceInfo =
        AudioDeviceInfoBuilder.newBuilder().setType(type).build()
}
