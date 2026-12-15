package com.ikunbridge.app.ptp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log

/**
 * 尼康 Z30 PTP/IP 客户端 — Kotlin 移植版（对应 z30_ptp.py）
 *
 * 用法：
 *   val client = Z30Client()
 *   client.connect()
 *   val handles = client.getHandles(fmt = PtpIp.FMT_JPEG)
 *   val thumb = client.getThumb(handles[0])
 *   client.events.collect { event -> ... }
 *   client.disconnect()
 */
class Z30Client(
    private val context: Context,
    private val host: String = "192.168.1.1",
    private val port: Int = 15740,
    private val deviceName: String = "IkunBridge",
    private val guid: UUID = UUID.fromString("00112233-4455-6677-8899-AABBCCDDEEFF")
) : CameraClient {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val cmdMutex = Mutex()
    private val sendEventMutex = Mutex()

    @Volatile private var cmdSocket: Socket? = null
    private var evtSocket: Socket? = null
    private var sessionId: Int = 0
    private var transactionId: Int = 0
    @Volatile private var alive = false
    private var probeJob: Job? = null
    private var eventJob: Job? = null
    private var batteryJob: Job? = null

    private val _events = MutableSharedFlow<PtpEvent>(extraBufferCapacity = 128)
    override val events: SharedFlow<PtpEvent> = _events.asSharedFlow()

    private val _state = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val state: StateFlow<ConnectionState> = _state.asStateFlow()

    /** 电量百分比 (0-100)；null 表示未连接或尚未查询 */
    private val _batteryLevel = MutableStateFlow<Int?>(null)
    override val batteryLevel: StateFlow<Int?> = _batteryLevel.asStateFlow()

    /** 内存日志缓冲，UI 可订阅实时显示 */
    private val _logLines = MutableSharedFlow<String>(replay = 200, extraBufferCapacity = 100)
    override val logLines: SharedFlow<String> = _logLines.asSharedFlow()

    private fun log(msg: String) {
        Log.d(TAG, msg)
        _logLines.tryEmit(msg)
    }

    companion object {
        private const val TAG = "Z30Client"
        private val FIRST_CAPTURE_DATE_LOGGED = AtomicBoolean(false)
    }

    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /**
     * 找到 Wi-Fi 类型的 Network 并绑定 socket，
     * 解决 Android “智能网络切换” 把流量走移动数据的问题。
     */
    @Volatile private var commandNetwork: Network? = null

    internal fun wifiStatus(): String = runCatching {
        val network = commandNetwork ?: return "Wi-Fi 未明确绑定，无法确认链路"
        val info = cm.getNetworkCapabilities(network)?.transportInfo as? android.net.wifi.WifiInfo
            ?: return "系统未提供 Wi-Fi 链路信息"
        wifiLink(info.rssi, info.frequency, info.rxLinkSpeedMbps, info.txLinkSpeedMbps, info.linkSpeed)
    }.getOrDefault("Wi-Fi 链路信息不可用")

    private fun bindSocketToWifi(socket: Socket): Network? {
        val wifiNetwork = findWifiNetwork()
        if (wifiNetwork != null) {
            wifiNetwork.bindSocket(socket)
            log("✓ socket 已绑定到 Wi-Fi 网络")
        } else {
            log("⚠ 未找到 Wi-Fi 网络，将使用默认路由")
        }
        return wifiNetwork
    }

    private fun findWifiNetwork(): Network? {
        val active = cm.activeNetwork
        if (active != null) {
            val caps = cm.getNetworkCapabilities(active)
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return active
            }
        }
        // activeNetwork 不是 Wi-Fi 时，遍历所有网络
        @Suppress("DEPRECATION")
        for (net in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return net
            }
        }
        return null
    }

    override var cameraName: String = ""
        private set

    // ───────────────────────────────────────── 连接生命周期

    override suspend fun connect(): Boolean = withContext(Dispatchers.IO) {
        _state.value = ConnectionState.CONNECTING
        log("========== 开始连接 ==========")
        log("目标: $host:$port  设备名: $deviceName")

        // 诊断：检查 Wi-Fi 网络状态
        val wifiNet = findWifiNetwork()
        if (wifiNet != null) {
            val lp = cm.getLinkProperties(wifiNet)
            val addrs = lp?.linkAddresses?.joinToString { it.address.hostAddress ?: "?" } ?: "无"
            val gw = lp?.routes?.firstOrNull { it.isDefaultRoute }?.gateway?.hostAddress ?: "无"
            log("Wi-Fi 本机IP: $addrs  网关: $gw")
        } else {
            log("⚠ 未检测到 Wi-Fi 网络!")
        }

        try {
            // 1. 命令通道 socket
            log("[1/4] 连接命令通道 socket → $host:$port ...")
            val cs = Socket()
            commandNetwork = bindSocketToWifi(cs)
            cs.connect(InetSocketAddress(host, port), 5000)
            cs.soTimeout = 30000
            cs.tcpNoDelay = true
            cmdSocket = cs
            log("[1/4] ✓ 命令通道已连接 (本地=${cs.localAddress.hostAddress}:${cs.localPort})")

            // 2. INIT_CMD_REQ：GUID(BE) + UTF-16LE name + version
            log("[2/4] 发送 INIT_CMD_REQ ...")
            val nameBytes = (deviceName + "\u0000").toByteArray(Charsets.UTF_16LE)
            val initPayload = ByteBuffer.allocate(16 + nameBytes.size + 4).apply {
                order(ByteOrder.BIG_ENDIAN)
                putLong(guid.mostSignificantBits)
                putLong(guid.leastSignificantBits)
                order(ByteOrder.LITTLE_ENDIAN)
                put(nameBytes)
                putInt(65536)
            }.array()
            sendPacket(cs, PtpIp.PKT_INIT_CMD_REQ, initPayload)
            log("[2/4] INIT_CMD_REQ 已发送 (${initPayload.size} bytes payload)")

            log("[2/4] 等待 INIT_CMD_ACK ...")
            val (ackType, ackPayload) = recvPacket(cs)
            log("[2/4] 收到响应: type=0x${ackType.toString(16)}, payload=${ackPayload.size} bytes")
            if (ackType != PtpIp.PKT_INIT_CMD_ACK) {
                throw PtpException("init_cmd_ack failed, type=0x${ackType.toString(16)}")
            }
            sessionId = leInt(ackPayload, 0)
            cameraName = decodeUtf16LeNullTerminated(ackPayload, 20)
            log("[2/4] ✓ INIT_CMD_ACK: sessionId=$sessionId, cameraName=$cameraName")

            // 3. 事件通道 socket
            log("[3/4] 连接事件通道 socket → $host:$port ...")
            val es = Socket()
            bindSocketToWifi(es)
            es.connect(InetSocketAddress(host, port), 5000)
            es.soTimeout = 30000
            evtSocket = es
            log("[3/4] ✓ 事件通道已连接 (本地=${es.localAddress.hostAddress}:${es.localPort})")

            val evtPayload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(sessionId).array()
            sendPacket(es, PtpIp.PKT_INIT_EVT_REQ, evtPayload)
            log("[3/4] INIT_EVT_REQ 已发送")
            val (evtAckType, _) = recvPacket(es)
            log("[3/4] ✓ 事件通道握手完成: type=0x${evtAckType.toString(16)}")

            // 4. OpenSession
            log("[4/4] 发送 OpenSession ...")
            val r = cmd(PtpIp.OP_OpenSession, intArrayOf(1))
            log("[4/4] OpenSession 响应: code=0x${r.code.toString(16)}")
            if (r.code != PtpIp.RC_OK) {
                throw PtpException("OpenSession failed: 0x${r.code.toString(16)}")
            }

            lastProbe = 0L
            lastReply = 0L
            probeFailure = ""
            alive = true
            probeJob = scope.launch { probeLoop() }
            eventJob = scope.launch { eventLoop() }
            _state.value = ConnectionState.CONNECTED
            // 连接成功后立即刷一次电量；失败也不阻塞连接成功流程
            runCatching { _batteryLevel.value = getBatteryLevel() }
            // 之后每 30 秒刷一次电量，跟 probe 错峰
            if (cmdSocket !== cs) throw PtpException("Wi-Fi 会话已断开")
            batteryJob = scope.launch { batteryLoop() }
            log("========== 连接成功 ==========")
            true
        } catch (e: Exception) {
            log("✗ 连接失败: ${e.javaClass.simpleName}: ${e.message}")
            _state.value = ConnectionState.ERROR
            _batteryLevel.value = null
            cleanup()
            throw e
        }
    }

    override fun disconnect() {
        alive = false
        _batteryLevel.value = null
        scope.launch {
            withTimeoutOrNull(2000) {
                runCatching { cmd(PtpIp.OP_CloseSession) }
            }
            probeJob?.cancel()
            eventJob?.cancel()
            batteryJob?.cancel()
            cleanup()
        }
    }

    private fun cleanup() {
        runCatching { cmdSocket?.close() }
        runCatching { evtSocket?.close() }
        cmdSocket = null
        commandNetwork = null
        evtSocket = null
        _state.value = ConnectionState.DISCONNECTED
    }

    // ───────────────────────────────────────── PTP 命令底层

    private data class CmdResult(val code: Int, val params: List<Int>, val data: ByteArray)

    private suspend fun cmd(
        opCode: Int,
        params: IntArray = IntArray(0),
        timeoutMs: Int = 30_000,
        hasData: Boolean = true,
        expected: Socket? = null,
        outgoing: ByteArray? = null,
        progress: ((Int, Int) -> Unit)? = null
    ): CmdResult {
        if (com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC &&
            (opCode == PtpIp.OP_SetDevicePropValue || opCode == PtpIp.OP_DeleteObject))
            throw PtpException("诊断版已禁用写属性和删除")
        if (!PtpIp.isLiveFrame(opCode)) log("cmd(0x${opCode.toString(16)}) 等待锁...")
        return cmdMutex.withLock {
            val s = cmdSocket ?: throw PtpException("not connected")
            if (expected != null && expected !== s) throw PtpException("Wi-Fi 会话已更换")
            if (outgoing != null) require(opCode == PtpIp.OP_SetDevicePropValue && params.size == 1)
            if (!PtpIp.isLiveFrame(opCode)) log("cmd(0x${opCode.toString(16)}) 已获取锁，发送中...")
            transactionId++
            val tid = transactionId
            val phase = if (hasData || outgoing != null) 2 else 1
            val limited = params.take(5)

            val req = ByteBuffer.allocate(10 + limited.size * 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(phase)
                .putShort(opCode.toShort())
                .putInt(tid)
            limited.forEach { req.putInt(it) }
            try {
                sendPacket(s, PtpIp.PKT_OP_REQ, req.array())
                if (outgoing != null) WifiTransfer.sendValue(tid, outgoing) { type, data ->
                    sendPacket(s, type, data)
                }
                var total = 0

                s.soTimeout = timeoutMs
                val acc = ByteArrayOutputStream()
                var rc = -1
                var rp: List<Int> = emptyList()

                while (true) {
                    val (type, pl) = recvPacket(s, timeoutMs)
                    WifiTransfer.checkTransaction(type, pl, tid)
                    when (type) {
                        PtpIp.PKT_OP_RESP -> {
                            rc = leShort(pl, 0)
                            val ps = mutableListOf<Int>()
                            var i = 6
                            while (i + 4 <= pl.size) {
                                ps.add(leInt(pl, i))
                                i += 4
                            }
                            rp = ps
                            break
                        }
                        PtpIp.PKT_START_DATA -> {
                            acc.reset()
                            if (pl.size >= 12 && leInt(pl, 8) == 0) total = leInt(pl, 4)
                        }
                        PtpIp.PKT_DATA, PtpIp.PKT_END_DATA -> {
                            if (pl.size > 4) acc.write(pl, 4, pl.size - 4)
                            if (total > 0) progress?.invoke(acc.size(), total)
                        }
                        else -> throw PtpException("意外的 Wi-Fi 命令响应 $type")
                    }
                }
                if (!PtpIp.isLiveFrame(opCode)) log("cmd(0x${opCode.toString(16)}) 完成: rc=0x${rc.toString(16)}, data=${acc.size()} bytes")
                CmdResult(rc, rp, acc.toByteArray())
            } catch (e: Exception) {
                // A delayed response must never be consumed by a subsequent shutter or write.
                invalidate(s)
                throw e
            }
        }
    }

    // ───────────────────────────────────────── 后台循环

    @Volatile private var lastProbe = 0L
    @Volatile private var lastReply = 0L
    @Volatile private var probeFailure = ""

    internal fun heartbeat(): String {
        val now = android.os.SystemClock.elapsedRealtime()
        fun age(time: Long) = if (time == 0L) "暂无" else "${(now - time) / 1000}s 前"
        return "Wi-Fi 心跳 · 发送 ${age(lastProbe)} · 回应 ${age(lastReply)}$probeFailure"
    }

    private suspend fun probeLoop() {
        while (alive) {
            delay(8000)
            if (!alive) break
            try {
                sendEventMutex.withLock {
                    evtSocket?.let {
                        sendPacket(it, PtpIp.PKT_PROBE_REQ)
                        lastProbe = android.os.SystemClock.elapsedRealtime()
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (alive) probeFailure = " · 发送失败 ${e.javaClass.simpleName}"
                break
            }
        }
    }

    private suspend fun batteryLoop() {
        // 每 30 秒刷新一次电量。失败不打断循环（probe 还在跑，下次再试）。
        while (alive) {
            delay(30_000)
            if (!alive) break
            runCatching { _batteryLevel.value = getBatteryLevel() }
        }
    }

    private suspend fun eventLoop() {
        val s = evtSocket ?: return
        s.soTimeout = 2000
        while (alive) {
            try {
                val (type, pl) = recvPacket(s, 2000)
                if (type == PtpIp.PKT_EVENT && pl.size >= 6) {
                    val code = leShort(pl, 0)
                    val tid = leInt(pl, 2)
                    val params = mutableListOf<Int>()
                    var i = 6
                    while (i + 4 <= pl.size) {
                        params.add(leInt(pl, i))
                        i += 4
                    }
                    _events.tryEmit(PtpEvent(code, tid, params))
                }
                if (type == PtpIp.PKT_PROBE_RESP && evtSocket === s)
                    lastReply = android.os.SystemClock.elapsedRealtime()
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                if (alive) {
                    _state.value = ConnectionState.ERROR
                    _batteryLevel.value = null
                }
                break
            }
        }
    }

    // ───────────────────────────────────────── 公开 API

    override suspend fun getStorageIds(): List<Int> {
        log("getStorageIds() 开始")
        val r = cmd(PtpIp.OP_GetStorageIDs)
        val ids = if (r.code == PtpIp.RC_OK) parseUInt32Array(r.data) else emptyList()
        log("getStorageIds() 返回 ${ids.size} 个存储")
        return ids
    }

    override suspend fun getStorageInfo(sid: Int): StorageInfo? {
        val r = cmd(PtpIp.OP_GetStorageInfo, intArrayOf(sid))
        if (r.code != PtpIp.RC_OK || r.data.size < 26) return null
        val buf = ByteBuffer.wrap(r.data).order(ByteOrder.LITTLE_ENDIAN)
        return StorageInfo(
            storageId = sid,
            maxCapacity = buf.getLong(6),
            freeSpace = buf.getLong(14),
            freeImages = buf.getInt(22)
        )
    }

    override suspend fun getHandles(fmt: Int, assoc: Int): List<Int> {
        log("getHandles(fmt=0x${fmt.toString(16)}) 开始")
        val r = cmd(PtpIp.OP_GetObjectHandles, intArrayOf(-1, fmt, assoc))
        val handles = if (r.code == PtpIp.RC_OK) parseUInt32Array(r.data) else emptyList()
        log("getHandles() 返回 ${handles.size} 个对象")
        return handles
    }

    override suspend fun getInfo(handle: Int): ObjectInfo? {
        val r = cmd(PtpIp.OP_GetObjectInfo, intArrayOf(handle))
        if (r.code != PtpIp.RC_OK || r.data.size < 53) return null
        val d = r.data
        val fmt = leShort(d, 4)
        val size = (leInt(d, 8).toLong()) and 0xFFFFFFFFL
        val flen = d[52].toInt() and 0xFF
        val fname = if (flen > 0 && d.size >= 53 + flen * 2) {
            String(d, 53, flen * 2, Charsets.UTF_16LE).trimEnd('\u0000')
        } else ""
        // ObjectInfo 可变部分布局：[52]=filenamelen(uint8), [53..53+flen*2)=filename(UCS-2),
        // [53+flen*2]=capturedatelen(uint8), 紧随其后是 CaptureDate(UCS-2) "YYYYMMDDThhmmss[.s]"
        val captureDateMillis = parseCaptureDate(d, 53 + flen * 2, fname)
        return ObjectInfo(handle, fmt, size, fname, captureDateMillis)
    }

    private fun parseCaptureDate(d: ByteArray, lenOffset: Int, fname: String): Long? {
        if (lenOffset < 0 || lenOffset >= d.size) return null
        val cdlen = d[lenOffset].toInt() and 0xFF
        if (cdlen == 0) return null
        val strStart = lenOffset + 1
        val strBytes = cdlen * 2
        if (strStart + strBytes > d.size) {
            log("getInfo: CaptureDate 越界 fname=$fname cdlen=$cdlen size=${d.size}")
            return null
        }
        val raw = String(d, strStart, strBytes, Charsets.UTF_16LE).trimEnd('\u0000')
        // 规范格式 YYYYMMDDThhmmss[.s]：长度 >=15 且第 9 个字符是 'T'。strip 掉可选 .s 后缀
        if (raw.length < 15 || raw[8] != 'T') {
            log("getInfo: CaptureDate 格式异常 '$raw' fname=$fname")
            return null
        }
        val core = raw.substring(0, 15)
        val ts = runCatching {
            val sdf = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US)
            sdf.timeZone = TimeZone.getDefault()
            sdf.parse(core)?.time
        }.getOrNull()
        if (ts == null) {
            log("getInfo: CaptureDate 解析失败 '$raw' fname=$fname")
        } else if (FIRST_CAPTURE_DATE_LOGGED.compareAndSet(false, true)) {
            log("getInfo: 首次解析 CaptureDate raw='$raw' → $ts fname=$fname")
        }
        return ts
    }

    internal fun wifiControls(): MonitorControls? {
        val socket = cmdSocket ?: return null
        suspend fun descriptor(id: Int): ByteArray = withContext(Dispatchers.IO) {
            val r = cmd(PtpIp.OP_GetDevicePropDesc, intArrayOf(id), 5000, expected = socket)
            if (r.code != PtpIp.RC_OK) throw PtpException("读取 0x${id.toString(16)} 失败 0x${r.code.toString(16)}")
            r.data
        }
        suspend fun write(id: Int, bytes: ByteArray): Int = withContext(Dispatchers.IO) {
            cmd(PtpIp.OP_SetDevicePropValue, intArrayOf(id), 5000, expected = socket, outgoing = bytes).code
        }
        suspend fun control(op: Int, args: IntArray, timeout: Int): Int =
            cmd(op, args, timeout, hasData = false, expected = socket).code

        return MonitorControls(this, exposureReader = {
            checkedExposure({ it.parse(descriptor(it.id)) }) { setting, value ->
                write(setting.prop.id, setting.valueBytes(value))
            }
        }, liveBoost = {
            LiveBoost(descriptor = ::descriptor) { id, value -> write(id, LiveBoost.valueBytes(id, value)) }
        }, focus = { point ->
            runFocus(point) { op, args -> control(op, args, 3000) }
        }, jpegSnapshot = {
            val r = cmd(PtpIp.OP_GetObjectHandles, intArrayOf(-1, PtpIp.FMT_JPEG, 0), 5000, expected = socket)
            if (r.code == PtpIp.RC_OK && r.data.size >= 4 &&
                4L + 4L * leInt(r.data, 0) == r.data.size.toLong()) parseUInt32Array(r.data).toSet()
            else null
        }, captureCard = { releaseToCard(::control) }, lens = LensControl({ prop ->
            cmd(PtpIp.OP_GetDevicePropValue, intArrayOf(prop), 5000,
                expected = socket).takeIf { it.code == PtpIp.RC_OK }?.data
        }, ::control))
    }

    override suspend fun liveProperties(): String = LiveProperties.probe { op, prop ->
        val r = cmd(op, intArrayOf(prop), timeoutMs = 5000)
        r.code to r.data
    }

    override suspend fun startLiveView(): Int =
        cmd(PtpIp.OP_NikonStartLiveView, timeoutMs = 5000, hasData = false).code

    override suspend fun endLiveView(): Int =
        cmd(PtpIp.OP_NikonEndLiveView, timeoutMs = 5000, hasData = false).code

    private fun invalidate(s: Socket) {
        if (cmdSocket === s) {
            alive = false
            probeJob?.cancel()
            eventJob?.cancel()
            batteryJob?.cancel()
            _batteryLevel.value = null
            cleanup()
            _state.value = ConnectionState.ERROR
        }
    }

    private fun frameOp(extended: Boolean) =
        if (extended) PtpIp.OP_NikonGetLiveViewImageEx else PtpIp.OP_NikonGetLiveViewImage

    override suspend fun liveFrame(extended: Boolean): LiveFrame {
        val queuedAt = System.nanoTime()
        return cmdMutex.withLock {
            val waitNs = System.nanoTime() - queuedAt
            val s = cmdSocket ?: throw PtpException("Wi-Fi 已断开")
            try {
                if (s.soTimeout != 5000) s.soTimeout = 5000
                WifiFrames(s.getInputStream(), s.getOutputStream()).fetch(frameOp(extended), ++transactionId)
                    .also { it.lockNs = waitNs }
            } catch (e: Exception) {
                invalidate(s)
                throw e
            }
        }
    }

    // Only called between frames by the monitor producer. No camera properties are written.
    private suspend fun originalCandidate(socket: Socket): Pair<Int, Int>? {
        val handles = cmd(PtpIp.OP_GetObjectHandles, intArrayOf(-1, PtpIp.FMT_JPEG, 0),
            timeoutMs = 10000, expected = socket)
        if (handles.code != PtpIp.RC_OK) return null
        for (handle in parseUInt32Array(handles.data).takeLast(6).asReversed()) {
            val info = cmd(PtpIp.OP_GetObjectInfo, intArrayOf(handle), 5000, expected = socket)
            if (info.code != PtpIp.RC_OK || info.data.size < 12 || leShort(info.data, 4) != PtpIp.FMT_JPEG) continue
            val size = leInt(info.data, 8)
            if (size in 1..WifiFrames.MAX_ORIGINAL) return handle to size
        }
        return null
    }

    internal suspend fun testFrames(extended: Boolean, trial: WifiTrial, progress: (Int) -> Unit): String {
        val socket = cmdSocket ?: throw PtpException("Wi-Fi 已断开")
        val candidate = if (trial == WifiTrial.ORIGINAL) originalCandidate(socket) else null
        return cmdMutex.withLock {
            if (socket !== cmdSocket) throw PtpException("Wi-Fi 会话已更换")
            runTrial(socket, extended, trial, candidate, progress)
        }
    }

    private suspend fun runTrial(s: Socket, extended: Boolean, trial: WifiTrial,
                                 candidate: Pair<Int, Int>?, progress: (Int) -> Unit): String {
        val original = s.tcpNoDelay
        val lines = mutableListOf(wifiStatus(), "RCVBUF ${s.receiveBufferSize / 1024} KiB · NODELAY $original")
        val wire = WifiFrames(s.getInputStream(), s.getOutputStream())
        val op = frameOp(extended)
        val dimensions = mutableMapOf<Int, String>()
        suspend fun batch(sample: FrameSample, rounds: Int, operation: Int = op) {
            repeat(rounds) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val tid = ++transactionId
                try {
                    val frame = wire.fetch(operation, tid, sample)
                    if (operation !in dimensions) frame.jpeg()?.let { range ->
                        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeByteArray(frame.data, range.first,
                            range.last - range.first + 1, bounds)
                        dimensions[operation] = "${bounds.outWidth}×${bounds.outHeight}"
                    }
                } catch (e: Exception) {
                    invalidate(s)
                    throw PtpException("事务中断，需重连 · ${e.message}", e)
                }
                if (sample.failure != null) return
            }
        }
        return try {
            s.soTimeout = 5000
            if (trial == WifiTrial.MODES) {
                val standard = FrameSample()
                val extra = FrameSample()
                for (ex in listOf(false, true, true, false)) {
                    val sample = if (ex) extra else standard
                    if (sample.failure == null) batch(sample, 8, frameOp(ex))
                }
                lines += standard.summary("标准 " + dimensions[frameOp(false)].orEmpty())
                lines += extra.summary("扩展 " + dimensions[frameOp(true)].orEmpty())
            } else if (trial == WifiTrial.ORIGINAL) {
                val live = FrameSample()
                batch(live, 12)
                lines += live.summary("取景 " + dimensions[op].orEmpty())
                if (candidate == null) {
                    lines += "未找到可测速的 JPEG（检查卡中照片、32 MiB 上限及机身是否允许取景中读取）"
                } else {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    try {
                        s.soTimeout = 15000
                        lines += wire.original(++transactionId, candidate.first, candidate.second, progress)
                    } catch (e: Exception) {
                        invalidate(s)
                        throw PtpException("原图测速中断，需重连 · ${e.message}", e)
                    }
                }
            } else {
                val off = FrameSample()
                val on = FrameSample()
                for (flag in listOf(false, true, true, false)) {
                    s.tcpNoDelay = flag
                    batch(if (flag) on else off, 6)
                    if (on.failure != null || off.failure != null) break
                }
                lines += off.summary("NODELAY 关")
                lines += on.summary("NODELAY 开")
                if (s.receiveBufferSize < 1024 * 1024 && off.failure == null && on.failure == null) {
                    s.tcpNoDelay = true
                    runCatching { s.receiveBufferSize = 1024 * 1024 }
                    val large = FrameSample()
                    batch(large, 12)
                    lines += large.summary("NODELAY 开 · RCVBUF ${s.receiveBufferSize / 1024} KiB")
                } else lines += "跳过扩容"
            }
            lines.joinToString("\n")
        } finally {
            if (!s.isClosed) s.tcpNoDelay = original
        }
    }

    override suspend fun getThumb(handle: Int): ByteArray? {
        val r = cmd(PtpIp.OP_GetThumb, intArrayOf(handle))
        return if (r.code == PtpIp.RC_OK) r.data else null
    }

    override suspend fun getLargeThumb(handle: Int): ByteArray? {
        val r = cmd(PtpIp.OP_NikonGetLargeThumb, intArrayOf(handle))
        return if (r.code == PtpIp.RC_OK) r.data else null
    }

    override suspend fun getLssImage(handle: Int, size: Int): ByteArray? {
        val r = cmd(PtpIp.OP_NikonGetLssImage, intArrayOf(handle, size, 0))
        return if (r.code == PtpIp.RC_OK) r.data else null
    }

    override suspend fun getObject(handle: Int): ByteArray? = getObject(handle, null)

    override suspend fun getObject(handle: Int, progress: ((Int, Int) -> Unit)?): ByteArray? {
        val r = cmd(PtpIp.OP_GetObject, intArrayOf(handle), timeoutMs = 300_000, progress = progress)
        return if (r.code == PtpIp.RC_OK) r.data else null
    }

    override suspend fun downloadObject(handle: Int, dest: File): Boolean {
        val r = cmd(PtpIp.OP_GetObject, intArrayOf(handle), timeoutMs = 300_000)
        if (r.code != PtpIp.RC_OK) return false
        dest.parentFile?.mkdirs()
        dest.writeBytes(r.data)
        return true
    }

    // ───────────────────────────────────────── 部分对象 / 删除 / 快门数

    override suspend fun getPartialObject(handle: Int, offset: Int, maxBytes: Int): ByteArray? {
        val r = cmd(
            PtpIp.OP_GetPartialObject,
            intArrayOf(handle, offset, maxBytes),
            timeoutMs = 60_000
        )
        return if (r.code == PtpIp.RC_OK) r.data else null
    }

    override suspend fun deleteObject(handle: Int): Boolean {
        val r = cmd(PtpIp.OP_DeleteObject, intArrayOf(handle, 0))
        return r.code == PtpIp.RC_OK
    }

    /**
     * 查询总快门数：取最新 JPEG → 部分下载 256KB → 解析 MakerNote。
     * 只读，不修改相机上的照片。
     */
    override suspend fun getShutterCount(): ShutterCountResult? {
        val handles = getHandles(fmt = PtpIp.FMT_JPEG)
        if (handles.isEmpty()) return null
        val h = handles.last()
        val info = getInfo(h)
        val fname = info?.filename ?: "handle_${h.toString(16).uppercase()}"
        val data = getPartialObject(h, 0, 262144) ?: return null
        val total = com.ikunbridge.app.data.exif.NikonMakerNoteParser.parseShutterCount(data)
            ?: return null
        return ShutterCountResult(total = total, filename = fname, handle = h)
    }

    // ───────────────────────────────────────── 状态查询（电量等）

    override suspend fun getDevicePropValue(propCode: Int): ByteArray? {
        val r = cmd(PtpIp.OP_GetDevicePropValue, intArrayOf(propCode))
        return if (r.code == PtpIp.RC_OK) r.data else null
    }

    override suspend fun getBatteryLevel(): Int? {
        val d = getDevicePropValue(PtpIp.DPC_BatteryLevel) ?: return null
        if (d.isEmpty()) return null
        return d[0].toInt() and 0xFF
    }

    // ───────────────────────────────────────── 网络底层

    private fun sendPacket(s: Socket, type: Int, payload: ByteArray = ByteArray(0)) {
        val totalLen = 8 + payload.size
        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(totalLen)
            .putInt(type)
            .put(payload)
        s.getOutputStream().apply {
            write(buf.array())
            flush()
        }
    }

    private fun recvPacket(s: Socket, timeoutMs: Int = 30_000): Pair<Int, ByteArray> {
        s.soTimeout = timeoutMs
        val input = s.getInputStream()
        val header = ByteArray(8)
        readFully(input, header)
        val total = leInt(header, 0)
        val type = leInt(header, 4)
        val payload = ByteArray(total - 8)
        if (payload.isNotEmpty()) readFully(input, payload)
        return type to payload
    }

    private fun readFully(input: java.io.InputStream, buf: ByteArray) {
        var read = 0
        while (read < buf.size) {
            val n = input.read(buf, read, buf.size - read)
            if (n < 0) throw PtpException("socket closed")
            read += n
        }
    }

    // ───────────────────────────────────────── 工具

    private fun leInt(b: ByteArray, off: Int): Int =
        ByteBuffer.wrap(b, off, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun leShort(b: ByteArray, off: Int): Int =
        (ByteBuffer.wrap(b, off, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()) and 0xFFFF

    private fun parseUInt32Array(data: ByteArray): List<Int> {
        if (data.size < 4) return emptyList()
        val n = leInt(data, 0)
        val out = mutableListOf<Int>()
        for (i in 0 until n) {
            val off = 4 + i * 4
            if (off + 4 > data.size) break
            out.add(leInt(data, off))
        }
        return out
    }

    private fun decodeUtf16LeNullTerminated(b: ByteArray, off: Int): String {
        var end = off
        while (end + 1 < b.size && !(b[end] == 0.toByte() && b[end + 1] == 0.toByte())) {
            end += 2
        }
        return if (end > off) String(b, off, end - off, Charsets.UTF_16LE) else ""
    }
}
