package com.whatamesss.pulsempd.ui

import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.widget.Button
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.R

/** Styles the Play/Stop button: smaller grey caption above the action. */
fun stylePlaybackButton(button: Button) {
    val label = "MPD Control"
    button.text = SpannableString("$label\nPlay / Stop").apply {
        setSpan(
            RelativeSizeSpan(0.8f),
            0,
            label.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        setSpan(
            ForegroundColorSpan(
                ContextCompat.getColor(button.context, R.color.playback_caption)
            ),
            0,
            label.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }
}
