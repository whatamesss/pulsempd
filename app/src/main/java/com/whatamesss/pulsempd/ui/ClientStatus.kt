package com.whatamesss.pulsempd.ui

/** Status line for a connected client, with a compact rate suffix when known. */
fun clientStatusText(host: String, format: String): String =
    if (format.isBlank()) {
        "Client: $host"
    } else {
        "Client: $host $format"
    }

/** Status line when the server is listening but no client is connected. */
const val CLIENT_NONE = "Client: None"
