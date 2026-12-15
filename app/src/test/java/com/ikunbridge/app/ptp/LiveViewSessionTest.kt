package com.ikunbridge.app.ptp

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LiveViewSessionTest {
    private val jpeg = byteArrayOf(-1, -40, -1, 12, -1, -39)
    private val ok = PtpIp.RC_OK
    private val session = LiveViewSession()

    @Test fun coalesceRelativeMoves() {
        val drag = com.ikunbridge.app.ui.gallery.FocusDrag()
        drag.add(30)
        drag.add(20)
        assertEquals(50, drag.take())
        drag.add(-10)
        assertEquals(-10, drag.take())
        assertEquals(0, drag.take())
        drag.add(100)
        drag.reset()
        assertFalse(drag.active())
    }

    @Test fun recoverOnlyOnceAfterValidPreview() = runBlocking {
        var starts = 0
        var reads = 0
        var attempts = 0
        val source = object : LiveViewSource by Fake() {
            override suspend fun startLiveView(): Int { starts++; return ok }
            override suspend fun liveFrame(extended: Boolean): LiveFrame = when (++reads) {
                1, 7 -> LiveFrame(ok, jpeg)
                14 -> throw PtpException("end")
                else -> LiveFrame(0xA00B, byteArrayOf())
            }
        }
        try {
            session.run(source, canResumeView = { true }, onResumeAttempt = { attempts++ }) { _, _ -> true }
            fail()
        } catch (e: PtpException) { assertEquals("end", e.message) }
        assertEquals(2, starts)
        assertEquals(1, attempts)
    }

    @Test fun differentHeadersAndTruncation() {
        for (n in listOf(0, 384, 1024)) {
            val data = ByteArray(n) + jpeg + ByteArray(8)
            assertEquals(n until n + jpeg.size, LiveFrame(ok, data).jpeg())
        }
        assertNull(LiveFrame(ok, jpeg.copyOf(5)).jpeg())
        assertNull(LiveFrame(0x2019, jpeg).jpeg())
    }

    private inner class Fake(val start: Int = ok) : LiveViewSource {
        var stops = 0
        var reads = 0
        var probes = 0
        override suspend fun liveProperties(): String = "probe " + (++probes)
        override suspend fun startLiveView() = start
        override suspend fun endLiveView(): Int { stops++; return ok }
        override suspend fun liveFrame(extended: Boolean) =
            if (reads++ == 0) LiveFrame(0x2019, byteArrayOf()) else LiveFrame(ok, jpeg)
    }

    @Test fun probeBothStates() = runBlocking {
        val fake = Fake()
        val lines = mutableListOf<String>()
        val complete = CompletableDeferred<Unit>()
        val job = launch {
            session.run(fake, report = {
                lines += it
                if (lines.size == 2) complete.complete(Unit)
            }) { _, _ -> true }
        }
        withTimeout(3000) { complete.await() }
        job.cancelAndJoin()
        assertEquals(listOf("取景前\nprobe 1", "取景中\nprobe 2"), lines)
        assertEquals(1, fake.stops)
    }

    @Test fun busyThenCancel() = runBlocking {
        val fake = Fake()
        val shown = CompletableDeferred<Unit>()
        val job = launch {
            session.run(fake) { _, _ -> shown.complete(Unit); true }
        }
        withTimeout(3000) { shown.await() }
        val gallery = async(start = CoroutineStart.UNDISPATCHED) {
            session.galleryRequest { fake.stops }
        }
        assertFalse(gallery.isCompleted)
        job.cancelAndJoin()
        assertEquals(1, withTimeout(1000) { gallery.await() })
        assertEquals(0, fake.probes)
        assertEquals(1, fake.stops)
        assertFalse(session.running.value)
    }

    @Test fun unsupportedExtensionFallsBackAndCaptureContinuesDuringDecode() = runBlocking {
        val standard = Fake()
        val next = CompletableDeferred<Unit>()
        val first = CompletableDeferred<Unit>()
        var probes = 0
        val source = object : LiveViewSource by standard {
            override suspend fun liveFrame(extended: Boolean): LiveFrame {
                if (extended) {
                    probes++
                    return LiveFrame(0x2005, byteArrayOf())
                }
                if (first.isCompleted) next.complete(Unit)
                return standard.liveFrame(false)
            }
        }
        val job = launch {
            session.run(source, extended = true) { _, _ ->
                first.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(3000) { next.await() }
        job.cancelAndJoin()
        assertEquals(1, probes)
        assertEquals(1, standard.stops)
    }

    @Test fun refusedStartNeverStopsAnotherSession() = runBlocking {
        val fake = Fake(0x2005)
        try {
            session.run(fake) { _, _ -> true }
            fail()
        } catch (e: PtpException) { assertTrue(e.message!!.contains("2005")) }
        assertEquals(0, fake.stops)
        assertFalse(session.running.value)
    }
}
