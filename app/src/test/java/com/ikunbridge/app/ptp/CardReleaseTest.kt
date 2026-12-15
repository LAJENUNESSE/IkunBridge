package com.ikunbridge.app.ptp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CardReleaseTest {
    @Test fun cardOnlyAndPollBusy() = runBlocking {
        val calls = mutableListOf<List<Int>>()
        releaseToCard { op, args, _ ->
            calls.add(listOf(op) + args.toList())
            if (calls.size == 2) 0x2019 else 0x2001
        }
        assertEquals(listOf(listOf(0x9207,-1,0), listOf(0x90c8), listOf(0x90c8)), calls)
    }

    @Test fun rejectedShutterIsNotRetried() = runBlocking {
        var calls = 0
        val error = runCatching { releaseToCard { _, _, _ -> calls++; 0x2019 } }.exceptionOrNull()
        assertTrue(error is PtpException)
        assertEquals(1, calls)
    }

    @Test fun failedStatusNeverReshoots() = runBlocking {
        val calls = mutableListOf<Int>()
        val error = runCatching {
            releaseToCard { op, _, _ ->
                calls.add(op)
                if (calls.size == 1) 0x2001 else 0x2002
            }
        }.exceptionOrNull()
        assertTrue(error is PtpException)
        assertEquals(listOf(0x9207,0x90c8), calls)
    }
}
