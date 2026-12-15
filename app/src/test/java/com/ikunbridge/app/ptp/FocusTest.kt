package com.ikunbridge.app.ptp

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.ikunbridge.app.ui.gallery.*
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class FocusTest {
    private fun header(ex: Boolean): FocusHeader {
        val b = ByteBuffer.allocate(64)
        b.position(if (ex) 16 else 12)
        listOf(6000,4000,3000,2000,2500,1800).forEach { b.putShort(it.toShort()) }
        b.put(if (ex) 41 else 38, 1.toByte())
        b.put(if (ex) 42 else 48, 2.toByte())
        return requireNotNull(FocusHeader.parse(b.array(), 64, ex))
    }
    @Test fun formats() {
        assertEquals(header(false), header(true))
        assertTrue(header(true).driving)
        assertEquals(2, header(false).state)
    }
    @Test fun crop() {
        assertEquals(2500 to 1800, header(true).point(.5f,.5f))
        assertEquals(1000 to 800, header(false).point(0f,0f))
    }
    @Test fun panZoom() {
        val p = MonitorZoom(2f, 100f, -50f).imagePoint(Offset(600f,150f), IntSize(1000,400))
        assertEquals(Offset(.5f,.5f), p)
    }
    @Test fun badHeader() {
        assertNull(FocusHeader.parse(ByteArray(100), 100, false))
        assertNull(FocusHeader.parse(ByteArray(30), 100, true))
    }
    @Test fun staleLock() {
        val h = header(true).copy(driving = false)
        val evidence = FocusEvidence(2)
        repeat(10) { assertEquals(0,evidence.observe(h, it.toLong())) }
        assertEquals(0,evidence.observe(header(true), 10))
        assertEquals(0,evidence.observe(h, 11))
        assertEquals(0,evidence.observe(h, 11))
        assertEquals(2,evidence.observe(h, 12))
    }
}
