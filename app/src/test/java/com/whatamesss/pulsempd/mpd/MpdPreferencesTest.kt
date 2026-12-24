package com.whatamesss.pulsempd.mpd

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MpdPreferencesTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun savesAndLoadsConfig() {
        val config = MpdPreferences.Config("mpd.local", 6601, "Android")

        MpdPreferences.save(context, config)

        assertEquals(config, MpdPreferences.load(context))
        assertTrue(MpdPreferences.load(context).isConfigured)
    }

    @Test
    fun remembersLastConfiguredEndpointWhenFieldIsClearedOrSetToNull() {
        val config = MpdPreferences.Config("mpd.local", 6601, "hisense")
        MpdPreferences.save(context, config)

        MpdPreferences.save(context, MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""))
        assertEquals(config, MpdPreferences.lastConfigured(context))

        MpdPreferences.save(
            context,
            MpdPreferences.Config("null", MpdPreferences.DEFAULT_PORT, "hisense")
        )
        assertEquals(config, MpdPreferences.lastConfigured(context))
    }

    @Test
    fun legacyNullConfigStillTargetsDefaultHostWithSavedOutputName() {
        // Simulates a `null:hisense` value saved before the last configured
        // endpoint was persisted. The default MPD host with the retained output
        // name can still be told to disable its output.
        context.getSharedPreferences("pulsempd_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putString("mpd_host", "null")
            .putString("mpd_output", "hisense")
            .commit()

        assertEquals(
            MpdPreferences.Config(
                MpdPreferences.DEFAULT_HOST,
                MpdPreferences.DEFAULT_PORT,
                "hisense"
            ),
            MpdPreferences.lastConfigured(context)
        )
    }

    @Test
    fun blankConfigIsNotConfigured() {
        MpdPreferences.save(context, MpdPreferences.Config("", 6600, ""))

        assertFalse(MpdPreferences.load(context).isConfigured)
    }

    @Test
    fun nullHostDisablesMpdIntegration() {
        assertFalse(MpdPreferences.Config("null", 6600, "hisense").isConfigured)
        assertFalse(MpdPreferences.Config(" NULL ", 6600, "hisense").isConfigured)
        assertFalse(MpdPreferences.Config("null", 6600, "").isConfigured)
        assertFalse(MpdPreferences.configFrom("null:hisense").isConfigured)
        assertTrue(MpdPreferences.Config("mpd", 6600, "hisense").isConfigured)
    }

    @Test
    fun parsesServerField() {
        assertEquals(
            MpdPreferences.Config("mpd.local", 6601, "Android"),
            MpdPreferences.configFrom(" mpd.local:6601 ", " Android ")
        )
        assertEquals(
            MpdPreferences.Config("mpd.local", MpdPreferences.DEFAULT_PORT, "Android"),
            MpdPreferences.configFrom("mpd.local", "Android")
        )
        assertEquals(
            MpdPreferences.Config("mpd.local", 6601, "Android"),
            MpdPreferences.configFrom(" mpd.local:6601:Android ")
        )
    }

    @Test
    fun parsesCombinedServerOutputFieldWithOptionalPort() {
        assertEquals(
            MpdPreferences.Config("mpd", MpdPreferences.DEFAULT_PORT, "hisense"),
            MpdPreferences.configFrom(" mpd:hisense ")
        )
        assertEquals(
            MpdPreferences.Config("mpd", 6601, "hisense"),
            MpdPreferences.configFrom("mpd:6601:hisense")
        )
        assertEquals(
            MpdPreferences.Config("mpd", MpdPreferences.DEFAULT_PORT, ""),
            MpdPreferences.configFrom("mpd")
        )
        assertEquals(
            MpdPreferences.Config("", MpdPreferences.DEFAULT_PORT, ""),
            MpdPreferences.configFrom("  ")
        )
    }

    @Test
    fun combinedFieldRoundTripsConfig() {
        assertEquals(
            "mpd:hisense",
            MpdPreferences.combinedField(
                MpdPreferences.Config("mpd", MpdPreferences.DEFAULT_PORT, "hisense")
            )
        )
        assertEquals(
            "mpd:6601:hisense",
            MpdPreferences.combinedField(MpdPreferences.Config("mpd", 6601, "hisense"))
        )
        assertEquals(
            "mpd",
            MpdPreferences.combinedField(
                MpdPreferences.Config("mpd", MpdPreferences.DEFAULT_PORT, "")
            )
        )
        assertEquals(
            "mpd:6601:",
            MpdPreferences.combinedField(MpdPreferences.Config("mpd", 6601, ""))
        )
        val config = MpdPreferences.Config("mpd", 6601, "hisense")
        assertEquals(config, MpdPreferences.configFrom(MpdPreferences.combinedField(config)))
    }
}
