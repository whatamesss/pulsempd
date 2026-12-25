package com.whatamesss.pulsempd.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UsbAudioDescriptorTest {
    // Configuration descriptor captured from the SMSL USB AUDIO DAC
    // (VID 0x152a, PID 0x85dd): control interface 0, streaming interface 1,
    // alt 1 = 32-bit PCM, alt 2 = 24-bit PCM, alt 3 = non-PCM.
    private val smslConfig = hex(
        "09022301040100c000080b000201002000090400000001012003092401000208360000" +
            "08240a290307000908240b2801290308112402020101002802000000000b0000060c24" +
            "0314020300022800000009040100000102200409040101020102200410240102000101" +
            "00000002000000000b0624020104200705010508030108250100000208000705811104" +
            "00040904010202010220041024010200010100000002000000000b0624020104180705" +
            "0105080301082501000002080007058111040004090401030201022004102401020001" +
            "0000008002000000000b06240201042007050105080301082501000002080007058111" +
            "0400040904020000fe01010a092107fa004000100109040300010300000e0921100100" +
            "0122150007058303400008"
    )

    @Test
    fun parsesSmslDacConfiguration() {
        val topology = UsbAudioDescriptor.parse(smslConfig)
        assertNotNull(topology)
        topology ?: return
        assertEquals(0, topology.controlInterface)
        assertEquals(0x29, topology.clockSourceId)
        val format = topology.format
        assertEquals(1, format.interfaceId)
        assertEquals(1, format.altSetting)
        assertEquals(0x01, format.outEndpoint)
        assertEquals(0x81, format.feedbackEndpoint)
        assertEquals(776, format.maxPacketSize)
        assertEquals(4, format.subslotSize)
        assertEquals(32, format.bitResolution)
        assertEquals(2, format.channels)
    }

    @Test
    fun rejectsEmptyAndTruncatedDescriptors() {
        assertNull(UsbAudioDescriptor.parse(ByteArray(0), 0))
        assertNull(UsbAudioDescriptor.parse(smslConfig, 8))
        assertNull(UsbAudioDescriptor.parse(smslConfig, 20))
    }

    @Test
    fun rejectsConfigurationWithoutPcmFormat() {
        val descriptor = smslConfig.copyOf()
        // alt 1 AS_GENERAL bmFormats[0] (offset 104) -> no PCM bit.
        descriptor[104] = 0
        assertNull(UsbAudioDescriptor.parse(descriptor))
    }

    @Test
    fun rejectsConfigurationWithoutFeedbackEndpoint() {
        val descriptor = smslConfig.copyOf()
        // First feedback endpoint address (0x81) at offset 137.
        descriptor[137] = 0
        assertNull(UsbAudioDescriptor.parse(descriptor))
    }

    @Test
    fun rejectsMonoFormat() {
        val descriptor = smslConfig.copyOf()
        // alt 1 AS_GENERAL bNrChannels (offset 108) = 1.
        descriptor[108] = 1
        assertNull(UsbAudioDescriptor.parse(descriptor))
    }

    @Test
    fun parsesClockSampleRateRanges() {
        val ranges = listOf(
            UsbSampleRateRange(44_100, 44_100, 0),
            UsbSampleRateRange(48_000, 48_000, 0),
            UsbSampleRateRange(88_200, 96_000, 300),
        )
        val bytes = ByteBuffer.allocate(2 + ranges.size * 12)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(ranges.size.toShort())
            .apply {
                for (range in ranges) {
                    putInt(range.min)
                    putInt(range.max)
                    putInt(range.resolution)
                }
            }
            .array()
        assertEquals(ranges, UsbAudioDescriptor.parseSampleRateRanges(bytes))
        assertEquals(
            ranges.take(2),
            UsbAudioDescriptor.parseSampleRateRanges(bytes, bytes.size - 4),
        )
    }

    private fun hex(text: String): ByteArray {
        require(text.length % 2 == 0)
        return ByteArray(text.length / 2) { index ->
            text.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
