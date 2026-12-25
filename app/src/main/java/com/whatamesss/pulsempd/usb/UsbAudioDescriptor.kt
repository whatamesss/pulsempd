package com.whatamesss.pulsempd.usb

/** The PCM alternate setting and clock selected from a UAC2 configuration. */
data class UsbPcmFormat(
    val interfaceId: Int,
    val altSetting: Int,
    val outEndpoint: Int,
    val maxPacketSize: Int,
    val feedbackEndpoint: Int,
    val subslotSize: Int,
    val bitResolution: Int,
    val channels: Int,
)

data class UsbSampleRateRange(
    val min: Int,
    val max: Int,
    val resolution: Int,
) {
    fun contains(rate: Int): Boolean {
        if (rate < min || rate > max) return false
        return min == max || resolution == 0 || (rate - min) % resolution == 0
    }
}

data class UsbAudioTopology(
    val controlInterface: Int,
    val clockSourceId: Int,
    val format: UsbPcmFormat,
    val sampleRates: List<UsbSampleRateRange> = emptyList(),
)

/**
 * Minimal UAC2 descriptor reader for direct playback.
 *
 * Only the pieces needed to claim a stereo PCM streaming interface and set its
 * clock are parsed. The first matching 32-bit, 4-byte-subslot alternate setting
 * wins; anything else falls back to Android's normal audio path.
 */
@Suppress("TooManyFunctions")
object UsbAudioDescriptor {
    private const val DESCRIPTOR_INTERFACE = 0x04
    private const val DESCRIPTOR_ENDPOINT = 0x05
    private const val DESCRIPTOR_CS_INTERFACE = 0x24

    private const val AUDIO_CLASS = 0x01
    private const val AUDIO_CONTROL_SUBCLASS = 0x01
    private const val AUDIO_STREAMING_SUBCLASS = 0x02
    private const val UAC2_PROTOCOL = 0x20

    private const val AC_INPUT_TERMINAL = 0x02
    private const val AC_CLOCK_SOURCE = 0x0a
    private const val AC_CLOCK_SELECTOR = 0x0b
    private const val AS_GENERAL = 0x01
    private const val AS_FORMAT_TYPE = 0x02

    private const val FORMAT_TYPE_I = 0x01
    private const val FORMAT_TYPE_I_PCM = 0x01
    private const val TERMINAL_USB_STREAMING = 0x0101

    private const val ENDPOINT_ISOCHRONOUS = 0x01
    private const val ENDPOINT_FEEDBACK = 0x10

    private class InterfaceState(
        val number: Int,
        val alt: Int,
        val interfaceClass: Int,
        val subclass: Int,
        val protocol: Int,
    ) {
        var formatType = 0
        var formats = 0
        var channels = 0
        var subslotSize = 0
        var bitResolution = 0
        var outEndpoint = 0
        var maxPacketSize = 0
        var outInterval = 0
        var feedbackEndpoint = 0
        var feedbackMaxPacket = 0

        val isControl: Boolean
            get() = interfaceClass == AUDIO_CLASS && subclass == AUDIO_CONTROL_SUBCLASS

        val isStreaming: Boolean
            get() = interfaceClass == AUDIO_CLASS && subclass == AUDIO_STREAMING_SUBCLASS
    }

    private class ParseState {
        var controlInterface = -1
        var inputClock = -1
        val clockSources = mutableMapOf<Int, Int>()
        val clockSelectors = mutableMapOf<Int, List<Int>>()
        val formats = mutableListOf<UsbPcmFormat>()
        var current: InterfaceState? = null
    }

    fun parse(bytes: ByteArray, length: Int = bytes.size): UsbAudioTopology? {
        if (length < 9 || length > bytes.size) return null
        val declaredLength = little16(bytes, 2)
        val limit = if (declaredLength in 9..length) declaredLength else length
        val state = ParseState()
        var offset = 0
        var valid = true
        while (valid && offset + 2 <= limit) {
            val descriptorLength = bytes[offset].toInt() and 0xff
            if (descriptorLength < 2 || offset + descriptorLength > limit) {
                valid = false
            } else {
                val descriptorType = bytes[offset + 1].toInt() and 0xff
                val descriptor = bytes.copyOfRange(offset, offset + descriptorLength)
                if (handleDescriptor(descriptorType, descriptor, state)) {
                    offset += descriptorLength
                } else {
                    valid = false
                }
            }
        }
        if (valid) finishInterface(state)
        return if (valid) buildTopology(state) else null
    }

    private fun handleDescriptor(
        type: Int,
        descriptor: ByteArray,
        state: ParseState,
    ): Boolean = when (type) {
        DESCRIPTOR_INTERFACE -> handleInterface(descriptor, state)
        DESCRIPTOR_CS_INTERFACE -> {
            handleClassInterface(descriptor, state)
            true
        }

        DESCRIPTOR_ENDPOINT -> handleEndpoint(descriptor, state)
        else -> true
    }

    private fun handleInterface(descriptor: ByteArray, state: ParseState): Boolean {
        if (descriptor.size < 9) return false
        finishInterface(state)
        val current = InterfaceState(
            number = descriptor[2].toInt() and 0xff,
            alt = descriptor[3].toInt() and 0xff,
            interfaceClass = descriptor[5].toInt() and 0xff,
            subclass = descriptor[6].toInt() and 0xff,
            protocol = descriptor[7].toInt() and 0xff,
        )
        state.current = current
        if (state.controlInterface < 0 &&
            current.isControl &&
            current.protocol == UAC2_PROTOCOL
        ) {
            state.controlInterface = current.number
        }
        return true
    }

    private fun handleClassInterface(descriptor: ByteArray, state: ParseState) {
        val current = state.current ?: return
        when {
            current.isControl -> handleControlDescriptor(descriptor, state)
            current.isStreaming -> handleStreamingDescriptor(descriptor, current)
        }
    }

    private fun handleControlDescriptor(descriptor: ByteArray, state: ParseState) {
        when (descriptor.getOrNull(2)?.toInt()?.and(0xff)) {
            AC_INPUT_TERMINAL -> {
                if (descriptor.size >= 8 && little16(descriptor, 4) == TERMINAL_USB_STREAMING) {
                    state.inputClock = descriptor[7].toInt() and 0xff
                }
            }

            AC_CLOCK_SOURCE -> {
                if (descriptor.size >= 8) {
                    state.clockSources[descriptor[3].toInt() and 0xff] =
                        descriptor[5].toInt() and 0xff
                }
            }

            AC_CLOCK_SELECTOR -> {
                val pins = descriptor.getOrNull(4)?.toInt()?.and(0xff) ?: 0
                if (descriptor.size >= 5 + pins) {
                    state.clockSelectors[descriptor[3].toInt() and 0xff] =
                        (0 until pins).map {
                            descriptor[5 + it].toInt() and 0xff
                        }
                }
            }
        }
    }

    private fun handleStreamingDescriptor(descriptor: ByteArray, current: InterfaceState) {
        when (descriptor.getOrNull(2)?.toInt()?.and(0xff)) {
            AS_GENERAL -> {
                if (descriptor.size >= 11) {
                    current.formatType = descriptor[5].toInt() and 0xff
                    current.formats = little32(descriptor, 6)
                    current.channels = descriptor[10].toInt() and 0xff
                }
            }

            AS_FORMAT_TYPE -> {
                if (descriptor.size >= 6) {
                    current.formatType = descriptor[3].toInt() and 0xff
                    current.subslotSize = descriptor[4].toInt() and 0xff
                    current.bitResolution = descriptor[5].toInt() and 0xff
                }
            }
        }
    }

    private fun handleEndpoint(descriptor: ByteArray, state: ParseState): Boolean {
        if (descriptor.size < 7) return false
        val current = state.current
        if (current != null) {
            val address = descriptor[2].toInt() and 0xff
            val attributes = descriptor[3].toInt() and 0xff
            if (attributes and 0x03 == ENDPOINT_ISOCHRONOUS) {
                recordEndpoint(current, address, attributes, descriptor)
            }
        }
        return true
    }

    private fun recordEndpoint(
        current: InterfaceState,
        address: Int,
        attributes: Int,
        descriptor: ByteArray,
    ) {
        if (address and 0x80 == 0) {
            if (current.outEndpoint == 0) {
                current.outEndpoint = address
                current.maxPacketSize = little16(descriptor, 4)
                current.outInterval = descriptor[6].toInt() and 0xff
            }
        } else if (attributes and 0x30 == ENDPOINT_FEEDBACK && current.feedbackEndpoint == 0) {
            current.feedbackEndpoint = address
            current.feedbackMaxPacket = little16(descriptor, 4)
        }
    }

    private fun finishInterface(state: ParseState) {
        val current = state.current ?: return
        state.current = null
        if (!isSupportedFormat(current)) return
        state.formats += UsbPcmFormat(
            interfaceId = current.number,
            altSetting = current.alt,
            outEndpoint = current.outEndpoint,
            maxPacketSize = current.maxPacketSize,
            feedbackEndpoint = current.feedbackEndpoint,
            subslotSize = current.subslotSize,
            bitResolution = current.bitResolution,
            channels = current.channels,
        )
    }

    private fun isSupportedFormat(state: InterfaceState): Boolean =
        isSupportedStream(state) && isSupportedPcm(state) && isSupportedEndpoints(state)

    private fun isSupportedStream(state: InterfaceState): Boolean =
        state.isStreaming && state.protocol == UAC2_PROTOCOL && state.formatType == FORMAT_TYPE_I

    private fun isSupportedPcm(state: InterfaceState): Boolean =
        state.formats and FORMAT_TYPE_I_PCM != 0 && state.channels == 2 && isSupportedDepth(state)

    private fun isSupportedDepth(state: InterfaceState): Boolean =
        state.subslotSize == 4 && state.bitResolution == 32

    private fun isSupportedEndpoints(state: InterfaceState): Boolean =
        state.outEndpoint != 0 && state.outInterval == 1 && hasFeedback(state)

    private fun hasFeedback(state: InterfaceState): Boolean =
        state.feedbackEndpoint != 0 && state.feedbackMaxPacket == 4

    private fun buildTopology(state: ParseState): UsbAudioTopology? {
        val clockSource = resolveClock(state.inputClock, state.clockSources, state.clockSelectors)
            ?: state.clockSources.entries.firstOrNull { it.value and 0x02 != 0 }?.key
        val format = state.formats.maxByOrNull { it.maxPacketSize }
        return if (clockSource != null && format != null && state.controlInterface >= 0) {
            UsbAudioTopology(state.controlInterface, clockSource, format)
        } else {
            null
        }
    }

    private fun resolveClock(
        inputClock: Int,
        sources: Map<Int, Int>,
        selectors: Map<Int, List<Int>>,
    ): Int? {
        var id = inputClock
        var resolved: Int? = null
        var searching = true
        var hops = 0
        while (searching && hops < 8) {
            val controls = sources[id]
            if (controls != null) {
                resolved = if (controls and 0x02 != 0) id else null
                searching = false
            } else {
                val next = selectors[id]?.firstOrNull()
                if (next == null) {
                    searching = false
                } else {
                    id = next
                }
            }
            hops++
        }
        return resolved
    }

    /**
     * Parses a UAC2 SAM_FREQ_CONTROL RANGE response: a 16-bit subrange count
     * followed by {dMIN, dMAX, dRES} 32-bit values for each subrange.
     */
    fun parseSampleRateRanges(bytes: ByteArray, length: Int = bytes.size): List<UsbSampleRateRange> {
        if (length < 2 || length > bytes.size) return emptyList()
        val count = little16(bytes, 0)
        val available = (length - 2) / 12
        val ranges = ArrayList<UsbSampleRateRange>(minOf(count, available))
        for (index in 0 until minOf(count, available)) {
            val offset = 2 + index * 12
            val min = little32(bytes, offset)
            val max = little32(bytes, offset + 4)
            val resolution = little32(bytes, offset + 8)
            if (min > 0 && max >= min && resolution >= 0) {
                ranges += UsbSampleRateRange(min, max, resolution)
            }
        }
        return ranges
    }

    private fun little16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8)

    private fun little32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)
}
