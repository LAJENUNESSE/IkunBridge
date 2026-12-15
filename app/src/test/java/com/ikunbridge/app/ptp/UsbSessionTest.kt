package com.ikunbridge.app.ptp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class UsbSessionTest {
    private fun checkSequence(expected: Int, vararg codes: Int) = runBlocking {
        val calls = mutableListOf<List<Int>>()
        val rc = openUsbSession(1) { op, args ->
            calls.add(listOf(op) + args.toList())
            codes[calls.lastIndex]
        }
        assertEquals(expected, rc)
        val open = listOf(0x1002, 1)
        assertEquals(listOf(open, listOf(0x1003), open).take(codes.size), calls)
    }

    @Test fun normal() = checkSequence(0x2001, 0x2001)
    @Test fun busy() = checkSequence(0x2019, 0x2019)
    @Test fun recover() = checkSequence(0x2001, 0x201e, 0x2001, 0x2001)
    @Test fun race() = checkSequence(0x2001, 0x201e, 0x2003, 0x2001)
    @Test fun bounded() = checkSequence(0x201e, 0x201e, 0x2001, 0x201e)
    @Test(expected = PtpException::class)
    fun closeRejected() = checkSequence(0, 0x201e, 0x2019)
}
