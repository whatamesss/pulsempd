package com.whatamesss.pulsempd.service

import android.annotation.SuppressLint
import android.content.Context

/** Which audio transport PulseMPD uses between MPD and the local speaker. */
enum class AudioBackend {
    PULSEAUDIO,
    HTTP,
    ;

    companion object {
        fun fromStored(value: String?): AudioBackend =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: PULSEAUDIO
    }
}

/** Remembers the selected backend across launches and restarts. */
object BackendPreferences {
    private const val PREFS_NAME = "pulsempd_prefs"
    private const val KEY_BACKEND = "audio_backend"

    fun load(context: Context): AudioBackend =
        AudioBackend.fromStored(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_BACKEND, null)
        )

    // commit() so a reboot or update right after selecting the backend keeps it.
    @SuppressLint("ApplySharedPref")
    fun save(context: Context, backend: AudioBackend) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BACKEND, backend.name)
            .commit()
    }
}
