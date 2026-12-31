package com.whatamesss.pulsempd.ui

import com.whatamesss.pulsempd.proto.PAConst
import org.junit.Assert.assertEquals
import org.junit.Test

class PulseOutputFieldTest {

    @Test
    fun formatsOutputNameWithoutDefaultPort() {
        assertEquals("hisense", PulseOutputField.format(" hisense ", 4713))
        assertEquals("hisense:5000", PulseOutputField.format("hisense", 5000))
        assertEquals("", PulseOutputField.format("", 4713))
        assertEquals("", PulseOutputField.format("", 5000))
    }

    @Test
    fun parsesOutputNameWithOptionalAlternatePort() {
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
    fun roundTripsDefaultAndAlternatePort() {
        val default = PulseOutputField.Value("hisense", PAConst.DEFAULT_PORT)
        assertEquals("hisense", PulseOutputField.format(default.outputName, default.port))
        assertEquals(default, PulseOutputField.parse("hisense"))

        val custom = PulseOutputField.Value("hisense", 4714)
        assertEquals(
            custom,
            PulseOutputField.parse(PulseOutputField.format(custom.outputName, custom.port))
        )
    }
}
