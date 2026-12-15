package com.ikunbridge.app.ptp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FocusCommandTest {
    private val move = listOf(0x9205, 120, 300)
    private val drive = listOf(0x90c1)
    private val ready = listOf(0x90c8)
    private val calls = mutableListOf<List<Int>>()
    private fun run(vararg rc: Int, original: Boolean = false) = runBlocking {
        runFocus(if (original) null else 120 to 300) { op, args ->
            calls.add(listOf(op) + args.toList())
            rc[calls.lastIndex]
        }
    }

    @Test fun normal() {
        assertEquals(FocusPath.DIRECT, run(0x2001, 0x2001))
        assertEquals(listOf(move, drive), calls)
    }
    @Test fun recovered() {
        assertEquals(FocusPath.RETRIED, run(0xa004,0x2001,0x2019,0x2001,0x2001,0x2001))
        assertEquals(listOf(move, drive, ready, ready, move, drive), calls)
    }
    @Test fun restricted() {
        assertEquals(FocusPath.ORIGINAL_ONLY, run(0xa004,0x2001,0x2001,0xa004))
        assertEquals(listOf(move,drive,ready,move), calls)
    }
    @Test fun unavailable() {
        assertThrows(PtpException::class.java) { run(0xa004,0xa004) }
        assertEquals(listOf(move,drive), calls)
    }
    @Test fun otherError() {
        assertThrows(PtpException::class.java) { run(0x2019) }
        assertEquals(listOf(move), calls)
    }
    @Test fun originalOnlyButton() {
        assertThrows(PtpException::class.java) { run(0xa004, original = true) }
        assertEquals(listOf(drive), calls)
    }
}
