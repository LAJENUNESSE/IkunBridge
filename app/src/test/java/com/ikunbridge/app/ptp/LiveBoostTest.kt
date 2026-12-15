package com.ikunbridge.app.ptp

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LiveBoostTest {
    private val size = 0xd1ac
    private val compression = 0xd1bc
    private var values = mutableMapOf(size to 2, compression to 0)
    private val writes = mutableListOf<Pair<Int, Int>>()
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun desc(prop: Int) = hex(if (prop == size) "ACD10200010202020300010203"
        else "BCD10200010000020600000102030405").also { it[6] = values.getValue(prop).toByte() }

    private fun boost(refuse: Boolean = false) = LiveBoost(::desc) { prop, value ->
        writes.add(prop to value)
        if (refuse && prop == compression && value == 5) 0x200f else {
            values[prop] = value
            PtpIp.RC_OK
        }
    }
    private val camera = object : LiveViewSource {
        override suspend fun liveProperties() = ""
        override suspend fun startLiveView(): Int {
            assertEquals(mapOf(size to 3, compression to 5), values)
            return PtpIp.RC_OK
        }
        override suspend fun liveFrame(extended: Boolean) = LiveFrame(PtpIp.RC_OK, hex("ffd8ff01ffd9"))
        override suspend fun endLiveView() = PtpIp.RC_OK
    }

    @Test fun reconnectUsesSavedValuesAfterInterruptedSession() = runBlocking {
        var saved: Map<Int,Int>? = null
        fun connection() = LiveBoost(::desc, { saved }, { saved = it?.toMap(); true }) { prop, value ->
            values[prop] = value
            PtpIp.RC_OK
        }
        connection().applyMax()
        assertEquals(mapOf(size to 2, compression to 0), saved)
        val second = connection()
        second.applyMax()
        second.restore()
        assertNull(saved)
        assertEquals(mapOf(size to 2, compression to 0), values)
    }

    @Test fun compactProfilesChangeOnlyCompressionAndRestore() = runBlocking {
        for (q in listOf(2, 4)) {
            writes.clear()
            val profile = boost().withCompression(q, 2)
            profile.applyMax()
            assertTrue(profile.verify().contains("尺寸 2 · 画质 $q ✓"))
            profile.restore()
            assertEquals(listOf(compression to q, compression to 0), writes)
        }
    }

    @Test fun matchesPython() {
        assertArrayEquals(hex("0d000000020016100100000003"), LiveBoost.packet(size,3,1))
        assertArrayEquals(hex("0d000000020016100200000005"), LiveBoost.packet(compression,5,2))
        assertTrue(runCatching { LiveBoost.packet(size,4,1) }.isFailure)
        assertTrue(runCatching { LiveBoost.packet(0x5001,2,1) }.isFailure)
    }

    @Test fun cancelRestoresActualOriginals() = runBlocking {
        values[size] = 1
        values[compression] = 4
        val shown = CompletableDeferred<Unit>()
        val job = launch {
            LiveViewSession().run(camera, boost = boost(), quality = {
                if (it.contains("✓")) shown.complete(Unit)
            }) { _,_ -> true }
        }
        withTimeout(3000) { shown.await() }
        job.cancelAndJoin()
        assertEquals(listOf(size to 3, compression to 5, compression to 4, size to 1), writes)
        assertEquals(mapOf(size to 1, compression to 4),values)
    }

    @Test fun partialFailureRestoresSize() = runBlocking {
        try {
            withTimeout(3000) { LiveViewSession().run(camera, boost = boost(true)) { _,_ -> true } }
            fail()
        } catch (e: PtpException) { assertTrue(e.message!!.contains("200f")) }
        assertEquals(mapOf(size to 2, compression to 0),values)
        assertEquals(3,writes.size)
    }

    @Test fun noWriteForReadOnlyOrAlreadyMax() = runBlocking {
        val bad = LiveBoost({ desc(it).also { d -> d[4] = 0 } }) { _, _ -> error("write") }
        assertTrue(runCatching { bad.applyMax() }.exceptionOrNull() is PtpException)
        values[size] = 3
        values[compression] = 5
        val max = boost()
        max.applyMax()
        assertNull(max.restore())
        assertTrue(writes.isEmpty())
    }
}

