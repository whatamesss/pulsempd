package com.whatamesss.pulsempd.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Hisense TVs can fall back to the internal speaker after USB audio detaches
 * even when SPDIF is the configured output. Prefer SPDIF for PulseMPD's
 * Android fallback when the device exposes one.
 */
internal fun preferredFallbackDevice(context: Context): AudioDeviceInfo? {
    val manager = context.getSystemService(AudioManager::class.java) ?: return null
    return runCatching {
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_LINE_DIGITAL }
    }.getOrNull()
}
