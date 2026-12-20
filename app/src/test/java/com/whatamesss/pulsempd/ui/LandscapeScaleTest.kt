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
    fun referenceLandscapeScreenKeepsItsDensity() {
        assertNull(
            landscapeScaleOverride(
                config(Configuration.ORIENTATION_LANDSCAPE),
                metrics(1920, 1080, 320), // Hisense: 960x540dp
            )
        )
    }

    @Test
    fun smallerLandscapeScreenKeepsItsDensity() {
        assertNull(
            landscapeScaleOverride(
                config(Configuration.ORIENTATION_LANDSCAPE),
                metrics(1080, 1620, 460), // key2 landscape: below the reference
            )
        )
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
