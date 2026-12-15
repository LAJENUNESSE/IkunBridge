package com.ikunbridge.app.ptp

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface LiveViewSource {
    suspend fun liveProperties(): String
    suspend fun startLiveView(): Int
    suspend fun liveFrame(extended: Boolean): LiveFrame
    suspend fun endLiveView(): Int
}

class LiveFrame(val code: Int, val data: ByteArray) {
    internal var lockNs = 0L
    // 不同机型的取景元数据长度不同。返回 JPEG 范围，解码时无需再复制一份。
    fun jpeg(): IntRange? {
        if (code != PtpIp.RC_OK) return null
        val start = (0 until data.size - 2).firstOrNull {
            data[it] == (-1).toByte() && data[it+1] == 0xd8.toByte() && data[it+2] == (-1).toByte()
        } ?: return null
        val end = (data.lastIndex downTo start + 3).firstOrNull {
            data[it-1] == (-1).toByte() && data[it] == 0xd9.toByte()
        } ?: return null
        return start..end
    }
}

class LiveViewSession(private val onStopError: (String) -> Unit = {}) {
    private val lock = Mutex()
    private val active = MutableStateFlow(false)
    val running = active.asStateFlow()

    // 每次相册请求独立持锁，监看无需等整张卡扫描完毕。
    suspend fun <T> galleryRequest(request: suspend () -> T): T = lock.withLock { request() }

    private class Packet(val frame: LiveFrame, val range: IntRange, val extended: Boolean, val elapsedMs: Int)

    suspend fun run(
        source: LiveViewSource,
        extended: Boolean = false,
        stats: (Boolean, Int) -> Unit = { _, _ -> },
        report: (suspend (String) -> Unit)? = null,
        rates: suspend (String) -> Unit = {},
        boost: LiveBoost? = null,
        quality: suspend (String) -> Unit = {},
        restored: (String) -> Unit = {},
        costs: FrameCosts? = null,
        canResumeView: () -> Boolean = { false },
        onResumeAttempt: (Int) -> Unit = {},
        onMissingFrame: (suspend () -> Unit)? = null,
        onFrameHeader: (suspend (ByteArray, Int, Boolean, Long, Long) -> Unit)? = null,
        betweenFrames: (suspend (Boolean) -> Boolean)? = null,
        display: suspend (ByteArray, IntRange) -> Boolean
    ) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                active.value = true
                var started = false
                try {
                    if (report != null && com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC && source is Z30UsbClient)
                        report(source.capabilities())
                    report?.invoke("取景前\n" + source.liveProperties())
                    if (boost != null) quality(boost.applyMax())
                    // 开始命令完成前退出页面，也必须知道是否需要发结束命令。
                    withContext(NonCancellable) {
                        val rc = source.startLiveView()
                        if (rc != PtpIp.RC_OK) throw PtpException("无法启动监看 (0x${rc.toString(16)})")
                        started = true
                    }
                    coroutineScope {
                        // 单一 PTP 生产者，解码跟不上时仅保留最新一帧。
                        val pending = Channel<Packet>(Channel.CONFLATED)
                        val useEx = java.util.concurrent.atomic.AtomicBoolean(extended)
                        launch(Dispatchers.Default) {
                            var failures = 0
                            for (packet in pending) {
                                stats(packet.extended, packet.elapsedMs)
                                if (display(packet.frame.data, packet.range)) {
                                    failures = 0
                                } else if (++failures >= 3) {
                                    if (!packet.extended) throw PtpException("无法解码实时取景画面")
                                    useEx.set(false)
                                    failures = 0
                                }
                            }
                        }
                        try {
                            var counter = LiveCounter(costs)
                            var measuredEx = extended
                            var probing = report != null || boost != null
                            var hadFrame = false
                            var resumed = false
                            var notLive = 0
                            var misses = 0
                            while (isActive) {
                                val ex = useEx.get()
                                if (!probing && betweenFrames?.invoke(ex) == true) counter = LiveCounter(costs)
                                val before = System.nanoTime()
                                val frame = source.liveFrame(ex)
                                val receivedAt = System.nanoTime()
                                val ms = ((receivedAt - before) / 1_000_000).toInt()
                                val range = frame.jpeg()
                                if (range != null) {
                                    hadFrame = true
                                    notLive = 0
                                    misses = 0
                                    if (measuredEx != ex) {
                                        counter = LiveCounter(costs)
                                        measuredEx = ex
                                    }
                                    val sample = if (probing) null else counter.add(
                                        frame.data, range, receivedAt, receivedAt - before, frame.lockNs)
                                    onFrameHeader?.invoke(frame.data, range.first, ex, before, receivedAt)
                                    pending.trySend(Packet(frame, range, ex, ms))
                                    if (probing) {
                                        if (boost != null) quality(boost.verify())
                                        report?.invoke("取景中\n" + source.liveProperties())
                                        probing = false
                                        continue
                                    }
                                    sample?.let { rates(it) }
                                    if (ms < 16) {
                                        val startDelay = System.nanoTime()
                                        delay(16L - ms)
                                        if (costs != null) costs.pacing += System.nanoTime() - startDelay
                                    }
                                } else {
                                    onMissingFrame?.invoke()
                                    notLive = if (frame.code == 0xA00B) notLive + 1 else 0
                                    if (notLive >= 5 && hadFrame && !resumed && canResumeView()) {
                                        resumed = true
                                        currentCoroutineContext().ensureActive()
                                        val rc = source.startLiveView()
                                        onResumeAttempt(rc)
                                        if (rc != PtpIp.RC_OK)
                                            throw PtpException("机身已退出取景 (0xA00B)，恢复失败 0x%04X".format(rc))
                                        misses = 0
                                        notLive = 0
                                        counter = LiveCounter(costs)
                                        delay(120)
                                        continue
                                    }
                                    val busy = frame.code == 0x2019 || notLive > 0
                                    misses++
                                    if (ex && (!busy || misses >= 10)) {
                                        useEx.set(false)
                                        misses = 0
                                        continue
                                    }
                                    if (misses >= 40 || (!busy && frame.code != PtpIp.RC_OK)) {
                                        if (notLive > 0) throw PtpException("机身已退出取景 (0xA00B)，请检查机身状态后重试")
                                        throw PtpException("未取得有效画面 (0x${frame.code.toString(16)}，${frame.data.size} 字节)")
                                    }
                                    delay(if (misses < 8) 10L else 80L)
                                    if (costs != null) {
                                        costs.retry += System.nanoTime() - before
                                        costs.retries++
                                    }
                                }
                            }
                        } finally {
                            pending.close()
                        }
                    }
                } finally {
                    try {
                        if (started) withContext(NonCancellable) {
                            try {
                                var rc = source.endLiveView()
                                for (attempt in 1..2) {
                                    if (rc != 0x2019) break
                                    delay(120)
                                    rc = source.endLiveView()
                                }
                                if (rc != PtpIp.RC_OK) onStopError("结束取景失败 (0x${rc.toString(16)})")
                            } catch (e: Exception) {
                                onStopError(e.message ?: "结束取景失败")
                            }
                        }
                    } finally {
                        try {
                            if (boost != null) withContext(NonCancellable) {
                                boost.restore()?.let(restored)
                            }
                        } finally {
                            active.value = false
                        }
                    }
                }
            }
        }
}
