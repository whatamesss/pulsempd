package com.whatamesss.pulsempd.ui

/** Status line for a connected client, with a compact format suffix when known. */
fun clientStatusText(host: String, format: String): String =
    if (format.isBlank()) {
        "Client connected: $host"
    } else {
        "Client connected: $host@$format"
    }
