package com.ikunbridge.app.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

internal enum class Exposure(val id: Int, val title: String, val type: Int) {
    ISO(0x500F, "ISO", 4), APERTURE(0x5007, "光圈", 4),
    SHUTTER(0x500D, "快门", 6), EV(0x5010, "曝光补偿", 3),
    WB(PtpIp.PROP_WB, "照片 WB", 4), MOVIE_WB(PtpIp.PROP_MOVIE_WB, "视频 WB", 4),
    KELVIN(PtpIp.PROP_WB_TEMP, "色温", 4);

    fun label(v: Int): String = when (this) {
        WB, MOVIE_WB -> when (v) {
            2 -> "自动"
            4 -> "晴天"
            5 -> "荧光灯"
            6 -> "白炽灯"
            7 -> "闪光灯"
            0x8010 -> "阴天"
            0x8011 -> "阴影"
            0x8012 -> "色温 K"
            0x8013 -> "预设"
            0x8015 -> "同照片"
            0x8016 -> "自然光"
            else -> "0x%04X".format(v)
        }
        KELVIN -> "$v K"
        ISO -> if (v in 1..65534) v.toString() else "特殊值 $v"
        APERTURE -> "f/%.2f".format(Locale.US, v / 100.0).trimEnd('0').trimEnd('.')
        SHUTTER -> when {
            v <= 0 -> "特殊值 $v"
            v < 5000 -> "约 1/${(10000.0 / v + .5).toInt()} s"
            else -> "${v / 10000.0} s"
        }
        EV -> "%+.2f EV".format(Locale.US, v / 1000.0)
    }

    fun parse(bytes: ByteArray): Setting {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun word() = b.short.toInt() and 65535
        fun number() = when (type) { 6 -> b.int; 3 -> b.short.toInt(); else -> word() }
        require(word() == id && word() == type) { "属性类型不匹配" }
        val writable = b.get().toInt() == 1
        number()
        val current = number()
        val options = when (b.get().toInt()) {
            2 -> List(word().also { require(it <= 512) }) { number() }
            1 -> {
                val low = number()
                val high = number()
                val step = number()
                if (this == KELVIN && low in 2500..10000 && high in low..10000 && step > 0)
                    (low..high step step).filter { it == current || it == low || it == high || it % 50 == 0 }
                else if (step > 0 && high >= low && (high.toLong() - low) / step < 512)
                    (low..high step step).toList() else emptyList()
            }
            else -> emptyList()
        }.distinct().sorted()
        val safe = options.filter { when (this) {
            KELVIN -> it in 2500..10000
            WB, MOVIE_WB, ISO, APERTURE -> it in 1..65534
            SHUTTER -> it in 1..300000
            EV -> it in -5000..5000
        } }
        return Setting(this, current, if (writable && current in safe && !b.hasRemaining()) safe else emptyList())
    }
}

internal data class Setting(val prop: Exposure, val current: Int, val choices: List<Int>) {
    fun valueBytes(value: Int): ByteArray {
        require(current in choices && value in choices)
        val b = ByteBuffer.allocate(if (prop.type == 6) 4 else 2).order(ByteOrder.LITTLE_ENDIAN)
        if (prop.type == 6) b.putInt(value) else b.putShort(value.toShort())
        return b.array()
    }

    fun packet(value: Int, tid: Int): ByteArray {
        val payload = valueBytes(value)
        return ByteBuffer.allocate(12 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(12 + payload.size).putShort(2).putShort(PtpIp.OP_SetDevicePropValue.toShort())
            .putInt(tid).put(payload).array()
    }
}
