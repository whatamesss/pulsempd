package com.whatamesss.pulsempd.ui

import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.MpdPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class LandscapeLaunchTest {
    @Test
    fun landscapeOpensAtTheBottomWithoutExtraPaddingOrInstructionLine() {
        val activity = launchActivity()

        val nowPlaying = activity.findViewById<View>(R.id.layoutNowPlaying)
        val scrollView = nowPlaying.parent.parent as ScrollView
        assertEquals(View.VISIBLE, nowPlaying.visibility)
        assertTrue(nowPlaying.top > 0)
        assertEquals(maxScroll(scrollView), scrollView.scrollY)
        assertEquals(
            activity.resources.getDimensionPixelSize(R.dimen.activity_padding_vertical),
            scrollView.getChildAt(0).paddingBottom,
        )
        assertFalse(containsText(activity.findViewById(android.R.id.content), "PulseAudio uses MPD's Pulse output"))
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun smallLandscapeOpensScrolledAllTheWayDown() {
        val activity = launchActivity()

        val nowPlaying = activity.findViewById<View>(R.id.layoutNowPlaying)
        val scrollView = nowPlaying.parent.parent as ScrollView
        val maxScroll = maxScroll(scrollView)
        assertTrue(maxScroll > 0)
        assertEquals(maxScroll, scrollView.scrollY)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun landscapeStaysAtBottomWhenNowPlayingRowAppearsLater() {
        val activity = launchActivity()
        val nowPlaying = activity.findViewById<View>(R.id.layoutNowPlaying)
        val scrollView = nowPlaying.parent.parent as ScrollView

        nowPlaying.visibility = View.GONE
        shadowOf(Looper.getMainLooper()).idle()
        nowPlaying.visibility = View.VISIBLE
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(maxScroll(scrollView), scrollView.scrollY)
    }

    @Test
    fun launchFocusRequestsTouchModeFocusForStartStop() {
        val activity = launchActivity()
        val nowPlaying = activity.findViewById<View>(R.id.layoutNowPlaying)
        val scrollView = nowPlaying.parent.parent as ScrollView
        val target = mockk<View>(relaxed = true)
        every { target.requestFocusFromTouch() } returns true

        alignLaunchScroll(scrollView, target, landscape = true, requestFocus = true)
        shadowOf(Looper.getMainLooper()).idle()

        verify { target.requestFocusFromTouch() }
        verify(exactly = 0) { target.requestFocus() }
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp-port")
    fun smallPortraitOpensScrolledAllTheWayUp() {
        val activity = launchActivity()

        val nowPlaying = activity.findViewById<View>(R.id.layoutNowPlaying)
        val scrollView = nowPlaying.parent.parent as ScrollView
        assertTrue(maxScroll(scrollView) > 0)
        assertEquals(0, scrollView.scrollY)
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

    private fun maxScroll(scrollView: ScrollView): Int {
        val viewport =
            scrollView.height - scrollView.paddingTop - scrollView.paddingBottom
        return (scrollView.getChildAt(0).height - viewport).coerceAtLeast(0)
    }

    private fun containsText(view: View, needle: String): Boolean {
        if (view is TextView && view.text?.contains(needle) == true) return true
        val group = view as? android.view.ViewGroup
        return group != null &&
            (0 until group.childCount).any { containsText(group.getChildAt(it), needle) }
    }
}
