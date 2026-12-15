package com.ikunbridge.app.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object CameraCapabilities {
    // DeviceInfo ends with Model, DeviceVersion, SerialNumber. Do not read the serial.
    fun deviceInfo(data: ByteArray): String = runCatching {
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun string(): String {
            val n = b.get().toInt() and 255
            val bytes = ByteArray(n * 2)
            b.get(bytes)
            return String(bytes, Charsets.UTF_16LE).trimEnd('\u0000')
        }
        fun codes(): List<Int> {
            val count = b.int
            require(count in 0..4096 && count <= b.remaining() / 2)
            return List(count) { b.short.toInt() and 65535 }
        }
        b.position(8)
        string()
        b.short
        val ops = codes()
        codes()
        val props = codes()
        codes()
        codes()
        string()
        val model = string()
        val version = string()
        val vendor = ops.filter { it in 0x9000..0x9fff }.joinToString(" ") { "%04X".format(it) }
        val lv = props.filter { it in 0xD1A0..0xD1BF }.joinToString(" ") { "%04X".format(it) }
        "$model · DeviceVersion $version\nPTP 厂商操作 $vendor\n属性 D1A0–D1BF $lv"
    }.getOrElse { "DeviceInfo 解析失败（${data.size} 字节）" }

    fun usb(raw: ByteArray): String {
        fun u(i: Int) = raw[i].toInt() and 255
        fun word(i: Int) = u(i) or (u(i + 1) shl 8)
        var i = 0
        var stream = false
        val classes = linkedSetOf<String>()
        val sizes = linkedSetOf<String>()
        while (i + 2 <= raw.size) {
            val n = u(i)
            if (n < 2 || i + n > raw.size) return "USB 描述符截断，无法判定"
            when (u(i+1)) {
                2 -> stream = false
                4 -> {
                    if (n < 9) return "USB 接口描述符异常"
                    classes += "%02X/%02X".format(u(i+5),u(i+6))
                    stream = u(i+5) == 14 && u(i+6) == 2
                }
                0x24 -> if (stream && n >= 9 && u(i+2) in listOf(5, 7, 17))
                    sizes += "${word(i+5)}×${word(i+7)}"
            }
            i += n
        }
        val status = when {
            classes.isEmpty() -> "未取得接口"
            "0E/02" !in classes -> "当前描述符未见 UVC 视频流接口"
            sizes.isEmpty() -> "发现 UVC，帧尺寸未知"
            else -> "UVC 声明 " + sizes.joinToString()
        }
        return "USB 类/子类 ${classes.joinToString()} · $status"
    }
}
