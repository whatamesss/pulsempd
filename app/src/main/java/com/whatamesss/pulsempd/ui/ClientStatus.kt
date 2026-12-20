package com.whatamesss.pulsempd.ui

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.service.ServerState

/** Status line for a connected client, with a grey compact bits/rate suffix when known. */
fun clientStatusText(context: Context, host: String, format: String): CharSequence =
    statusWithFormat(context, "Client: $host", format)

/** Status line for the HTTP stream, showing the MPD server and stream format when known. */
fun serverStatusText(context: Context, host: String, format: String): CharSequence =
    statusWithFormat(context, "Server: $host", format)

/** HTTP stream status using the configured MPD host and polled audio format. */
fun httpStreamStatus(
    context: Context,
    state: ServerState.Streaming,
    format: String,
): CharSequence {
    val server = MpdPreferences.load(context).host.ifBlank { state.source.host }
    return serverStatusText(context, server, format)
}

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
