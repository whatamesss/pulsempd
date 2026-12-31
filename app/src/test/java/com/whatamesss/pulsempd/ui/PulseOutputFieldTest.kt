package com.whatamesss.pulsempd.ui

import com.whatamesss.pulsempd.proto.PAConst
import org.junit.Assert.assertEquals
import org.junit.Test

class PulseOutputFieldTest {

    @Test
    fun formatsOutputNameAndPort() {
        assertEquals("hisense:4713", PulseOutputField.format(" hisense ", 4713))
        assertEquals("hisense:5000", PulseOutputField.format("hisense", 5000))
        assertEquals(":4713", PulseOutputField.format("", 4713))
    }

    @Test
    fun parsesCombinedFieldWithOptionalPort() {
        assertEquals(
            PulseOutputField.Value("hisense", 5000),
            PulseOutputField.parse(" hisense:5000 ")
        )
        assertEquals(
            PulseOutputField.Value("hisense", PAConst.DEFAULT_PORT),
            PulseOutputField.parse("hisense")
        )
        assertEquals(
            PulseOutputField.Value("", 5001),
            PulseOutputField.parse(":5001")
        )
        assertEquals(
            PulseOutputField.Value("", PAConst.DEFAULT_PORT),
            PulseOutputField.parse("  ")
        )
    }

    @Test
    fun invalidPortFallsBackToDefault() {
        assertEquals(
            PulseOutputField.Value("hisense", PAConst.DEFAULT_PORT),
            PulseOutputField.parse("hisense:not-a-port")
        )
        assertEquals(
            PulseOutputField.Value("hisense", PAConst.DEFAULT_PORT),
            PulseOutputField.parse("hisense:70000")
        )
        assertEquals(
            PulseOutputField.Value("hisense", PAConst.DEFAULT_PORT),
            PulseOutputField.parse("hisense:")
        )
    }

    @Test
    fun roundTrips() {
        val value = PulseOutputField.Value("hisense", 4714)
        assertEquals(
            value,
            PulseOutputField.parse(PulseOutputField.format(value.outputName, value.port))
        )
    }
}
