package com.ikunbridge.app.ui.gallery

import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorZoomTest {
    @Test fun focusPointAndBounds() {
        val zoom = MonitorZoom().change(1000,600,700f,200f,0f,0f,2f)
        assertEquals(MonitorZoom(2f,-200f,100f), zoom)
        assertEquals(MonitorZoom(2f,500f,-300f),zoom.change(1000,600,0f,0f,5000f,-5000f,1f))
        assertEquals(MonitorZoom(), zoom.change(1000,600,0f,0f,0f,0f,.4f))
        assertEquals(MonitorZoom(5f),MonitorZoom().change(1000,600,500f,300f,0f,0f,8f))
    }
}
