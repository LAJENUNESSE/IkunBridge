package com.ikunbridge.app.ptp

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CameraCapabilitiesTest {
    @Test fun ptpAndVideo() {
        val ptp = byteArrayOf(9,4,0,0,3,6,1,1,0)
        assertTrue(CameraCapabilities.usb(ptp).contains("未见 UVC"))
        val uvc = byteArrayOf(9,4,1,0,0,14,2,0,0,9,36,7,1,0,-128,7,56,4)
        assertTrue(CameraCapabilities.usb(ptp + uvc).contains("1920×1080"))
        assertTrue(CameraCapabilities.usb(uvc.copyOf(12)).contains("截断"))
    }

    @Test fun noSerial() {
        val b = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
        fun text(s: String) {
            b.put((s.length+1).toByte()).put(s.toByteArray(Charsets.UTF_16LE)).putShort(0)
        }
        b.position(8)
        text("Nikon")
        b.putShort(0).putInt(1).putShort(0x9428.toShort()).putInt(0).putInt(1)
            .putShort(0xd1ac.toShort()).putInt(0).putInt(0)
        text("Nikon")
        text("Z 30")
        text("1.20")
        text("PRIVATE")
        val info = CameraCapabilities.deviceInfo(b.array())
        assertTrue(info.contains("1.20") && info.contains("9428") && info.contains("D1AC"))
        assertFalse(info.contains("PRIVATE"))
    }
}
