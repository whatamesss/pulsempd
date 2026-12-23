package com.whatamesss.pulsempd.ui

import android.content.res.Configuration
import android.util.DisplayMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LandscapeScaleTest {
    private fun config(orientation: Int) = Configuration().apply {
        this.orientation = orientation
    }

    private fun metrics(width: Int, height: Int, densityDpi: Int): DisplayMetrics =
        DisplayMetrics().apply {
            widthPixels = width
            heightPixels = height
            this.densityDpi = densityDpi
            density = densityDpi / 160f
        }

    @Test
    fun largerLandscapeScreenScalesToReferenceProportions() {
        val override = landscapeScaleOverride(
            config(Configuration.ORIENTATION_LANDSCAPE),
            metrics(1920, 1080, 240), // Saro: 1280x720dp -> 960x540dp
        )
        assertEquals(320, override?.densityDpi)
    }

    @Test
    fun highResolutionLandscapeScreenScalesToDisplaySize() {
        val override = landscapeScaleOverride(
            config(Configuration.ORIENTATION_LANDSCAPE),
            metrics(3840, 2160, 240),
        )
        assertEquals(640, override?.densityDpi)
    }

    @Test
    fun referenceLandscapeScreenKeepsItsDensity() {
        assertNull(
            landscapeScaleOverride(
                config(Configuration.ORIENTATION_LANDSCAPE),
                metrics(1920, 1080, 320), // Hisense: 960x540dp
            )
        )
    }

    @Test
    fun smallerLandscapeScreenScalesDownToReferenceProportions() {
        val override = landscapeScaleOverride(
            config(Configuration.ORIENTATION_LANDSCAPE),
            metrics(1620, 1080, 460), // key2 landscape: 563x376dp -> 960x640dp
        )
        assertEquals(270, override?.densityDpi)
    }

    @Test
    fun ultrawideLandscapeFitsHeightAndKeepsExtraWidth() {
        val override = landscapeScaleOverride(
            config(Configuration.ORIENTATION_LANDSCAPE),
            metrics(2560, 1080, 240),
        )
        assertEquals(320, override?.densityDpi)
    }

    @Test
    fun portraitScreenIsNeverScaled() {
        assertNull(
            landscapeScaleOverride(
                config(Configuration.ORIENTATION_PORTRAIT),
                metrics(1920, 1080, 240),
            )
        )
    }
}
