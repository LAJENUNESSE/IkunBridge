package com.ikunbridge.app.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

internal object LiveProperties {
    private fun ByteArray.hex() = take(256).joinToString("") { "%02X".format(it) } +
        if (size > 256) "…" else ""

    fun describe(prop: Int, data: ByteArray): String {
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun u16() = b.short.toInt() and 65535
        return runCatching {
            require(u16() == prop)
            val type = u16()
            val access = when (b.get().toInt()) {
                0 -> "只读"
                1 -> "可写"
                else -> "权限未知"
            }
            fun value(): String = when (type) {
                1 -> b.get().toString()
                2 -> (b.get().toInt() and 255).toString()
                3 -> b.short.toString()
                4 -> u16().toString()
                5 -> b.int.toString()
                6 -> b.int.toUInt().toString()
                7 -> b.long.toString()
                8 -> b.long.toULong().toString()
                else -> error("type")
            }
            val factory = value()
            val current = value()
            val options = when (b.get().toInt()) {
                0 -> "未列出档位"
                1 -> "范围 ${value()}…${value()}，步长 ${value()}"
                2 -> {
                    val n = u16()
                    require(n <= 256)
                    "枚举 " + List(n) { value() }.joinToString()
                }
                else -> error("form")
            }
            "$access，当前 $current，默认 $factory，$options"
        }.getOrElse { "描述符未知或不完整" } + "\n原始 ${data.hex()}"
    }

    suspend fun probe(read: suspend (Int, Int) -> Pair<Int, ByteArray>): String {
        val lines = mutableListOf<String>()
        if (com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC) {
            val (rc, value) = read(PtpIp.OP_GetDevicePropValue, PtpIp.PROP_LV_SELECTOR)
            lines += "模式 0xD1A6 · 0x%04X · %s".format(rc, value.hex())
        }
        for ((prop, name) in listOf(PtpIp.PROP_LV_SIZE to "尺寸候选", PtpIp.PROP_LV_COMPRESSION to "压缩候选")) {
            var reply = read(PtpIp.OP_GetDevicePropDesc, prop)
            for (i in 1..2) {
                if (reply.first != 0x2019) break
                kotlinx.coroutines.delay(100)
                reply = read(PtpIp.OP_GetDevicePropDesc, prop)
            }
            val (rc, bytes) = reply
            val title = "%s 0x%04X · 0x%04X".format(name, prop, rc)
            lines += when (rc) {
                PtpIp.RC_OK -> "$title\n${describe(prop, bytes)}"
                0x2005, 0x200A -> {
                    val (code, raw) = read(PtpIp.OP_GetDevicePropValue, prop)
                    "$title 描述符不支持\n读值 0x%04X %s".format(code, raw.hex())
                }
                0x2019 -> "$title 相机忙，未确定"
                else -> "$title 查询失败"
            }
        }
        return lines.joinToString("\n")
    }
}

/** 在解码队列之前比较相邻 JPEG，不计 Nikon 的可变帧头。 */
// The producer owns these totals. Each interval ends at the receipt of a valid frame.
class FrameCosts {
    internal var af = 0L
    internal var capture = 0L
    internal var mf = 0L
    internal var retry = 0L
    internal var retries = 0
    internal var pacing = 0L
    internal var waitLock = 0L
    internal fun clear() {
        af = 0; capture = 0; mf = 0; retry = 0; retries = 0; pacing = 0; waitLock = 0
    }
    internal fun report(count: Int, elapsed: Long, fetch: Long): String {
        val unit = count * 1e6
        val gap = elapsed - fetch
        val other = gap - af - capture - mf - retry - pacing
        return String.format(Locale.ROOT,
            "\n取帧内 · 等命令锁 %.2f · 其余取帧 %.2f ms/帧" +
            "\n帧间 %.2f ms/帧 · AF %.2f · MF %.2f · 拍照/下载 %.2f · 重试 %.2f（共 %d 次） · 限帧 %.2f · 其他 %.2f",
            waitLock / unit, (fetch - waitLock) / unit, gap / unit, af / unit, mf / unit,
            capture / unit, retry / unit, retries, pacing / unit, other / unit)
    }
}

internal class LiveCounter(private val costs: FrameCosts? = null) {
    private var previous: ByteBuffer? = null
    private var start = 0L
    private var last = 0L
    private var total = 0
    private var duplicates = 0
    private var bytes = 0L
    private var transferNs = 0L

    fun add(data: ByteArray, range: IntRange, now: Long, fetchNs: Long? = null, lockNs: Long = 0L): String? {
        val jpeg = ByteBuffer.wrap(data, range.first, range.last - range.first + 1)
        if (total == 0) {
            costs?.clear()
            start = now
            last = now
        } else {
            bytes += jpeg.remaining()
            transferNs += fetchNs ?: 0L
            if (costs != null) costs.waitLock += lockNs
        }
        if (jpeg == previous) duplicates++
        previous = jpeg
        total++
        if (now - last < 1_000_000_000L) return null
        last = now
        val seconds = (now - start) / 1e9
        val fps = String.format(Locale.ROOT, "接收 %.1f fps · 去重 %.1f fps · 重复 %.1f%% (%d/%d)",
            (total - 1) / seconds, (total - 1 - duplicates) / seconds,
            duplicates * 100.0 / (total - 1), duplicates, total - 1)
        if (fetchNs == null) return fps
        val intervals = total - 1
        return fps + String.format(Locale.ROOT,
            "\n累计 %.1f s · 平均间隔 %.1f ms · 取帧 %.1f ms · %.1f KiB/帧 · JPEG %.2f MiB/s",
            seconds, seconds * 1000 / intervals, transferNs / 1e6 / intervals,
            bytes / 1024.0 / intervals, bytes / 1048576.0 / seconds) + costs?.report(intervals, now - start, transferNs).orEmpty()
    }
}
