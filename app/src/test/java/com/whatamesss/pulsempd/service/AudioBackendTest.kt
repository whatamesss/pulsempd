package com.whatamesss.pulsempd.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AudioBackendTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun existingInstallsDefaultToPulseAudio() {
        assertEquals(AudioBackend.PULSEAUDIO, BackendPreferences.load(context))
        assertEquals(AudioBackend.PULSEAUDIO, AudioBackend.fromStored(null))
        assertEquals(AudioBackend.PULSEAUDIO, AudioBackend.fromStored("unknown"))
    }

    @Test
    fun backendSelectionPersists() {
        BackendPreferences.save(context, AudioBackend.HTTP)
        assertEquals(AudioBackend.HTTP, BackendPreferences.load(context))

        BackendPreferences.save(context, AudioBackend.PULSEAUDIO)
        assertEquals(AudioBackend.PULSEAUDIO, BackendPreferences.load(context))
    }

    @Test
    fun storedBackendNamesAreCaseInsensitive() {
        assertEquals(AudioBackend.HTTP, AudioBackend.fromStored("http"))
        assertEquals(AudioBackend.PULSEAUDIO, AudioBackend.fromStored("pulseaudio"))
    }
}
