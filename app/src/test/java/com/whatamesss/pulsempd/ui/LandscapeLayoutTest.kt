package com.whatamesss.pulsempd.ui

import android.content.Context
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.MpdPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class LandscapeLayoutTest {
    @Test
    @Config(qualifiers = "w960dp-h640dp-land-mdpi")
    fun key2LandscapeFillsAvailableHeightWithLargerButtonsAndWiderTransport() {
        val activity = launchActivity()

        val root = activity.findViewById<View>(R.id.tvTitle).parent as View
        val nowPlaying = activity.findViewById<View>(R.id.layoutNowPlaying)
        val controls = activity.findViewById<View>(R.id.layoutControls)
        val transport = activity.findViewById<View>(R.id.layoutTransport)
        val settings = activity.findViewById<View>(R.id.layoutSettings)
        val play = activity.findViewById<View>(R.id.btnPlayback)
        val prev = activity.findViewById<View>(R.id.btnPrev)
        val toggle = activity.findViewById<View>(R.id.btnToggle)
        val padding = activity.resources.getDimensionPixelSize(R.dimen.activity_padding_vertical)

        // The transport column takes a substantial share of the landscape width
        // instead of leaving the settings column mostly empty horizontally.
        assertTrue(transport.width >= root.width * 0.35f)
        assertTrue(transport.width > settings.width * 0.6f)

        // The controls stretch between Now Playing and the bottom-pinned toggle,
        // letting the transport buttons grow into the extra key2 height. The
        // Start/Stop button also grows to a comfortable full-width touch target.
        assertEquals(nowPlaying.bottom, controls.top - dp(activity, 12))
        assertEquals(toggle.top, controls.bottom + dp(activity, 12))
        assertEquals(root.height - padding, toggle.bottom)
        assertTrue(nowPlaying.height >= dp(activity, 56))
        assertTrue(controls.height > dp(activity, 260))
        assertTrue(play.height > dp(activity, 140))
        assertTrue(play.height < dp(activity, 160))
        assertTrue(prev.height > dp(activity, 100))
        assertTrue(play.width >= transport.width)
        assertEquals(dp(activity, 84), toggle.height)
        assertEquals(sp(activity, 32f), textSize(activity, R.id.btnPlayback), 0.5f)
        assertEquals(sp(activity, 28f), textSize(activity, R.id.btnPrev), 0.5f)
        assertEquals(sp(activity, 28f), textSize(activity, R.id.btnNext), 0.5f)
        assertEquals(sp(activity, 24f), textSize(activity, R.id.btnToggle), 0.5f)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun referenceLandscapeKeepsCompactButtonsWithBottomPinnedStartStop() {
        val activity = launchActivity()

        val root = activity.findViewById<View>(R.id.tvTitle).parent as View
        val nowPlaying = activity.findViewById<View>(R.id.layoutNowPlaying)
        val controls = activity.findViewById<View>(R.id.layoutControls)
        val transport = activity.findViewById<View>(R.id.layoutTransport)
        val settings = activity.findViewById<View>(R.id.layoutSettings)
        val play = activity.findViewById<View>(R.id.btnPlayback)
        val prev = activity.findViewById<View>(R.id.btnPrev)
        val toggle = activity.findViewById<View>(R.id.btnToggle)
        val padding = activity.resources.getDimensionPixelSize(R.dimen.activity_padding_vertical)

        // The tighter landscape top inset keeps the reference page fitting the
        // viewport without a scrollbar.
        assertEquals(
            activity.resources.getDimensionPixelSize(R.dimen.activity_padding_top_landscape),
            root.paddingTop,
        )

        // The transport column takes a larger share of the landscape width and
        // moves the settings fields to its right, while Start/Stop stays pinned
        // to the bottom edge with compact button heights.
        assertTrue(transport.width >= root.width * 0.35f)
        assertTrue(transport.width > settings.width * 0.6f)
        assertTrue(settings.left > dp(activity, 240))
        assertTrue(play.width >= transport.width)
        assertTrue(prev.width > dp(activity, 150))
        assertEquals(dp(activity, 52), toggle.height)
        assertEquals(root.height - padding, toggle.bottom)
        assertTrue(toggle.top > controls.bottom)
        assertTrue(nowPlaying.height >= dp(activity, 56))
        assertTrue(controls.height >= dp(activity, 256))
        assertTrue(play.height >= dp(activity, 140))
        assertTrue(prev.height >= dp(activity, 105))
        assertEquals(sp(activity, 24f), textSize(activity, R.id.btnPlayback), 0.5f)
        assertEquals(sp(activity, 18f), textSize(activity, R.id.btnToggle), 0.5f)
    }

    private fun textSize(activity: MainActivity, id: Int): Float =
        activity.findViewById<TextView>(id).textSize

    private fun dp(activity: MainActivity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    private fun sp(activity: MainActivity, value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            value,
            activity.resources.displayMetrics,
        )

    private fun launchActivity(): MainActivity {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MpdPreferences.save(context, MpdPreferences.Config("mpd", 6600, "out"))
        MpdPreferences.markDefaultsApplied(context)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }
}
