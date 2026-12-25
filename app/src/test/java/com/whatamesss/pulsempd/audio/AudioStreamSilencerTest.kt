package com.whatamesss.pulsempd.audio

import android.content.Context
import android.media.AudioManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test

class AudioStreamSilencerTest {

    @Test
    fun directUsbMutesKodiMediaAndSystemStreamsThenRestores() {
        val context = mockk<Context>(relaxed = true)
        val manager = mockk<AudioManager>(relaxed = true)
        every { manager.isStreamMute(any()) } returns false
        val silencer = AudioStreamSilencer(context, manager)

        silencer.update(active = true, directUsb = true)
        silencer.update(active = true, directUsb = true)

        for (stream in listOf(
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_SYSTEM,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_NOTIFICATION,
        )) {
            verify(exactly = 1) {
                manager.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
            }
        }

        silencer.release()
        for (stream in listOf(
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_SYSTEM,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_NOTIFICATION,
        )) {
            verify(exactly = 1) {
                manager.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
            }
        }
    }

    @Test
    fun fallbackAudioMutesSystemButLeavesMusicPlaying() {
        val context = mockk<Context>(relaxed = true)
        val manager = mockk<AudioManager>(relaxed = true)
        every { manager.isStreamMute(any()) } returns false
        val silencer = AudioStreamSilencer(context, manager)

        silencer.update(active = true, directUsb = false)

        verify(exactly = 0) {
            manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        }
        verify(exactly = 1) {
            manager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
        }
        verify(exactly = 1) {
            manager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
        }
        verify(exactly = 1) {
            manager.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0)
        }
    }

    @Test
    fun streamsAlreadyMutedByUserAreNotChanged() {
        val context = mockk<Context>(relaxed = true)
        val manager = mockk<AudioManager>(relaxed = true)
        every { manager.isStreamMute(any()) } returns true
        val silencer = AudioStreamSilencer(context, manager)

        silencer.update(active = true, directUsb = true)
        silencer.release()

        verify(exactly = 0) {
            manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        }
        verify(exactly = 0) {
            manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        }
    }

    @Test
    fun switchingFromDirectToFallbackUnmutesOnlyMusic() {
        val context = mockk<Context>(relaxed = true)
        val manager = mockk<AudioManager>(relaxed = true)
        every { manager.isStreamMute(any()) } returns false
        val silencer = AudioStreamSilencer(context, manager)

        silencer.update(active = true, directUsb = true)
        silencer.update(active = true, directUsb = false)

        verify(exactly = 1) {
            manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        }
        verify(exactly = 0) {
            manager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
        }
    }
}
