package com.whatamesss.pulsempd.ui

import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import androidx.test.core.app.ApplicationProvider
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.MpdPreferences
import org.junit.Assert.assertEquals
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
    fun opensWithNowPlayingAtTheTopWithoutExtraBottomSpace() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppearancePreferences.setDark(context, false)
        MpdPreferences.save(context, MpdPreferences.Config("mpd", 6600, "out"))
        MpdPreferences.markDefaultsApplied(context)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()

        val nowPlaying = activity.findViewById<View>(R.id.layoutNowPlaying)
        val scrollView = nowPlaying.parent.parent as ScrollView
        val content = scrollView.getChildAt(0)
        assertEquals(View.VISIBLE, nowPlaying.visibility)
        assertEquals(content.paddingTop, nowPlaying.top)
        assertEquals(0, scrollView.scrollY)
        assertEquals(
            activity.resources.getDimensionPixelSize(R.dimen.activity_padding_vertical),
            content.paddingBottom,
        )
    }
}
