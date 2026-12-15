package com.ikunbridge.app.ptp

import kotlinx.coroutines.delay

internal enum class FocusPath { DIRECT, RETRIED, ORIGINAL_ONLY }

internal suspend fun runFocus(point: Pair<Int, Int>?, send: suspend (Int, IntArray) -> Int): FocusPath {
    suspend fun drive() = send(PtpIp.OP_NikonAfDrive, intArrayOf())
    fun fail(stage: String, code: Int): Nothing {
        val hint = if (code == PtpIp.RC_NIKON_INVALID_STATUS) "机身状态受限，请展开屏幕再试" else "请检查机身状态"
        throw PtpException("$stage 0x${code.toString(16)} · $hint")
    }
    var path = FocusPath.DIRECT
    if (point != null) {
        suspend fun move() = send(PtpIp.OP_NikonChangeAfArea, intArrayOf(point.first, point.second))
        var rc = move()
        if (rc == PtpIp.RC_NIKON_INVALID_STATUS) {
            val original = drive()
            if (original != PtpIp.RC_OK) fail("移动 0xa004，原位 AF", original)
            var ready = 0x2019
            for (attempt in 1..10) {
                delay(100)
                ready = send(PtpIp.OP_NikonDeviceReady, intArrayOf())
                if (ready != 0x2019) break
            }
            if (ready != PtpIp.RC_OK) fail("点位未移动，等待机身", ready)
            rc = move()
            if (rc == PtpIp.RC_NIKON_INVALID_STATUS) return FocusPath.ORIGINAL_ONLY
            path = FocusPath.RETRIED
        }
        if (rc != PtpIp.RC_OK) fail("移动失败", rc)
    }
    val rc = drive()
    if (rc != PtpIp.RC_OK) fail("对焦失败", rc)
    return path
}
