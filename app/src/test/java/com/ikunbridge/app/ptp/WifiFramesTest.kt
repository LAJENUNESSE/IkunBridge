package com.ikunbridge.app.ptp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import org.junit.Assert.*
import org.junit.Test

class WifiFramesTest {
    private fun hex(text: String) = text.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val frame = hex("14000000 09000000 01000000 0600000000000000 " +
        "0e000000 0a000000 01000000 00ff " +
        "10000000 0c000000 01000000 d8ffffd9 " +
        "0e000000 07000000 0120 01000000")
    private val out = ByteArrayOutputStream()

    @Test fun serialReadDoesNotSendAhead() {
        val input = object : ByteArrayInputStream(frame) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                assertEquals(18, out.size())
                return super.read(b, off, minOf(2, len))
            }
        }
        val sample = FrameSample()
        val result = WifiFrames(input, out).fetch(0x9428, 1, sample)
        assertArrayEquals(hex("12000000 06000000 02000000 2894 01000000"), out.toByteArray())
        assertArrayEquals(hex("00ffd8ffffd9"), result.data)
        assertEquals(1..5, result.jpeg())
        assertEquals(0, input.available())
        assertTrue(sample.summary("test").contains("共 2 包"))
        assertEquals(6L, sample.payload)
    }

    @Test fun packetGapsExcludeFrameBoundaries() {
        val sample = FrameSample()
        repeat(2) {
            sample.packet(2048, null)
            sample.packet(1024, 2000000L)
        }
        val text = sample.packets(2)
        assertTrue(text.contains("平均 2.0 包"))
        assertTrue(text.contains("均值 2.00 · 最长 2.00 · 累计 4.0 ms"))
    }

    @Test fun originalReadsSingleHandleAndChecksSize() {
        val result = WifiFrames(frame.inputStream(), out).original(1, 0x12345678, 6) {}
        assertArrayEquals(hex("16000000 06000000 02000000 0910 01000000 78563412"), out.toByteArray())
        assertTrue(result.contains("MiB/s"))
        assertTrue(WifiFrames(frame.inputStream(), out).original(1, 55, 7) {}.contains("未计速"))
    }

    @Test fun largeObjectSpansScratchBufferAndLeavesNextResponse() {
        val size = 4 * 1024 * 1024 + 123
        val bytes = java.nio.ByteBuffer.allocate(size + 46).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(20).putInt(9).putInt(1).putLong(size.toLong())
            .putInt(12 + size).putInt(12).putInt(1).put(ByteArray(size))
            .putInt(14).putInt(7).putShort(0x2001).putInt(1).array()
        val input = (bytes + frame).inputStream()
        val percentages = mutableListOf<Int>()
        val result = WifiFrames(input, out).original(1, 22, size) { percentages.add(it) }
        assertTrue(result.contains("4.00 MiB"))
        assertTrue(result.contains("无包间样本"))
        assertTrue(percentages.last() >= 95)
        assertEquals(frame.size, input.available())
    }

    @Test fun readRefusedDoesNotPublishRate() {
        val busy = hex("0e000000 07000000 1920 02000000")
        assertTrue(WifiFrames(busy.inputStream(), out).original(2, 55, 7) {}.contains("2019"))
    }

    @Test fun wifiBandAndUnavailableFields() {
        assertTrue(wifiLink(-50,2412,72,65,72).contains("2.4 GHz"))
        assertTrue(wifiLink(-60,5180,433,150,433).contains("收 433 Mbps · 发 150 Mbps"))
        assertFalse(wifiLink(-127,-1,-1,-1,-1).contains("-1"))
    }

    @Test fun acceptsTwoSerialFramesAndDetectsDuplicate() {
        val next = frame.clone()
        for (offset in listOf(8, 28, 42, 60)) next[offset] = 2
        val sample = FrameSample()
        val wire = WifiFrames((frame + next).inputStream(), out)
        wire.fetch(0x9203, 1, sample)
        wire.fetch(0x9203, 2, sample)
        assertTrue(sample.summary("test").contains("重复 1"))
    }

    @Test fun unknownLength() {
        val unknown = frame.clone().apply { fill(-1, 12, 20) }
        assertEquals(1..5, WifiFrames(unknown.inputStream(), out).fetch(0x9203, 1).jpeg())
    }

    @Test fun rejectsMismatchedOrOversized() {
        for (offset in listOf(8, 28, 42, 60, 12, 18, 2)) {
            val bad = frame.clone().apply { this[offset] = 3 }
            assertThrows(PtpException::class.java) {
                WifiFrames(bad.inputStream(), out).fetch(0x9203, 1)
            }
        }
    }

    @Test(expected = EOFException::class) fun truncatedOriginal() {
        WifiFrames(frame.copyOf(47).inputStream(), out).original(1, 111, 6) {}
    }
}
