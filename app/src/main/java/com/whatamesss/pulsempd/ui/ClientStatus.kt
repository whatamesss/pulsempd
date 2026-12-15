package com.whatamesss.pulsempd.ui

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.R

/** Status line for a connected client, with a grey compact bits/rate suffix when known. */
fun clientStatusText(context: Context, host: String, format: String): CharSequence {
    val base = "Client: $host"
    if (format.isBlank()) return base
    return SpannableString("$base $format").apply {
        setSpan(
            ForegroundColorSpan(
                ContextCompat.getColor(context, R.color.text_secondary)
            ),
            base.length + 1,
            length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }
}

/** Status line when the server is listening but no client is connected. */
const val CLIENT_NONE = "Client: None"
