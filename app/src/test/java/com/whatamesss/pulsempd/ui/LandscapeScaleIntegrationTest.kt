package com.whatamesss.pulsempd.ui

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.mpd.MpdPreferences
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w1280dp-h720dp-land-mdpi")
class LandscapeScaleIntegrationTest {
    @Test
    fun activityResourceDensityIsRaisedToReferenceProportions() {
        val activity = launchActivity()

        // 1280x720dp at 160dpi scales by 4/3 to about 960x540dp at 213dpi.
        assertEquals(213, activity.resources.configuration.densityDpi)
        assertEquals(213f / 160f, activity.resources.displayMetrics.density, 0.001f)
    }

    @Test
    @Config(qualifiers = "w810dp-h540dp-land-mdpi")
    fun smallerLandscapeDensityIsLoweredToFitReferenceWidth() {
        val activity = launchActivity()

        // 810x540dp at 160dpi scales by 27/32 to 960x640dp at 135dpi.
        assertEquals(135, activity.resources.configuration.densityDpi)
        assertEquals(135f / 160f, activity.resources.displayMetrics.density, 0.001f)
    }

    private fun launchActivity(): MainActivity {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppearancePreferences.setDark(context, false)
        MpdPreferences.save(context, MpdPreferences.Config("mpd", 6600, "out"))
        MpdPreferences.markDefaultsApplied(context)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }
}
