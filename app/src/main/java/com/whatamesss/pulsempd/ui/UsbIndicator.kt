package com.whatamesss.pulsempd.ui

import android.content.Context
import android.view.View
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.databinding.ActivityMainBinding
import com.whatamesss.pulsempd.service.PulseAudioService

/** Greys the USB label during Android playback; green means direct USB is ready/active. */
internal fun updateUsbIndicator(
    context: Context,
    binding: ActivityMainBinding,
    service: PulseAudioService?,
) {
    val green = service?.isUsbIndicatorGreen() == true
    binding.tvUsb.text = service?.usbIndicatorLabel() ?: "USB:"
    binding.tvUsb.setTextColor(
        ContextCompat.getColor(
            context,
            if (green) R.color.status_ok else R.color.usb_inactive,
        )
    )
    binding.tvResampling.visibility =
        if (service?.isUsbResampling() == true) View.VISIBLE else View.GONE
}
