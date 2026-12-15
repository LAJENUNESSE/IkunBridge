package com.ikunbridge.app.ui.gallery

import org.junit.Assert.*
import org.junit.Test

class MonitorAnalysisTest {
    @Test fun histogramPrecedesOverlays() {
        val pixels = IntArray(25) { if (it % 5 > 1) -1 else 0xff000000.toInt() }
        val bins = MonitorAnalysis().process(pixels,5,5,90,242,true)!!
        assertEquals(10,bins.first())
        assertEquals(15,bins.last())
        assertEquals(0xffff3030.toInt(), pixels[11])
        assertEquals(0xff202020.toInt(), pixels[12])
        assertEquals(-1,pixels[24])
    }
    @Test fun flatAndDisabled() {
        val p = IntArray(64) { 0xff999999.toInt() }
        val source = p.clone()
        val analyzer = MonitorAnalysis()
        analyzer.process(p,8,8,45,230,false)
        assertArrayEquals(source,p)
        assertEquals(64,analyzer.process(p,8,8,0,0,true)!!.sum())
        assertArrayEquals(source,p)
    }
}
