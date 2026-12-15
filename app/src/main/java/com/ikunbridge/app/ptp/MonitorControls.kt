package com.ikunbridge.app.ptp

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.withLock

internal typealias ExposureReader = suspend (Exposure, Setting?, Int?) -> Setting

internal class MonitorControls(
    val camera: CameraClient,
    val exposureReader: () -> ExposureReader,
    val liveBoost: () -> LiveBoost,
    val focus: suspend (Pair<Int, Int>?) -> FocusPath,
    val jpegSnapshot: suspend () -> Set<Int>?,
    val captureCard: suspend () -> Unit,
    val lens: LensControl
)

internal fun CameraClient.monitorControls(): MonitorControls? {
    if (com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC) return null
    return when (this) {
        is Z30UsbClient -> MonitorControls(this, ::exposureReader, ::liveBoost, ::focus, ::jpegSnapshot, ::captureCard, lensControl())
        is Z30Client -> wifiControls()
        else -> null
    }
}

internal fun checkedExposure(
    read: suspend (Exposure) -> Setting,
    write: suspend (Setting, Int) -> Int
): ExposureReader = { prop, previous, value ->
    val current = read(prop)
    if (value == null || value == current.current) current else {
        if (previous != current || value !in current.choices)
            throw PtpException("相机状态已变化，请刷新")
        val rc = write(current, value)
        if (rc != PtpIp.RC_OK) throw PtpException("机身拒绝 0x${rc.toString(16)}")
        val checked = try {
            read(prop)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw PtpException("设置可能已生效，回读失败，请刷新核对", e)
        }
        if (checked.current != value) throw PtpException("回读为 ${prop.label(checked.current)}，请刷新")
        checked
    }
}


internal class LensControl(
    private val read: suspend (Int) -> ByteArray?,
    private val command: suspend (Int, IntArray, Int) -> Int
) {
    private val mutex = kotlinx.coroutines.sync.Mutex()
    private var ownsMode = false
    @Volatile var report = ""
        private set

    private suspend fun scalar(id: Int) = read(id)?.singleOrNull()?.toInt()
    private suspend fun block(): Int? = read(PtpIp.PROP_MOVIE_BLOCK)?.takeIf { it.size == 4 }?.let {
        java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
    }

    private suspend fun release() {
        if (!ownsMode) return
        val rc = command(PtpIp.OP_NikonApplicationMode, intArrayOf(0), 5000)
        report += " · 退出应用模式 0x%04X".format(rc)
        if (rc == PtpIp.RC_OK) ownsMode = false
    }

    private suspend fun restore() = withContext(NonCancellable) {
        try { release() } catch (_: Exception) { report += " · 未确认恢复应用模式" }
    }

    suspend fun finished() = mutex.withLock { restore() }

    suspend fun movie(start: Boolean) = mutex.withLock {
        if (start) {
            val selector = scalar(PtpIp.PROP_LV_SELECTOR)
            report = "录像 · D1A6 $selector"
            if (selector != 1) throw PtpException("请先将机身拨到视频模式")
            val mode = scalar(PtpIp.PROP_APPLICATION_MODE)
            var mask = block()
            report += " · D1F0 $mode · D0A4 ${mask?.toUInt()?.toString(16)}"
            if (mask != null && (mask and 0x4000.inv()) != 0) throw PtpException(movieBlock(mask))
            if (mode == 0 || (mode == null && mask == 0x4000)) {
                try {
                    withContext(NonCancellable) {
                        val rc = command(PtpIp.OP_NikonApplicationMode, intArrayOf(1), 5000)
                        report += " · 9435 开 0x%04X".format(rc)
                        if (rc != PtpIp.RC_OK) throw PtpException("应用控制模式被拒绝 0x%04X".format(rc))
                        ownsMode = true
                    }
                    mask = block()
                    report += " · 切换后 D0A4 ${mask?.toUInt()?.toString(16)}"
                    currentCoroutineContext().ensureActive()
                } catch (e: Exception) {
                    restore()
                    throw e
                }
            }
            if (mask != null && mask != 0) {
                restore()
                throw PtpException(movieBlock(mask))
            }
        }
        val op = if (start) PtpIp.OP_NikonStartMovie else PtpIp.OP_NikonEndMovie
        val rc = command(op, intArrayOf(), 5000)
        report += " · %04X → 0x%04X".format(op, rc)
        if ((start && rc != PtpIp.RC_OK) || (!start && rc == PtpIp.RC_OK)) restore()
        if (rc != PtpIp.RC_OK) throw PtpException("录像指令被拒绝 0x%04X · 请看诊断".format(rc))
    }

    suspend fun move(steps: Int) {
        require(steps in -5000..5000 && steps != 0)
        val rc = command(PtpIp.OP_NikonMfDrive, intArrayOf(if (steps < 0) 1 else 2, kotlin.math.abs(steps)), 3000)
        if (rc != PtpIp.RC_OK) throw PtpException("机身拒绝 0x%04X".format(rc))
    }
}

internal fun movieBlock(mask: Int): String {
    val labels = mapOf(0 to "未插卡", 1 to "存储卡错误", 2 to "卡未格式化", 3 to "存储已满",
        9 to "视频待写入", 10 to "机身正在录像", 11 to "存储卡写保护", 12 to "请退出机身放大取景",
        13 to "仍在照片取景，请切到视频后重进监看", 14 to "未进入应用控制模式", 15 to "Log 输出受限")
    val reasons = labels.filterKeys { mask and (1 shl it) != 0 }.values.joinToString("、")
    return "录像受限 0x%08X · %s".format(mask, reasons.ifBlank { "请检查机身" })
}
