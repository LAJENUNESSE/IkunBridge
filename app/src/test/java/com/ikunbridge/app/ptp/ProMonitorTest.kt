package com.ikunbridge.app.ptp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ProMonitorTest {
    @Test fun movieModeAndStop() = runBlocking {
        var mode = 0
        val commands = mutableListOf<Int>()
        val lens = LensControl({ byteArrayOf(mode.toByte()) }) { op, args, timeout ->
            assertEquals(0, args.size)
            assertEquals(5000, timeout)
            commands.add(op)
            0x2001
        }
        assertTrue(runCatching { lens.movie(true) }.isFailure)
        mode = 1
        lens.movie(true)
        mode = 0
        lens.movie(false)
        assertEquals(listOf(0x920a, 0x920b), commands)
    }

    @Test fun appModeOwnedAndRestoredOnce() = runBlocking {
        val commands = mutableListOf<Pair<Int,List<Int>>>()
        val lens = LensControl({ id -> when(id) {
            0xd1a6 -> byteArrayOf(1)
            0xd1f0 -> byteArrayOf(0)
            else -> if (commands.isEmpty()) byteArrayOf(0,64,0,0) else ByteArray(4)
        } }) { op, args, _ -> commands.add(op to args.toList()); 0x2001 }
        lens.movie(true)
        lens.movie(false)
        lens.finished()
        assertEquals(listOf(0x9435 to listOf(1), 0x920a to emptyList(), 0x920b to emptyList(),
            0x9435 to listOf(0)), commands)
    }

    @Test fun cardBlockAndFailedMovie() = runBlocking {
        var flags = 8
        val log = mutableListOf<Int>()
        val lens = LensControl({ id -> when(id) {
            0xd1a6 -> byteArrayOf(1)
            0xd1f0 -> byteArrayOf(0)
            else -> byteArrayOf(flags.toByte(),0,0,0)
        } }) { op, _, _ -> log.add(op); if (op == 0x920a) 0xa004 else 0x2001 }
        assertTrue(runCatching { lens.movie(true) }.exceptionOrNull()!!.message!!.contains("已满"))
        assertTrue(log.isEmpty())
        flags = 0
        assertTrue(runCatching { lens.movie(true) }.isFailure)
        assertEquals(listOf(0x9435, 0x920a, 0x9435), log)
    }

    @Test fun interruptedPreparationRestoresOnlyOurMode() = runBlocking {
        val modes = mutableListOf<Int>()
        val lens = LensControl({ id -> when(id) {
            0xd1a6 -> byteArrayOf(1)
            0xd1f0 -> byteArrayOf(0)
            else -> if (modes.isEmpty()) ByteArray(4) else error("read failed")
        } }) { op, args, _ -> assertEquals(0x9435, op); modes.add(args.single()); 0x2001 }
        assertTrue(runCatching { lens.movie(true) }.isFailure)
        assertEquals(listOf(1, 0), modes)
    }

    @Test fun manualSteps() = runBlocking {
        val commands = mutableListOf<List<Int>>()
        val lens = LensControl({ null }) { op, args, timeout ->
            assertEquals(0x9204, op)
            assertEquals(3000, timeout)
            commands.add(args.toList())
            0x2001
        }
        for (bad in listOf(0, -5001, 5001, Int.MIN_VALUE)) assertTrue(runCatching { lens.move(bad) }.isFailure)
        lens.move(-5000)
        lens.move(1)
        assertEquals(listOf(listOf(1,5000), listOf(2,1)), commands)
    }

    @Test fun rejectionNotRetried() = runBlocking {
        var n = 0
        val lens = LensControl({ byteArrayOf(1) }) { _, _, _ -> n++; 0x2019 }
        assertTrue(runCatching { lens.movie(true) }.isFailure)
        assertEquals(1, n)
    }

    @Test fun wbDescriptor() {
        for (wb in listOf(Exposure.WB, Exposure.MOVIE_WB)) {
            val data = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(wb.id.toShort()).putShort(4).put(1).putShort(2).putShort(2)
                .put(2).putShort(2).putShort(2).putShort(0x8012.toShort()).array()
            val s = wb.parse(data)
            assertArrayEquals(byteArrayOf(0x12, -128), s.valueBytes(0x8012))
            assertTrue(runCatching { s.valueBytes(4) }.isFailure)
            data[4] = 0
            assertTrue(wb.parse(data).choices.isEmpty())
        }
    }

    @Test fun kelvinRangeRetainsCurrent() {
        val bytes = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0xd01e.toShort()).putShort(4).put(1).putShort(5000).putShort(5123)
            .put(1).putShort(2500).putShort(10000).putShort(1).array()
        val setting = Exposure.KELVIN.parse(bytes)
        assertTrue(5123 in setting.choices)
        assertArrayEquals(byteArrayOf(0xe0.toByte(), 0x15), setting.valueBytes(5600))
    }
}
