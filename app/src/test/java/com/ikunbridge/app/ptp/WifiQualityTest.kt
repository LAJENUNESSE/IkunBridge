package com.ikunbridge.app.ptp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WifiQualityTest {
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun compareAllLevelsAndRestore() = runBlocking {
        val props = mapOf(0xd1ac to hex("ACD10200010202020300010203"),
            0xd1bc to hex("BCD10200010000020600000102030405"))
        for (level in 0..5) {
            val boost = LiveBoost({ props.getValue(it) }) { id, value ->
                props.getValue(id)[6] = value.toByte()
                0x2001
            }.withCompression(level)
            boost.applyMax()
            assertEquals("取景中 尺寸 3 · 画质 $level ✓", boost.verify())
            boost.restore()
            assertEquals(2, props.getValue(0xd1ac)[6].toInt())
            assertEquals(0, props.getValue(0xd1bc)[6].toInt())
        }
    }

    @Test fun unsupportedLevelNeverWrites() = runBlocking {
        val boost = LiveBoost({ id ->
            if (id == 0xd1ac) hex("ACD10200010202020300010203")
            else hex("BCD102000100000202000005")
        }) { _, _ -> fail("unexpected write"); 0 }.withCompression(2)
        assertTrue(runCatching { boost.applyMax() }.exceptionOrNull() is PtpException)
    }

    @Test fun gapAccountingExcludesWarmupAndLockIsPartOfFetch() {
        val costs = FrameCosts()
        costs.capture = 900_000_000
        val counter = LiveCounter(costs)
        val frame = ByteArray(16)
        counter.add(frame, frame.indices, 0, 100_000_000, 50_000_000)
        costs.capture += 200_000_000
        costs.af += 50_000_000
        costs.mf += 25_000_000
        costs.retry += 100_000_000
        costs.retries++
        costs.pacing += 10_000_000
        val report = counter.add(frame, frame.indices, 1_000_000_000, 600_000_000, 75_000_000)!!
        assertTrue(report.contains("等命令锁 75.00 · 其余取帧 525.00"))
        assertTrue(report.contains("帧间 400.00"))
        assertTrue(report.contains("拍照/下载 200.00"))
        assertTrue(report.contains("其他 15.00"))
    }

    @Test fun sameWindowForRatesAndBytes() {
        val counter = LiveCounter()
        counter.add(ByteArray(10), 0..9, 0L, 500000000)
        val frame = ByteArray(1028)
        var report: String? = null
        for (i in 1..5) report = counter.add(frame, 4..1027, i * 200000000L, 127000000)
        assertTrue(report!!.contains("接收 5.0 fps"))
        assertTrue(report.contains("平均间隔 200.0 ms · 取帧 127.0 ms · 1.0 KiB/帧"))
    }
}
