package com.whatamesss.pulsempd.audio

import android.media.MediaPlayer
import org.junit.Assert.assertEquals
import org.junit.Test

class HttpStreamPlayerTest {
    @Test
    fun systemErrorReportsStreamTimeout() {
        assertEquals(
            "HTTP stream timed out",
            mediaPlayerErrorMessage(MediaPlayer.MEDIA_ERROR_UNKNOWN, Int.MIN_VALUE),
        )
    }

    @Test
    fun timedOutErrorReportsStreamTimeout() {
        assertEquals(
            "HTTP stream timed out",
            mediaPlayerErrorMessage(MediaPlayer.MEDIA_ERROR_UNKNOWN, MediaPlayer.MEDIA_ERROR_TIMED_OUT),
        )
    }

    @Test
    fun otherErrorsKeepPlayerDetails() {
        assertEquals(
            "HTTP player error 1/-1007",
            mediaPlayerErrorMessage(1, MediaPlayer.MEDIA_ERROR_MALFORMED),
        )
    }
}
