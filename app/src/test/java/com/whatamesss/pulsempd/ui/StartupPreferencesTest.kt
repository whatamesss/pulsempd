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
class StartupPreferencesTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun defaultsToDisabled() {
        assertFalse(StartupPreferences.isEnabled(context))
    }

    @Test
    fun savesAndLoadsStartAtBoot() {
        StartupPreferences.setEnabled(context, true)
        assertTrue(StartupPreferences.isEnabled(context))

        StartupPreferences.setEnabled(context, false)
        assertFalse(StartupPreferences.isEnabled(context))
    }
}
