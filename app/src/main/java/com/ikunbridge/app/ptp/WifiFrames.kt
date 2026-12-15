package com.ikunbridge.app.ptp

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** One command socket, exclusively owned until every requested transaction is drained. */
internal class WifiFrames(input: InputStream, private val output: OutputStream) {
    private val stream = DataInputStream(input)
    private val scratch = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
    private val buf = scratch.array()

    fun fetch(op: Int, tid: Int, stats: FrameSample? = null): LiveFrame {
        require(PtpIp.isLiveFrame(op))
        val start = System.nanoTime()
        request(op, tid)
        output.flush()
        val sent = System.nanoTime()
        val first = receive(tid, sent, stats)
        val end = System.nanoTime()
        if (stats != null) {
            stats.elapsed += end - start
            stats.send += sent - start
            stats.add(first)
        }
        return first
    }

    private fun request(op: Int, tid: Int) {
        scratch.clear()
        scratch.putInt(18).putInt(PtpIp.PKT_OP_REQ).putInt(2).putShort(op.toShort()).putInt(tid)
        output.write(buf, 0, 18)
    }

    // Same phase and single handle as nikon GetObject. Discard bytes after counting.
    fun original(tid: Int, handle: Int, size: Int, progress: (Int) -> Unit): String {
        require(size in 1..MAX_ORIGINAL)
        val sample = FrameSample()
        val sink = ByteArray(64 * 1024)
        scratch.clear()
        scratch.putInt(22).putInt(PtpIp.PKT_OP_REQ).putInt(2)
            .putShort(PtpIp.OP_GetObject.toShort()).putInt(tid).putInt(handle)
        val start = System.nanoTime()
        output.write(buf, 0, 22)
        output.flush()
        val sent = System.nanoTime()
        val result = receive(tid, sent, sample, sink, progress)
        val elapsed = System.nanoTime() - start
        if (result.code != PtpIp.RC_OK) return "原图读取失败 0x%04X".format(result.code)
        if (sample.payload != size.toLong()) return "原图不完整 ${sample.payload}/$size B，未计速"
        return String.format(Locale.ROOT,
            "JPEG 原图 %.2f MiB · %.2f s · %.2f MiB/s · %.2f Mbps\n等首包头 %.1f ms · 收数据 %.1f ms · 数据阶段 %.2f MiB/s",
            size / 1048576.0, elapsed / 1e9, size * 1e9 / elapsed / 1048576, size * 8000.0 / elapsed,
            sample.waitHeader / 1e6, sample.body / 1e6, sample.bodyRate()) + sample.packets(1)
    }

    companion object { const val MAX_ORIGINAL = 32 * 1024 * 1024 }

    private fun receive(tid: Int, sent: Long, stats: FrameSample?, sink: ByteArray? = null,
                        progress: ((Int) -> Unit)? = null): LiveFrame {
        var data: ByteArray? = null
        var used = 0
        var unknown = false
        var ended = false
        var first = 0L
        var bodyEnd = 0L
        val limit = if (sink == null) 8 * 1024 * 1024 else MAX_ORIGINAL
        var announced = 0
        var percent = -1
        var previousEnd = 0L
        while (true) {
            stream.readFully(buf, 0, 8)
            val headerAt = System.nanoTime()
            if (first == 0L) first = headerAt
            val length = scratch.getInt(0)
            val type = scratch.getInt(4)
            if (length !in 12..(limit + 12)) throw PtpException("取景包长度异常 $length")
            if (type == PtpIp.PKT_OP_RESP) {
                if (length !in 14..34) throw PtpException("取景响应长度异常")
                stream.readFully(buf, 0, length - 8)
                val code = scratch.getShort(0).toInt() and 65535
                if (scratch.getInt(2) != tid) throw PtpException("取景响应事务不匹配")
                if (stats != null) {
                    stats.waitHeader += first - sent
                    if (bodyEnd != 0L) {
                        stats.body += bodyEnd - first
                        stats.tail += System.nanoTime() - bodyEnd
                    }
                }
                if (code != PtpIp.RC_OK || data == null) return LiveFrame(code, ByteArray(0))
                if (!unknown && used != announced) throw PtpException("数据长度不符")
                if (sink != null) return LiveFrame(code, ByteArray(0))
                return LiveFrame(code, if (used == data.size) data else data.copyOf(used))
            }
            stream.readFully(buf, 0, 4)
            if (scratch.getInt(0) != tid || ended) throw PtpException("取景数据事务或顺序异常")
            when (type) {
                PtpIp.PKT_START_DATA -> {
                    if (data != null || length != 20) throw PtpException("取景起始包异常")
                    stream.readFully(buf, 0, 8)
                    val total = scratch.getLong(0)
                    unknown = total == -1L || total == 0xffffffffL || total == 0L
                    if (!unknown && total !in 1L..limit.toLong()) throw PtpException("取景帧过大")
                    announced = if (unknown) 0 else total.toInt()
                    data = sink ?: ByteArray(announced)
                }
                PtpIp.PKT_DATA, PtpIp.PKT_END_DATA -> {
                    val count = length - 12
                    if (data == null || used + count > limit) throw PtpException("取景分包异常")
                    if (count > 0) stats?.packet(count, if (previousEnd == 0L) null else headerAt - previousEnd)
                    if (sink == null && used + count > data.size) {
                        if (!unknown) throw PtpException("取景数据超出声明长度")
                        data = data.copyOf(maxOf(used + count, data.size * 2).coerceAtMost(limit))
                    }
                    if (sink == null) stream.readFully(data, used, count)
                    else {
                        var remaining = count
                        while (remaining > 0) {
                            val n = minOf(remaining, sink.size)
                            stream.readFully(sink, 0, n)
                            remaining -= n
                            if (announced > 0) {
                                val value = ((used + count - remaining) * 100L / announced).toInt().coerceAtMost(99)
                                if (value / 5 != percent) {
                                    percent = value / 5
                                    progress?.invoke(value)
                                }
                            }
                        }
                    }
                    used += count
                    ended = type == PtpIp.PKT_END_DATA
                    bodyEnd = System.nanoTime()
                    if (count > 0) previousEnd = bodyEnd
                }
                else -> throw PtpException("意外取景包 $type")
            }
        }
    }
}

internal enum class WifiTrial(val title: String) { ORIGINAL("原图测速"), MODES("双模式"), TCP("TCP 对照") }

internal class FrameSample {
    var elapsed = 0L
    var send = 0L
    var waitHeader = 0L
    var body = 0L
    var tail = 0L
    private var previous: ByteBuffer? = null
    private var duplicates = 0
    private var bytes = 0L
    private var count = 0
    var failure: String? = null

    fun add(frame: LiveFrame) {
        val range = frame.jpeg()
        if (range == null) {
            failure = "无有效 JPEG (0x%04X)".format(frame.code)
            return
        }
        val jpeg = ByteBuffer.wrap(frame.data, range.first, range.last - range.first + 1)
        if (previous == jpeg) duplicates++
        previous = jpeg
        count++
        bytes += jpeg.remaining()
    }

    var payload = 0L
        private set
    private var blocks = 0
    private var smallest = Int.MAX_VALUE
    private var largest = 0
    private var gaps = 0
    private var wait = 0L
    private var longest = 0L

    fun packet(length: Int, gap: Long?) {
        payload += length
        blocks++
        smallest = minOf(smallest, length)
        largest = maxOf(largest, length)
        if (gap != null) {
            gaps++
            wait += gap
            longest = maxOf(longest, gap)
        }
    }

    fun bodyRate() = payload * 1e9 / body.coerceAtLeast(1) / 1048576

    fun packets(frames: Int): String {
        if (blocks == 0) return ""
        val delay = if (gaps == 0) "无包间样本" else String.format(Locale.ROOT,
            "包间等待均值 %.2f · 最长 %.2f · 累计 %.1f ms", wait / 1e6 / gaps, longest / 1e6, wait / 1e6)
        return String.format(Locale.ROOT, "\nPTP/IP 共 %d 包 · 平均 %.1f 包/张 · 均值 %.1f KiB · %d–%d B · %s",
            blocks, blocks.toDouble() / frames, payload / 1024.0 / blocks, smallest, largest, delay)
    }

    fun summary(label: String): String {
        failure?.let { return "$label · $it · 有效 $count 帧" }
        if (count == 0) return "$label · 未测试"
        val ms = count * 1e6
        val rate = String.format(Locale.ROOT,
            "%s · %d 帧 · %.1f fps · 重复 %d · %.1f KiB/帧 · %.1f ms/帧",
            label, count, count * 1e9 / elapsed, duplicates, bytes / 1024.0 / count, elapsed / ms)
        return rate + String.format(Locale.ROOT,
            "\n发送 %.2f · 等首包头 %.1f · 收数据 %.1f · 等响应 %.1f ms",
            send / ms, waitHeader / ms, body / ms, tail / ms) + String.format(Locale.ROOT, "\nJPEG %.2f MiB/s · 数据阶段 %.2f MiB/s",
            bytes * 1e9 / elapsed / 1048576, bodyRate()) + packets(count)
    }
}

internal fun wifiLink(rssi: Int, mhz: Int, rx: Int, tx: Int, link: Int): String {
    val band = when (mhz) {
        in 2400..2500 -> "2.4 GHz"
        in 4900..5924 -> "5 GHz"
        in 5925..7125 -> "6 GHz"
        in 57000..71000 -> "60 GHz"
        else -> "频段未知"
    }
    val signal = if (rssi in -126..-1) "$rssi dBm" else "未知"
    fun speed(v: Int) = if (v > 0) "$v Mbps" else "未知"
    val frequency = if (mhz > 0) " ($mhz MHz)" else ""
    val rates = if (rx <= 0 && tx <= 0) speed(link) else "收 ${speed(rx)} · 发 ${speed(tx)}"
    return "Wi-Fi $band$frequency · RSSI $signal\n手机协商速率 $rates"
}
