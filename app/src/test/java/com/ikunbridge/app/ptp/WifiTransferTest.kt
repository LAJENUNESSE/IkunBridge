package com.ikunbridge.app.ptp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WifiTransferTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun matchesPythonPackets() {
        val packets = mutableListOf<Pair<Int,ByteArray>>()
        WifiTransfer.sendValue(1, LiveBoost.valueBytes(0xd1ac, 3)) { type, data -> packets.add(type to data) }
        assertEquals(listOf(9,12), packets.map { it.first })
        assertArrayEquals(hex("010000000100000000000000"), packets[0].second)
        assertArrayEquals(hex("0100000003"), packets[1].second)
    }

    @Test fun wifiReportRoundTrip() = runBlocking {
        val props = mapOf(0xd1ac to hex("ACD10200010202020300010203"),
            0xd1bc to hex("BCD10200010000020600000102030405"))
        val writes = mutableListOf<Pair<Int,Int>>()
        val boost = LiveBoost({ props.getValue(it) }) { prop, value ->
            props.getValue(prop)[6] = LiveBoost.valueBytes(prop,value).single()
            writes.add(prop to value)
            0x2001
        }
        boost.applyMax()
        assertTrue(boost.verify().contains("✓"))
        boost.restore()
        assertEquals(listOf(0xd1ac to 3, 0xd1bc to 5, 0xd1bc to 0, 0xd1ac to 2), writes)
    }

    @Test fun typedValues() {
        assertArrayEquals(hex("b2fe"), Setting(Exposure.EV,0,listOf(0,-334)).valueBytes(-334))
        assertArrayEquals(hex("a0860100"), Setting(Exposure.SHUTTER,1,listOf(1,100000)).valueBytes(100000))
        assertArrayEquals(hex("9001"), Setting(Exposure.ISO,100,listOf(100,400)).valueBytes(400))
    }

    @Test fun validateTransactions() {
        WifiTransfer.checkTransaction(7,hex("012078563412"),0x12345678)
        WifiTransfer.checkTransaction(12,hex("78563412"),0x12345678)
        assertThrows(PtpException::class.java) { WifiTransfer.checkTransaction(7,hex("012001000000"),2) }
        assertThrows(PtpException::class.java) { WifiTransfer.checkTransaction(10,hex("00"),1) }
    }

    @Test fun staleExposureRejected() = runBlocking {
        val old = Setting(Exposure.ISO,100,listOf(100,200,400))
        val change = checkedExposure({ old.copy(current = 400) }) { _, _ -> error("unexpected write") }
        val error = runCatching { change(Exposure.ISO, old, 200) }.exceptionOrNull()
        assertTrue(error is PtpException)
    }
}
