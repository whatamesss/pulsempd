package com.whatamesss.pulsempd.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Picks the best Android output for streams that use the AudioTrack fallback,
 * such as sub-44.1 kHz streams or mono. A connected USB DAC comes first so
 * those streams still play through the DAC when it is attached; otherwise
 * prefer SPDIF over the TV's internal speaker.
 */
internal fun preferredFallbackDevice(context: Context): AudioDeviceInfo? {
    val manager = context.getSystemService(AudioManager::class.java) ?: return null
    return runCatching {
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_LINE_DIGITAL }
    }.getOrNull()
}
