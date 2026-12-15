package com.ikunbridge.app.ptp

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * PTP-over-USB 客户端，接口签名与 [Z30Client] 尽量保持一致，便于后续切换传输层。
 *
 * 传输：bulk-out 发命令/数据，bulk-in 收数据/响应，interrupt-in 收事件。
 */
class Z30UsbClient(
    private val context: Context,
    private val vendorId: Int = 0x04B0, // Nikon
    private val productId: Int? = null
) : CameraClient {
    private val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val cmdMutex = Mutex()

    private var device: UsbDevice? = null
    private var connection: UsbDeviceConnection? = null
    private var intf: UsbInterface? = null
    private var epOut: UsbEndpoint? = null
    private var epIn: UsbEndpoint? = null
    private var epEvt: UsbEndpoint? = null
    @Volatile private var closeJob: Job? = null
    private var eventJob: Job? = null

    private var sessionId: Int = 1
    private var transactionId: Int = 0
    @Volatile private var alive = false

    private val _events = MutableSharedFlow<PtpEvent>(extraBufferCapacity = 128)
    override val events: SharedFlow<PtpEvent> = _events.asSharedFlow()

    private val _state = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _batteryLevel = MutableStateFlow<Int?>(null)
    override val batteryLevel: StateFlow<Int?> = _batteryLevel.asStateFlow()

    private val _logLines = MutableSharedFlow<String>(replay = 200, extraBufferCapacity = 100)
    override val logLines: SharedFlow<String> = _logLines.asSharedFlow()

    override var cameraName: String = ""
        private set

    companion object {
        private const val TAG = "Z30UsbClient"
        private const val ACTION_USB_PERMISSION = "com.ikunbridge.app.USB_PERMISSION"
        private const val C_CMD = 1
        private const val C_EVENT = 4
        private val FIRST_CAPTURE_DATE_LOGGED = AtomicBoolean(false)
    }

    private fun log(msg: String) {
        Log.d(TAG, msg)
        _logLines.tryEmit(msg)
    }

    // ───────────────────────────────────────── 连接生命周期

    /**
        * 自动查找并连接 Nikon PTP 设备，必要时会弹系统授权框。成功返回 true。
        */
    override suspend fun connect(): Boolean = withContext(Dispatchers.IO) {
        closeJob?.join()
        try {
            openCamera()
        } catch (e: Exception) {
            alive = false
            eventJob?.cancel()
            cleanup()
            _state.value = ConnectionState.ERROR
            throw e
        }
    }

    private suspend fun openCamera(): Boolean {
        _state.value = ConnectionState.CONNECTING
        log("========== 开始连接 (USB) ==========")

        val dev = findCameraDevice()
            ?: throw PtpException("未找到 Nikon 设备 (VID=0x${vendorId.toString(16).uppercase()})")
        device = dev
        cameraName = dev.productName ?: dev.deviceName
        log("发现设备: vendorId=0x${dev.vendorId.toString(16)} productId=0x${dev.productId.toString(16)} name=$cameraName")

        if (!manager.hasPermission(dev)) {
            log("请求 USB 权限…")
            val granted = withTimeoutOrNull(15_000L) { requestPermission(dev) }
            when {
                granted == null -> {
                    _state.value = ConnectionState.ERROR
                    log("✗ USB 权限请求超时（15s）")
                    cleanup()
                    throw PtpException("USB 权限请求超时，请确认系统弹窗并重试")
                }
                !granted -> {
                    _state.value = ConnectionState.ERROR
                    throw PtpException("USB 权限被拒绝")
                }
            }
        }

        log("[1/3] 打开设备…")
        val conn = manager.openDevice(dev) ?: throw PtpException("openDevice 返回 null")
        connection = conn

        log("设置 USB configuration…")
        val cfgValue = if (dev.getConfigurationCount() > 0) dev.getConfiguration(0).id else 1
        val cfgResult = conn.controlTransfer(0x00, 0x09, cfgValue, 0, null, 0, 1000)
        log("SET_CONFIGURATION($cfgValue) 结果: $cfgResult")
        delay(50)

        log("[2/3] 查找/占用接口…")
        val iface = pickInterface(dev)
            ?: throw PtpException("未找到 PTP 接口（需要 2×bulk + 1×interrupt in）")
        intf = iface

        // claimInterface(force=true) 内部会剥离内核驱动；先短暂等待系统 MTP 释放
        log("尝试占用接口（force=true）…")
        if (!claimInterfaceWithRetry(conn, iface)) throw PtpException("claimInterface 失败")
        for (j in 0 until iface.getEndpointCount()) {
            val ep = iface.getEndpoint(j)
            when {
                ep.direction == UsbConstants.USB_DIR_OUT && ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK -> epOut = ep
                ep.direction == UsbConstants.USB_DIR_IN && ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK -> epIn = ep
                ep.direction == UsbConstants.USB_DIR_IN && ep.type == UsbConstants.USB_ENDPOINT_XFER_INT -> epEvt = ep
            }
        }
        if (epOut == null || epIn == null || epEvt == null) throw PtpException("端点不完整 (out/in/evt)")
        log("接口已占用: epOut=${epOut?.address} epIn=${epIn?.address} epEvt=${epEvt?.address}")

        log("[3/3] 打开会话…")
        val rc = openUsbSession(sessionId) { op, args ->
            val closing = op == PtpIp.OP_CloseSession
            if (closing) log("发现旧会话，关闭后重新打开一次")
            val result = cmd(op, args, timeoutMs = if (closing) 2000 else 10_000)
            log("${if (closing) "CloseSession" else "OpenSession"} 响应 0x${result.code.toString(16)}")
            result.code
        }
        if (rc != PtpIp.RC_OK) throw PtpException("OpenSession 失败: 0x${rc.toString(16)}")

        alive = true
        eventJob = scope.launch { eventLoop() }
        _state.value = ConnectionState.CONNECTED
        // 连接成功后刷一次电量；失败不阻塞连接
        runCatching { _batteryLevel.value = getBatteryLevel() }
        if (connection == null) throw PtpException("USB 会话中断，请重新连接")
        log("========== USB 连接成功 ==========")
        return true
    }

    @Synchronized
    override fun disconnect() {
        if (closeJob?.isCompleted == false) return
        alive = false
        _batteryLevel.value = null
        _state.value = ConnectionState.DISCONNECTED
        closeJob = scope.launch {
            withTimeoutOrNull(2000) {
                runCatching { cmd(PtpIp.OP_CloseSession, timeoutMs = 2000) }
            }
            eventJob?.cancel()
            cleanup()
        }
    }

    private fun cleanup() {
        runCatching { connection?.releaseInterface(intf) }
        runCatching { connection?.close() }
        connection = null
        intf = null
        epOut = null
        epIn = null
        epEvt = null
        _state.value = ConnectionState.DISCONNECTED
    }

    // ───────────────────────────────────────── 权限/设备查找

    private suspend fun requestPermission(dev: UsbDevice): Boolean = suspendCancellableCoroutine { cont ->
        val intent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val filter = IntentFilter(ACTION_USB_PERMISSION)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != ACTION_USB_PERMISSION) return
                val target = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent?.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                }
                if (target?.deviceName != dev.deviceName) return
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                try { context.unregisterReceiver(this) } catch (_: Exception) {}
                if (cont.isActive) cont.resume(granted)
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
        manager.requestPermission(dev, intent)
    }

    private fun findCameraDevice(): UsbDevice? = manager.deviceList.values.firstOrNull { d ->
        d.vendorId == vendorId && (productId == null || d.productId == productId)
    }

    private fun pickInterface(dev: UsbDevice): UsbInterface? {
        // 优先选择标准 PTP 类接口 (class=6, subclass=1, protocol=1)，避免误选 MTP/MSC 接口
        for (i in 0 until dev.getInterfaceCount()) {
            val iface = dev.getInterface(i)
            if (iface.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE && hasPtpEndpoints(iface)) {
                log("选中 PTP 接口 #${iface.id} class=${iface.interfaceClass}")
                return iface
            }
        }
        // 兜底：按端点类型匹配任意接口
        for (i in 0 until dev.getInterfaceCount()) {
            val iface = dev.getInterface(i)
            if (hasPtpEndpoints(iface)) return iface
        }
        return null
    }

    private suspend fun claimInterfaceWithRetry(conn: UsbDeviceConnection, iface: UsbInterface): Boolean {
        repeat(3) { attempt ->
            if (conn.claimInterface(iface, true)) return true
            log("claimInterface 尝试 #${attempt + 1} 失败，等待系统释放…")
            if (attempt < 2) delay(200)
        }
        return false
    }

    private fun hasPtpEndpoints(iface: UsbInterface): Boolean {
        var bulkOut = false
        var bulkIn = false
        var intIn = false
        for (j in 0 until iface.getEndpointCount()) {
            val ep = iface.getEndpoint(j)
            when {
                ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT -> bulkOut = true
                ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_IN -> bulkIn = true
                ep.type == UsbConstants.USB_ENDPOINT_XFER_INT && ep.direction == UsbConstants.USB_DIR_IN -> intIn = true
            }
        }
        return bulkOut && bulkIn && intIn
    }

    // ───────────────────────────────────────── PTP 命令底层 (USB)

    private val reader = UsbPtpReader()

    private suspend fun cmd(
        opCode: Int,
        params: IntArray = IntArray(0),
        timeoutMs: Int = 120_000,
        progress: ((Int, Int) -> Unit)? = null,
        expected: UsbDeviceConnection? = null,
        propertyValue: Int? = null,
        exposure: Setting? = null
    ): UsbPtpReader.Result = withContext(Dispatchers.IO) {
        if (com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC &&
            (opCode == PtpIp.OP_SetDevicePropValue || opCode == PtpIp.OP_DeleteObject))
            throw PtpException("诊断版已禁用写属性和删除")
        if (!PtpIp.isLiveFrame(opCode)) log("cmd(0x${opCode.toString(16)}) 等待锁…")
        cmdMutex.withLock {
            val conn = connection ?: throw PtpException("not connected")
            if (expected != null && conn !== expected) throw PtpException("USB 会话已更换")
            val out = epOut ?: throw PtpException("no bulk-out endpoint")
            val inn = epIn ?: throw PtpException("no bulk-in endpoint")

            transactionId++
            val tid = transactionId
            val limited = params.take(5)
            val body = ByteBuffer.allocate(12 + limited.size * 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(12 + limited.size * 4)
                .putShort(C_CMD.toShort())
                .putShort(opCode.toShort())
                .putInt(tid)
            limited.forEach { body.putInt(it) }
            val payload = body.array()
            val outbound = propertyValue?.let {
                require(opCode == PtpIp.OP_SetDevicePropValue && expected != null)
                if (exposure != null) {
                    require(exposure.prop.id == params.single())
                    exposure.packet(it, tid)
                } else LiveBoost.packet(params.single(), it, tid)
            }
            val idleMs = minOf(timeoutMs, 10_000)
            try {
                val written = conn.bulkTransfer(out, payload, payload.size, idleMs)
                if (written != payload.size) throw PtpException("USB 命令写入不完整")
                if (outbound != null && conn.bulkTransfer(out, outbound, outbound.size, idleMs) != outbound.size)
                    throw PtpException("USB 取景属性写入中断")
                val result = reader.receive(opCode, tid, progress) { buf, count ->
                    conn.bulkTransfer(inn, buf, count, idleMs)
                }
                if (!PtpIp.isLiveFrame(opCode)) log("USB 0x${opCode.toString(16)} rc=0x${result.code.toString(16)} data=${result.data.size}B")
                result
            } catch (e: PtpException) {
                // 不再向失去包边界的会话发命令，防止后续请求把 JPEG 字节当响应头。
                log("USB 事务 $tid 失败: ${e.message}")
                alive = false
                eventJob?.cancel()
                cleanup()
                _state.value = ConnectionState.ERROR
                throw e
            }
        }
    }

    // ───────────────────────────────────────── 事件循环 (interrupt-in)

    private suspend fun eventLoop() {
        val evt = epEvt ?: return
        val conn = connection ?: return
        val buf = ByteArray(64)
        while (alive) {
            try {
                val n = conn.bulkTransfer(evt, buf, buf.size, 500)
                if (n <= 0) continue
                if (n < 12) continue
                val type = leShort(buf, 4)
                if (type != C_EVENT) continue
                val code = leShort(buf, 6)
                val tid = leInt(buf, 8)
                val params = mutableListOf<Int>()
                var i = 12
                while (i + 4 <= n) {
                    params.add(leInt(buf, i))
                    i += 4
                }
                _events.tryEmit(PtpEvent(code, tid, params))
            } catch (e: Exception) {
                if (alive) {
                    _state.value = ConnectionState.ERROR
                    _batteryLevel.value = null
                }
                break
            }
        }
    }

    // ───────────────────────────────────────── 公开 API（与 Z30Client 对齐）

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
        val captureDateMillis = parseCaptureDate(d, 53 + flen * 2, fname)
        return ObjectInfo(handle, fmt, size, fname, captureDateMillis)
    }

    internal fun lensControl(): LensControl {
        val conn = connection
        return LensControl({ prop ->
            cmd(PtpIp.OP_GetDevicePropValue, intArrayOf(prop), 5000,
                expected = checkNotNull(conn)).takeIf { it.code == PtpIp.RC_OK }?.data
        }) { op, args, timeout ->
            check(!com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC)
            cmd(op, args, timeout, expected = checkNotNull(conn)).code
        }
    }

    internal fun exposureReader(): suspend (Exposure, Setting?, Int?) -> Setting {
        val conn = connection ?: throw PtpException("USB 未连接")
        return checkedExposure(read = { prop ->
            val r = cmd(PtpIp.OP_GetDevicePropDesc, intArrayOf(prop.id), timeoutMs = 5000, expected = conn)
            if (r.code != PtpIp.RC_OK) throw PtpException("读取失败 0x${r.code.toString(16)}")
            prop.parse(r.data)
        }, write = { setting, value ->
            cmd(PtpIp.OP_SetDevicePropValue, intArrayOf(setting.prop.id), timeoutMs = 5000,
                expected = conn, propertyValue = value, exposure = setting).code
        })
    }

    internal fun liveBoost(): LiveBoost {
        val conn = connection ?: throw PtpException("USB 未连接")
        if (device?.vendorId != 0x04B0 || cameraName.uppercase().replace(" ", "") !in
            setOf("NIKONDSCZ30", "NIKONZ30", "Z30")) throw PtpException("仅支持 Nikon Z 30")
        val prefs = context.getSharedPreferences("live_restore", Context.MODE_PRIVATE)
        // 有序列号才跨连接保留原值，避免误用另一台同型号相机的设置。
        val key = runCatching { device?.serialNumber }.getOrNull()?.takeIf { it.isNotBlank() }?.let {
            java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray())
                .joinToString("") { b -> "%02x".format(b) }
        }
        return LiveBoost({ prop ->
            val r = cmd(PtpIp.OP_GetDevicePropDesc, intArrayOf(prop), timeoutMs = 5000, expected = conn)
            if (r.code != PtpIp.RC_OK) throw PtpException("读取 0x${prop.toString(16)} 失败 0x${r.code.toString(16)}")
            r.data
        }, recall = {
            key?.let { prefs.getString(it, null) }?.split(",")?.let {
                mapOf(PtpIp.PROP_LV_SIZE to it[0].toInt(), PtpIp.PROP_LV_COMPRESSION to it[1].toInt())
            }
        }, save = { values ->
            when {
                key == null -> true
                values == null -> prefs.edit().remove(key).commit()
                else -> prefs.edit().putString(key, "${values.getValue(PtpIp.PROP_LV_SIZE)},${values.getValue(PtpIp.PROP_LV_COMPRESSION)}").commit()
            }
        }, write = { prop, value ->
            cmd(PtpIp.OP_SetDevicePropValue, intArrayOf(prop), timeoutMs = 5000,
                expected = conn, propertyValue = value).code
        })
    }

    internal fun imuTransport(): suspend (Int, Int) -> ByteArray {
        val session = connection
        var ready = false
        return { action, hz ->
            check(session != null && !com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC)
            val info = action == -1
            if (info) ready = false else check(action == 0 || ready)
            val result = cmd(if (info) PtpIp.OP_GetDeviceInfo else PtpIp.OP_Imu,
                if (info) intArrayOf() else intArrayOf(ImuProtocol.magic, action, hz),
                timeoutMs = 2000, expected = session)
            check(result.code == PtpIp.RC_OK) { "PTP 0x" + result.code.toString(16) }
            if (action == 0) {
                ImuProtocol.decode(result.data, 0)
                ready = true
            }
            result.data
        }
    }

    internal suspend fun capabilities(): String {
        val usb = CameraCapabilities.usb(connection?.rawDescriptors ?: byteArrayOf())
        val r = cmd(PtpIp.OP_GetDeviceInfo, timeoutMs = 5000)
        val info = if (r.code == PtpIp.RC_OK) CameraCapabilities.deviceInfo(r.data)
            else "DeviceInfo 0x${r.code.toString(16)}"
        return "$usb\n$info"
    }

    override suspend fun liveProperties(): String = LiveProperties.probe { op, prop ->
        val r = cmd(op, intArrayOf(prop), timeoutMs = 5000)
        r.code to r.data
    }

    internal suspend fun captureCard() {
        check(!com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC)
        val conn = connection ?: throw PtpException("USB 已断开")
        releaseToCard { op, args, timeout ->
            cmd(op, args, timeoutMs = timeout, expected = conn).code
        }
    }

    // Empty card and failed enumeration must not be confused during a set difference.
    internal suspend fun jpegSnapshot(): Set<Int>? {
        val r = cmd(PtpIp.OP_GetObjectHandles, intArrayOf(-1, PtpIp.FMT_JPEG, 0), timeoutMs = 5000)
        if (r.code != PtpIp.RC_OK || r.data.size < 4) return null
        if (4L + 4L * leInt(r.data, 0) != r.data.size.toLong()) return null
        return parseUInt32Array(r.data).toSet()
    }

    internal suspend fun focus(point: Pair<Int, Int>?): FocusPath {
        check(!com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC)
        val conn = connection ?: throw PtpException("USB 已断开")
        return runFocus(point) { op, args ->
            if (op == PtpIp.OP_NikonChangeAfArea) log("AF 移动至 ${args.joinToString()}")
            cmd(op, args, timeoutMs = 3000, expected = conn).code
        }
    }

    override suspend fun startLiveView(): Int =
        cmd(PtpIp.OP_NikonStartLiveView, timeoutMs = 5000).code

    override suspend fun endLiveView(): Int =
        cmd(PtpIp.OP_NikonEndLiveView, timeoutMs = 5000).code

    override suspend fun liveFrame(extended: Boolean): LiveFrame {
        val op = if (extended) PtpIp.OP_NikonGetLiveViewImageEx else PtpIp.OP_NikonGetLiveViewImage
        val response = cmd(op, timeoutMs = 5000)
        return LiveFrame(response.code, response.data)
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

    override suspend fun downloadObject(handle: Int, dest: java.io.File): Boolean {
        val r = cmd(PtpIp.OP_GetObject, intArrayOf(handle), timeoutMs = 300_000)
        if (r.code != PtpIp.RC_OK) return false
        dest.parentFile?.mkdirs()
        dest.writeBytes(r.data)
        return true
    }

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

    override suspend fun getDevicePropValue(propCode: Int): ByteArray? {
        val r = cmd(PtpIp.OP_GetDevicePropValue, intArrayOf(propCode))
        return if (r.code == PtpIp.RC_OK) r.data else null
    }

    internal fun monitorBatteryReader(): suspend () -> Int? {
        val conn = connection ?: throw PtpException("USB 未连接")
        return {
            val r = cmd(PtpIp.OP_GetDevicePropValue, intArrayOf(PtpIp.DPC_BatteryLevel),
                timeoutMs = 3000, expected = conn)
            if (r.code == PtpIp.RC_OK) r.data.firstOrNull()?.toInt()?.and(255)?.takeIf { it <= 100 }
                ?.also { _batteryLevel.value = it }
            else null
        }
    }

    override suspend fun getBatteryLevel(): Int? {
        val d = getDevicePropValue(PtpIp.DPC_BatteryLevel) ?: return null
        if (d.isEmpty()) return null
        return d[0].toInt() and 0xFF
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
}
