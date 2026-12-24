package com.whatamesss.pulsempd.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Picks the best Android output for streams that use the AudioTrack fallback,
 * such as sub-44.1 kHz streams or mono, and for Android audio after PulseMPD
 * releases direct USB. Order: attached USB DAC, then SPDIF, then the TV's
 * built-in speaker.
 */
internal fun preferredFallbackDevice(context: Context): AudioDeviceInfo? {
    val manager = context.getSystemService(AudioManager::class.java) ?: return null
    return runCatching {
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_LINE_DIGITAL }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }.getOrNull()
}
