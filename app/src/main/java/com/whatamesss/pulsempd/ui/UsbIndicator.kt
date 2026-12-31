package com.whatamesss.pulsempd.ui

import android.content.Context
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.databinding.ActivityMainBinding
import com.whatamesss.pulsempd.service.PulseAudioService

/**
 * Dims the USB label only when no supported DAC is detected. A detected but
 * unused DAC keeps normal text colour; green means direct USB is ready/active;
 * red means the direct USB sink is resampling to a DAC-supported rate.
 */
internal fun updateUsbIndicator(
    context: Context,
    binding: ActivityMainBinding,
    service: PulseAudioService?,
) {
    val resampling = service?.isUsbResampling() == true
    val green = service?.isUsbIndicatorGreen() == true
    val label = service?.usbIndicatorLabel() ?: "USB:"
    binding.tvUsb.text = label
    val connected = label != "USB:"
    val color = when {
        resampling -> R.color.colorError
        green -> R.color.status_ok
        connected -> R.color.text_primary
        else -> R.color.indicator_inactive
    }
    binding.tvUsb.setTextColor(ContextCompat.getColor(context, color))
}
