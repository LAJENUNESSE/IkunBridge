package com.ikunbridge.app.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 按 z30_usb.py 的 DATA (可选) + RESP 顺序接收。一次只允许一个在途事务。 */
internal class UsbPtpReader {
    private val buffer = ByteArray(16 * 1024)

    data class Result(val code: Int, val params: List<Int>, val data: ByteArray)

    fun receive(
        op: Int,
        tid: Int,
        progress: ((Int, Int) -> Unit)? = null,
        read: (ByteArray, Int) -> Int
    ): Result {
        var data: ByteArray? = null
        while (true) {
            var first = read(buffer, buffer.size)
            // 容器长度恰为端点包长整数倍时，允许一个结束用零长包。
            if (first == 0) first = read(buffer, buffer.size)
            if (first !in 12..buffer.size) throw PtpException("USB 响应头读取失败 ($first)，请重新连接")
            val header = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
            val length = header.int
            val type = header.short.toInt() and 0xffff
            val code = header.short.toInt() and 0xffff
            if (header.int != tid) throw PtpException("USB 事务编号不匹配，请重新连接")
            if (length < first) throw PtpException("USB 容器长度无效 ($length)")
            when (type) {
                2 -> if (data != null || code != op) throw PtpException("USB 数据与请求不匹配")
                3 -> if (length > 32 || (length - 12) % 4 != 0) throw PtpException("USB 响应长度异常")
                else -> throw PtpException("USB 容器类型异常 ($type)")
            }
            val size = length - 12
            // 仅用于内存中的照片和元数据，避免损坏的长度字段触发超大分配。
            if (size > 128 * 1024 * 1024) throw PtpException("USB 单个对象超过 128 MiB")
            val payload = ByteArray(size)
            buffer.copyInto(payload, 0, 12, first)
            var done = first - 12
            var reported = 0
            while (done < size) {
                val wanted = minOf(buffer.size, size - done)
                val n = read(buffer, wanted)
                if (n !in 1..wanted) throw PtpException("USB 接收中断 ($done/$size 字节)，请重新连接")
                buffer.copyInto(payload, done, 0, n)
                done += n
                if (type == 2 && done - reported >= 256 * 1024 && done < size) {
                    progress?.invoke(done, size)
                    reported = done
                }
            }
            if (type == 3) {
                val params = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                return Result(code, List(size / 4) { params.int }, data ?: ByteArray(0))
            }
            data = payload
            progress?.invoke(size, size)
        }
    }
}
