package com.whatamesss.pulsempd.ui

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.HttpSourceProbe
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.service.AudioBackend
import com.whatamesss.pulsempd.service.BackendPreferences
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class ResamplingIndicatorLayoutTest {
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
    @Config(qualifiers = "w411dp-h891dp-port")
    fun portraitPlacesResamplingOnTheSecondStatusLine() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val view = activity.findViewById<TextView>(R.id.tvResampling)
        val params = view.layoutParams as FrameLayout.LayoutParams
        assertEquals(Gravity.BOTTOM or Gravity.START, params.gravity)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun landscapeCentersResamplingInTheStatusBox() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val view = activity.findViewById<TextView>(R.id.tvResampling)
        val params = view.layoutParams as FrameLayout.LayoutParams
        assertEquals(Gravity.CENTER, params.gravity)
    }
}
