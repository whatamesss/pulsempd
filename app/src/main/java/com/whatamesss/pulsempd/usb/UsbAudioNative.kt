package com.whatamesss.pulsempd.usb

@Suppress("LongParameterList")
internal object UsbAudioNative {
    init {
        System.loadLibrary("pulsempd_usb")
    }

    external fun ensureDriver(fd: Int, controlIface: Int, streamIface: Int): Int

    external fun open(
        fd: Int,
        controlIface: Int,
        streamIface: Int,
        alt: Int,
        outEndpoint: Int,
        feedbackEndpoint: Int,
        clockId: Int,
        maxPacketSize: Int,
        rate: Int,
    ): Long

    external fun write(handle: Long, data: ByteArray, offset: Int, length: Int): Int

    external fun pendingFrames(handle: Long): Long

    external fun flush(handle: Long)

    external fun close(handle: Long)
}
