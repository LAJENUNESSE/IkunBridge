package com.ikunbridge.app.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object WifiTransfer {
    fun checkTransaction(type: Int, payload: ByteArray, tid: Int) {
        val offset = if (type == PtpIp.PKT_OP_RESP) 2 else 0
        if (payload.size < offset + 4 ||
            ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt(offset) != tid)
            throw PtpException("Wi-Fi 事务不匹配，请重新连接")
    }

    fun sendValue(tid: Int, bytes: ByteArray, send: (Int, ByteArray) -> Unit) {
        require(bytes.size in setOf(1, 2, 4))
        send(PtpIp.PKT_START_DATA, ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(tid).putLong(bytes.size.toLong()).array())
        send(PtpIp.PKT_END_DATA, ByteBuffer.allocate(4 + bytes.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(tid).put(bytes).array())
    }
}
