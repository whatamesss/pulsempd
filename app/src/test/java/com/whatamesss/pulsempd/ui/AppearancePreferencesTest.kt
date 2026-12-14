package com.whatamesss.pulsempd.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppearancePreferencesTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun defaultsToLightMode() {
        assertFalse(AppearancePreferences.isDark(context))
    }

    @Test
    fun savesAndLoadsDarkMode() {
        AppearancePreferences.setDark(context, true)
        assertTrue(AppearancePreferences.isDark(context))

        AppearancePreferences.setDark(context, false)
        assertFalse(AppearancePreferences.isDark(context))
    }
}
