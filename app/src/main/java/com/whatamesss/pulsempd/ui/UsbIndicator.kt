package com.whatamesss.pulsempd.ui

import android.content.Context
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.databinding.ActivityMainBinding
import com.whatamesss.pulsempd.service.PulseAudioService

/**
 * Greys the USB label during Android playback; green means direct USB is
 * ready/active; red means the direct USB sink is resampling to a DAC-supported
 * rate.
 */
internal fun updateUsbIndicator(
    context: Context,
    binding: ActivityMainBinding,
    service: PulseAudioService?,
) {
    val resampling = service?.isUsbResampling() == true
    val green = service?.isUsbIndicatorGreen() == true
    binding.tvUsb.text = service?.usbIndicatorLabel() ?: "USB:"
    val color = when {
        resampling -> R.color.colorError
        green -> R.color.status_ok
        else -> R.color.usb_inactive
    }
    binding.tvUsb.setTextColor(ContextCompat.getColor(context, color))
}
