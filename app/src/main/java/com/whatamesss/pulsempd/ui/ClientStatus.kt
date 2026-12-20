package com.whatamesss.pulsempd.ui

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.R

/** Status line for a connected client, with a grey compact bits/rate suffix when known. */
fun clientStatusText(context: Context, host: String, format: String): CharSequence =
    statusWithFormat(context, "Client: $host", format)

/** Status line shown while the HTTP stream is playing, e.g. `playing 16:44.1k`. */
fun httpStreamStatus(context: Context, format: String): CharSequence =
    statusWithFormat(context, "playing", format)

private fun statusWithFormat(context: Context, base: String, format: String): CharSequence {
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
