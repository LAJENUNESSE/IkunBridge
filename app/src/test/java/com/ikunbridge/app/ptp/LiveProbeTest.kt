package com.ikunbridge.app.ptp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LiveProbeTest {
    @Test fun enumAndRange() {
        val enum = byteArrayOf(0xac.toByte(),0xd1.toByte(),2,0,1,2,2,2,3,0,1,2,3)
        val text = LiveProperties.describe(0xd1ac, enum)
        assertTrue(text.contains("可写，当前 2，默认 2，枚举 1, 2, 3"))
        val range = byteArrayOf(0xbc.toByte(),0xd1.toByte(),4,0,0,1,0,3,0,1,1,0,5,0,2,0)
        assertTrue(LiveProperties.describe(0xd1bc,range).contains("只读，当前 3，默认 1，范围 1…5，步长 2"))
        assertTrue(LiveProperties.describe(0xd1ac,enum.copyOf(11)).contains("不完整"))
        assertTrue(LiveProperties.describe(0xd1bc,enum).contains("不完整"))
    }

    @Test fun onlyReadsAndHandlesUnsupported() = runBlocking {
        val calls = mutableListOf<Pair<Int,Int>>()
        val report = LiveProperties.probe { op, prop ->
            calls += op to prop
            if (op == 0x1014) 0x200a to byteArrayOf() else 0x2001 to byteArrayOf(2)
        }
        assertTrue(report.contains("读值 0x2001 02"))
        val prefix = if (com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC) listOf(0x1015 to 0xd1a6) else emptyList()
        assertEquals(prefix + listOf(0x1014 to 0xd1ac,0x1015 to 0xd1ac,0x1014 to 0xd1bc,0x1015 to 0xd1bc), calls)
    }

    @Test fun ignoreHeadersAndCountOnlyAdjacentFrames() {
        val counter = LiveCounter()
        counter.add(byteArrayOf(1,9,8),1..2,0)
        counter.add(byteArrayOf(2,3,9,8),2..3,250000000)
        counter.add(byteArrayOf(9,7),0..1,500000000)
        counter.add(byteArrayOf(9,8),0..1,750000000)
        val report = counter.add(byteArrayOf(9,8),0..1,1000000000)
        assertEquals("接收 4.0 fps · 去重 2.0 fps · 重复 50.0% (2/4)",report)
    }
}

