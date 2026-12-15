package com.ikunbridge.app.ptp

import org.junit.Assert.*
import org.junit.Test

class ExposureTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    @Test fun signedCompensation() {
        val setting = Exposure.EV.parse(hex("1050030001000000000202000000b3fe"))
        assertEquals(listOf(-333,0),setting.choices)
        assertArrayEquals(hex("0e0000000200161001000000b3fe"),setting.packet(-333,1))
        assertTrue(runCatching { setting.packet(333,1) }.isFailure)
    }
    @Test fun rangeAndReadOnly() {
        val data = hex("0f50040001640064000164002c016400")
        assertEquals(listOf(100,200,300), Exposure.ISO.parse(data).choices)
        data[4] = 0
        assertTrue(Exposure.ISO.parse(data).choices.isEmpty())
        assertTrue(runCatching { Exposure.APERTURE.parse(data) }.isFailure)
    }
    @Test fun shutterUsesFourBytes() {
        val setting = Exposure.SHUTTER.parse(hex("0d50060001640000006400000002030064000000c8000000ffffffff"))
        assertEquals(listOf(100,200),setting.choices)
        assertArrayEquals(hex("100000000200161007000000c8000000"),setting.packet(200,7))
        assertEquals("f/2.8",Exposure.APERTURE.label(280))
    }
}
