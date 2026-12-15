package com.ikunbridge.app.ptp

// Called only after claiming the USB interface. Never adopt an unknown session.
internal suspend fun openUsbSession(sessionId: Int, send: suspend (Int, IntArray) -> Int): Int {
    val first = send(PtpIp.OP_OpenSession, intArrayOf(sessionId))
    if (first != PtpIp.RC_SESSION_ALREADY_OPEN) return first
    val closed = send(PtpIp.OP_CloseSession, intArrayOf())
    if (closed != PtpIp.RC_OK && closed != PtpIp.RC_SESSION_NOT_OPEN)
        throw PtpException("旧会话关闭失败 0x${closed.toString(16)}")
    return send(PtpIp.OP_OpenSession, intArrayOf(sessionId))
}
