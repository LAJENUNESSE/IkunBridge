package com.ikunbridge.app.ptp

import kotlinx.coroutines.delay

internal suspend fun releaseToCard(send: suspend (Int, IntArray, Int) -> Int) {
    // NORMAL_RELEASE, CARD. A timeout may still mean the camera took the picture.
    val rc = send(PtpIp.OP_NikonCaptureCard, intArrayOf(-1, 0), 5000)
    if (rc != PtpIp.RC_OK) throw PtpException("快门拒绝 0x${rc.toString(16)} · 检查照片模式和存储卡")
    val start = System.nanoTime()
    do {
        delay(120)
        val ready = send(PtpIp.OP_NikonDeviceReady, intArrayOf(), 3000)
        if (ready == PtpIp.RC_OK) return
        if (ready != 0x2019) throw PtpException("拍摄状态 0x${ready.toString(16)} · 请检查相机")
    } while (System.nanoTime() - start < 35_000_000_000L)
    throw PtpException("等待写卡超时 · 请检查相机")
}
