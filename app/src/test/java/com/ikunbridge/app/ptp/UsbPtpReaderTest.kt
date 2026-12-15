package com.ikunbridge.app.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class UsbPtpReaderTest {
    private val reader = UsbPtpReader()
    private val op = 0x1009
    private fun header(length: Int, tid: Int = 1, type: Int = 2, code: Int = op) =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(length)
            .putShort(type.toShort()).putShort(code.toShort()).putInt(tid).array()

    @Test fun largeObjectThenNextResponse() {
        val original = ByteArray(12 * 1024 * 1024 + 173) { (it * 17).toByte() }
        val stream = (header(original.size + 12) + original).inputStream()
        val next = ArrayDeque(listOf(header(12, 1, 3, 0x2001), header(12, 2, 3, 0x2005)))
        val read: (ByteArray, Int) -> Int = { buf, count ->
            if (stream.available() > 0) stream.read(buf, 0, minOf(7951, count))
            else next.removeFirst().copyInto(buf).let { 12 }
        }
        var last = 0
        var updates = 0
        val result = reader.receive(op, 1, { done, size ->
            assertEquals(original.size, size)
            assertTrue(done > last)
            last = done
            updates++
        }, read)
        assertEquals(0x2001, result.code)
        assertArrayEquals(original, result.data)
        assertEquals(original.size, last)
        assertTrue(updates > 1)
        assertEquals(0x2005, reader.receive(op, 2, read = read).code)
    }

    @Test fun exactBoundaryAndZeroPacket() {
        val packets = ArrayDeque(listOf(header(16384) + ByteArray(16372), byteArrayOf(), header(12, 1, 3, 0x2001)))
        val r = reader.receive(op, 1) { buf, _ -> packets.removeFirst().also { it.copyInto(buf) }.size }
        assertEquals(16372, r.data.size)
    }

    @Test fun truncatedObjectCannotSucceed() {
        for (failure in listOf(-1, 0)) {
            var calls = 0
            try {
                reader.receive(op, 1) { buf, _ ->
                    if (calls++ == 0) { header(800000).copyInto(buf); 12 } else failure
                }
                fail("partial payload accepted")
            } catch (_: PtpException) { assertEquals(2, calls) }
        }
    }

    @Test fun invalidHeaders() {
        for (bad in listOf(header(11), header(Int.MAX_VALUE), header(12, 5),
            header(12, code = 0x1001), header(13, type = 3))) {
            var calls = 0
            try {
                reader.receive(op, 1) { buf, _ -> calls++; bad.copyInto(buf); 12 }
                fail("bad header accepted")
            } catch (_: PtpException) { assertEquals(1, calls) }
        }
    }
}
