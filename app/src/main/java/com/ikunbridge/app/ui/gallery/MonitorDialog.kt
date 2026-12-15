package com.ikunbridge.app.ui.gallery

import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import com.ikunbridge.app.ptp.FrameCosts
import android.os.SystemClock
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.ptp.ConnectionState
import com.ikunbridge.app.ptp.WifiTrial
import com.ikunbridge.app.ptp.monitorControls
import kotlinx.coroutines.*

@Composable
internal fun MonitorDialog(close: () -> Unit) {
    val app = LocalContext.current.applicationContext as IkunBridgeApp
    val client = remember { app.activeClient.value }
    val current by app.activeClient.collectAsStateWithLifecycle()
    val state by client.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var fps by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var extended by rememberSaveable { mutableStateOf(true) }
    var actualEx by remember { mutableStateOf(false) }
    var timings by remember { mutableStateOf("") }
    val usb = client as? com.ikunbridge.app.ptp.Z30UsbClient
    val diagnostic = com.ikunbridge.app.BuildConfig.USB_DIAGNOSTIC
    val edition = if (diagnostic) "USB 只读检测" else "V14.0 IMU"
    val imu = remember(usb) { if (usb != null && !diagnostic) com.ikunbridge.app.ptp.ImuStreamManager() else null }
    var showImu by remember { mutableStateOf(false) }
    if (showImu && imu != null) ImuPanel(imu, fps) { showImu = false }
    var compression by rememberSaveable(diagnostic, usb != null) {
        mutableIntStateOf(if (!diagnostic && usb != null) 5 else -1)
    }
    var previewSize by rememberSaveable(usb != null) { mutableIntStateOf(3) }
    val maximum = compression >= 0
    val comparisons = remember(client) { mutableStateMapOf<String, String>() }
    var pure by remember(client) { mutableStateOf(false) }
    var lowLatency by remember(client) { mutableStateOf(false) }
    var lockStatus by remember(client) { mutableStateOf("关") }
    val experiment = if (usb != null) "" else " · " + (if (pure) "纯净" else "轮询") +
        (if (lowLatency) " · 低延迟请求" else " · 默认网络")
    val profile = (if (maximum) "尺寸 $previewSize · 画质 $compression" else "原档") + experiment
    var quality by remember { mutableStateOf("") }
    var probe by remember { mutableStateOf(diagnostic || usb == null) }
    var report by remember { mutableStateOf("") }
    var rates by remember { mutableStateOf("") }
    val wifi = client as? com.ikunbridge.app.ptp.Z30Client
    val trials = remember(client) { mutableStateMapOf<String, String>() }
    val queued = remember(client) { java.util.concurrent.atomic.AtomicReference<WifiTrial?>(null) }
    var testProgress by remember { mutableIntStateOf(-1) }
    var testing by remember { mutableStateOf(false) }
    var showReport by remember { mutableStateOf(false) }
    var tools by rememberSaveable { mutableStateOf(false) }
    var peak by rememberSaveable { mutableIntStateOf(0) }
    var zebra by rememberSaveable { mutableIntStateOf(0) }
    var histogram by rememberSaveable { mutableStateOf(false) }
    var bins by remember { mutableStateOf<IntArray?>(null) }
    var whiteBalance by rememberSaveable { mutableStateOf(false) }
    var exposure by remember { mutableStateOf(false) }
    var grid by rememberSaveable { mutableStateOf(false) }
    val connected = current === client && state == ConnectionState.CONNECTED
    val afReport = remember(client) { java.util.concurrent.atomic.AtomicReference("") }
    var capture by remember { mutableStateOf<MonitorCapture?>(null) }
    var focus by remember { mutableStateOf<MonitorFocus?>(null) }
    val remote = remember(client, connected) { if (connected) client.monitorControls() else null }
    val scope = rememberCoroutineScope()
    val pro = remember(remote) { remote?.let { ProMonitor(it, scope) } }
    val recording = pro?.movie == true
    val driving = pro?.busy == true || pro?.moving == true || pro?.dragging == true
    val locked = recording || driving
    var confirmExit by remember { mutableStateOf(false) }
    fun exitMonitor() {
        if (pro?.movie == true || pro?.busy == true) confirmExit = true else close()
    }
    LaunchedEffect(pro) { pro?.events() }
    LaunchedEffect(pro, pro?.status, recording) {
        if (pro != null && !recording && pro.status.isNotBlank()) {
            delay(4500)
            pro.status = ""
        }
    }
    LaunchedEffect(pro, frame != null, exposure, testing, pure) {
        if (frame != null && !exposure && !testing && !pure)
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { pro?.refresh() }
    }
    LaunchedEffect(connected) { if (!connected) { exposure = false; tools = false } }
    LaunchedEffect(recording) { if (recording) { exposure = false; showReport = false } }
    LaunchedEffect(connected, retry, extended, probe, compression, previewSize, pure, lowLatency) {
        if (!connected) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            afReport.set("")
            val af = remote?.let { MonitorFocus(it, afReport::set) }
            focus = af
            val shot = remote?.let { MonitorCapture(app, it) }
            capture = shot
            val listener = shot?.let { launch(start = CoroutineStart.UNDISPATCHED) { it.listen() } }
            frame = null
            error = null
            fps = 0
            timings = ""
            rates = ""
            quality = if (maximum) "正在设置 $previewSize / $compression…" else "原档"
            val analyzer = MonitorAnalysis()
            val options = BitmapFactory.Options().apply { inMutable = true }
            var pixels = IntArray(0)
            var jpegBytes = 0L
            if (probe) report = ""
            var count = 0
            var transfer = 0
            var decode = 0
            var ex = false
            var since = SystemClock.elapsedRealtime()
            val costs = if (wifi != null) FrameCosts() else null
            var latencyLock: WifiManager.WifiLock? = null
            try {
                lockStatus = "关"
                if (wifi != null && lowLatency) {
                    try {
                        val manager = app.getSystemService(WifiManager::class.java)
                        val handle = requireNotNull(manager).createWifiLock(
                            WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "IkunBridge:monitor")
                        latencyLock = handle
                        handle.acquire()
                        lockStatus = if (handle.isHeld) "已持有" else "未持有"
                    } catch (e: RuntimeException) {
                        lockStatus = "请求失败 ${e.javaClass.simpleName}"
                    }
                }
                val receive: suspend (String) -> Unit = { line ->
                    withContext(Dispatchers.Main.immediate) {
                        report = listOf(report, line).filter { it.isNotBlank() }.joinToString("\n\n")
                    }
                }
                app.monitor.run(client, extended, { mode, ms ->
                    ex = mode
                    transfer += ms
                }, report = if (probe) receive else null, rates = { text ->
                    withContext(Dispatchers.Main.immediate) {
                        rates = text
                        if (usb == null) {
                            val name = if (actualEx) "扩展" else if (extended) "回退标准" else "标准"
                            frame?.let { image ->
                                comparisons["$name · $profile"] = "${image.width}×${image.height} · $quality · 低延迟锁 $lockStatus\n$text"
                            }
                        }
                    }
                }, boost = if (!diagnostic && maximum) remote?.liveBoost?.invoke()?.withCompression(compression, previewSize) else null, quality = { status ->
                    withContext(Dispatchers.Main.immediate) { quality = status }
                }, costs = costs, canResumeView = {
                    wifi != null && !diagnostic && pro != null && !pro.movie && !pro.busy &&
                        shot?.busy?.value != true && !testing
                }, onResumeAttempt = { rc ->
                    trials["取景中断"] = "0xA00B · 恢复请求 0x%04X · ".format(rc) + wifi?.heartbeat()
                }, onMissingFrame = { pro?.drag?.reset(); shot?.interruptedFrame() }, onFrameHeader = { bytes, offset, extendedFrame, requestNs, receiveNs ->
                    imu?.header(bytes, offset, extendedFrame, requestNs, receiveNs)
                    val afStart = System.nanoTime()
                    af?.frame(bytes, offset, extendedFrame)
                    val shotStart = System.nanoTime()
                    if (af?.mark?.value?.result != 0) shot?.betweenFrames()
                    if (costs != null) {
                        costs.af += shotStart - afStart
                        costs.capture += System.nanoTime() - shotStart
                    }
                }, betweenFrames = { isEx ->
                    if (shot?.busy?.value != true && af?.mark?.value?.result != 0 && !testing) {
                        if (usb != null) imu?.poll { usb.imuTransport() }
                        val mfStart = System.nanoTime()
                        pro?.driveFrame()
                        if (costs != null) costs.mf += System.nanoTime() - mfStart
                    }
                    val trial = queued.getAndSet(null)
                    if (wifi != null && trial != null) {
                        val name = if (isEx) "扩展" else if (extended) "回退标准" else "标准"
                        val kind = trial.title
                        val key = "$name · $profile · $kind"
                        val result = try {
                            wifi.testFrames(isEx, trial) { testProgress = it }
                        } catch (e: Exception) {
                            withContext(NonCancellable + Dispatchers.Main.immediate) {
                                trials[key] = "中断 · ${e.message}"
                            }
                            throw e
                        }
                        withContext(Dispatchers.Main.immediate) {
                            val size = frame?.let { "${it.width}×${it.height}" }.orEmpty()
                            trials[key] = "$size · $quality\n$result"
                            rates = ""
                            testing = false
                        }
                        true
                    } else false
                }, restored = { msg ->
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }) { data, range ->
                    jpegBytes += range.last - range.first + 1
                    val before = System.nanoTime()
                    val bitmap = BitmapFactory.decodeByteArray(data, range.first, range.last - range.first + 1, options)
                    decode += ((System.nanoTime() - before) / 1_000_000).toInt()
                    val p = peak
                    val z = zebra
                    val hist = histogram
                    var counts: IntArray? = null
                    if (bitmap != null && (p > 0 || z > 0 || hist)) {
                        val w = bitmap.width
                        val h = bitmap.height
                        if (pixels.size < w * h) pixels = IntArray(w * h)
                        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                        counts = analyzer.process(pixels, w, h, p, z, hist)
                        if (p > 0 || z > 0) bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
                    }
                    if (bitmap != null) withContext(Dispatchers.Main.immediate) {
                        bins = counts
                        actualEx = ex
                        frame = bitmap.asImageBitmap()
                        count++
                        val now = SystemClock.elapsedRealtime()
                        if (now - since >= 1000) {
                            fps = ((1000L * count) / (now - since)).toInt()
                            timings = "近期取帧 ${transfer / count} ms · 解码 ${decode / count} ms · ${jpegBytes / count / 1024} KiB/帧"
                            jpegBytes = 0
                            decode = 0
                            transfer = 0
                            since = now
                            count = 0
                        }
                    }
                    bitmap != null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                exposure = false
                error = e.message ?: "监看中断"
            } finally {
                withContext(NonCancellable) { runCatching { imu?.close() } }
                latencyLock?.let { if (it.isHeld) it.release() }
                listener?.cancel()
                // A new experiment can be waiting for the previous session to release the camera.
                if (capture === shot && focus === af) {
                    pro?.drag?.reset()
                    queued.set(null)
                    testing = false
                    capture = null
                    frame = null
                }
            }
        }
    }
    Dialog(onDismissRequest = { if (exposure) exposure = false else exitMonitor() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        if (confirmExit) AlertDialog(onDismissRequest = { confirmExit = false },
            title = { Text("退出监看？") }, text = { Text("退出不会发送停止录像命令。请核对机身录像状态。") },
            confirmButton = { TextButton(onClick = close) { Text("退出") } },
            dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("返回") } })
        val view = LocalView.current
        DisposableEffect(view) {
            val window = (view.parent as? DialogWindowProvider)?.window
            if (window != null) {
                window.setLayout(-1, -1)
                WindowCompat.setDecorFitsSystemWindows(window, false)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
            val old = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = old }
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).displayCutoutPadding(), contentAlignment = Alignment.Center) {
            val image = frame
            var controls by remember { mutableStateOf(true) }
            var zoom by remember(image?.width, image?.height) { mutableStateOf(MonitorZoom()) }
            val shooting = capture?.busy?.collectAsState()?.value == true
            val focusing = focus?.mark?.collectAsState()?.value?.result == 0
            val visible = controls || exposure || !connected || error != null || image == null
            val wide = maxWidth > maxHeight && maxWidth >= 480.dp
            val ratio = if (image != null) image.width.toFloat() / image.height else 1.5f
            val margin = (maxWidth - maxHeight * ratio) / 2
            val left = margin.coerceIn(82.dp, 158.dp)
            val right = margin.coerceIn(if (exposure) 154.dp else 88.dp, 158.dp)
            val docked = visible && wide
            val viewport = if (docked) Modifier.padding(start = left, end = right) else if (exposure) Modifier.padding(end = right) else Modifier
            Box(viewport.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                !connected -> Text("相机已断开，请返回相册重新连接", color = Color.White)
                error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error.orEmpty(), color = Color.White)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { retry++ }) { Text("重试") }
                }
                image == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color.White)
                    Text("正在启动实时取景…", color = Color.White, modifier = Modifier.padding(12.dp))
                }
                else -> Box(Modifier.aspectRatio(image.width.toFloat() / image.height)
                    .clipToBounds()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { point ->
                                val af = focus
                                if (!exposure && pro?.manual != true && pro?.busy != true && af != null && capture?.busy?.value != true) af.request(zoom.imagePoint(point, size))
                                else if (!exposure && af == null) controls = !controls
                            },
                            onLongPress = { if (!exposure) controls = !controls },
                            onDoubleTap = { point ->
                                zoom = if (zoom.scale > 1f) MonitorZoom() else
                                    zoom.change(size.width, size.height, point.x, point.y, 0f, 0f, 2f)
                            }
                        )
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { center, pan, factor, _ ->
                            zoom = zoom.change(size.width, size.height, center.x, center.y, pan.x, pan.y, factor)
                        }
                    }) {
                    Image(image, "相机实时取景", Modifier.fillMaxSize().graphicsLayer {
                        scaleX = zoom.scale
                        scaleY = zoom.scale
                        translationX = zoom.x
                        translationY = zoom.y
                    })
                    if (grid && zoom.scale == 1f) Canvas(Modifier.fillMaxSize()) {
                        for (i in 1..2) {
                            val x = size.width * i / 3
                            val y = size.height * i / 3
                            drawLine(Color.White.copy(alpha = .6f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                            drawLine(Color.White.copy(alpha = .6f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                        }
                    }
                    focus?.let { FocusOverlay(it, zoom) }
                    capture?.let { CaptureStatus(it) }
                }
            }
            }
            val mode = if (actualEx) "扩展" else if (extended) "回退标准" else "标准"
            val dimensions = if (image == null) "" else "${image.width}×${image.height}"
            val source = if (usb != null) "USB" else "Wi-Fi"
            val idle = !shooting && !focusing && !driving
            if (pro != null && (image != null || recording)) {
                val inset = if (docked) maxOf(left, right) else 8.dp
                Column(Modifier.align(Alignment.TopCenter).padding(horizontal = inset)
                    .padding(top = if (!wide && visible) 54.dp else 6.dp)
                    .background(Color.Black.copy(alpha = .68f)).padding(horizontal = 8.dp, vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    RailText(if (pure) "纯净监看 · 参数轮询已暂停" else pro.summary(), true)
                    if (pro.status.isNotBlank()) Text(pro.status, color = if (recording) Color(0xFFFF7970) else Amber,
                        style = MaterialTheme.typography.labelSmall)
                }
                if ((!visible || !wide) && recording && (!exposure || image == null))
                    Box(Modifier.align(Alignment.CenterStart).width(92.dp)) {
                        RailButton("■ 停止录像", true, !driving) { pro.movieButton() }
                    }
            }
            if (docked) {
                Rail(Modifier.align(Alignment.CenterStart).width(left)) {
                    RailText(source, true)
                    if (histogram) bins?.let { Histogram(it, Modifier.fillMaxWidth().height(54.dp)) }
                    if (remote != null) {
                        if (usb == null) WifiQuality(compression, previewSize, idle && !locked) { size, level -> previewSize = size; compression = level }
                        else RailButton(if (maximum) "最高画质" else "机身原档", maximum, idle && !locked) {
                            compression = if (maximum) -1 else 5
                        }
                    }
                    if (remote != null) RailButton("白平衡", whiteBalance && exposure, image != null && idle && !locked) {
                        whiteBalance = true
                        exposure = true
                    }
                    RailButton("直方图", histogram) { histogram = !histogram }
                    RailButton("九宫格", grid && zoom.scale == 1f, zoom.scale == 1f) { grid = !grid }
                    RailButton("清除辅助") { peak = 0; zebra = 0; histogram = false; grid = false }
                    if (imu != null) RailButton("IMU", enabled = connected && idle && !locked) { showImu = true }
                    RailButton("诊断", enabled = error != null || !connected || (idle && !locked)) { if (error == null && connected) probe = true; showReport = true }
                    RailButton("退出监看") { exitMonitor() }
                }
                if (!exposure || image == null || !connected || remote == null) {
                    Column(Modifier.align(Alignment.CenterEnd).width(right).fillMaxHeight().background(Panel),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        if (connected && image != null) capture?.let {
                            Spacer(Modifier.height(6.dp))
                            Shutter(it, idle && !locked)
                        }
                        if (pro != null && (image != null || recording)) {
                            RailButton(if (recording) "■ 停止录像" else "● 录像", recording, !driving && (recording || idle),
                                Modifier.padding(horizontal = 6.dp, vertical = 5.dp)) {
                                pro.movieButton()
                            }
                        }
                        Rail(Modifier.weight(1f).fillMaxWidth()) {
                            if (connected && image != null) focus?.let { af ->
                                RailButton("AF 对焦", enabled = idle) { pro?.manual = false; af.request(null) }
                            }
                            if (remote != null) RailButton(if (recording) "调参 · MF" else "相机调参", enabled = connected && image != null && idle) { whiteBalance = false; exposure = true }
                            RailButton(when (peak) { 0 -> "峰值"; 90 -> "峰值 标准"; else -> "峰值 灵敏" }, peak > 0) {
                                peak = when (peak) { 0 -> 90; 90 -> 45; else -> 0 }
                            }
                            RailButton(when (zebra) { 0 -> "斑马纹"; 242 -> "斑马 95%"; 255 -> "斑马 100%"; else -> "斑马 90%" }, zebra > 0) {
                                zebra = when (zebra) { 0 -> 242; 242 -> 255; 255 -> 230; else -> 0 }
                            }
                        }
                    }
                }
            } else if (!wide && histogram && image != null) bins?.let {
                Histogram(it, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = if (visible) 74.dp else 12.dp)
                    .size(140.dp, 66.dp))
            }
            if (connected && image != null && exposure && remote != null && pro != null)
                key(whiteBalance) {
                    ExposureDialog(remote, pro, whiteBalance, !shooting && !focusing && !pro.busy && !testing && !showReport, Modifier.align(Alignment.CenterEnd).width(right)) { exposure = false }
                }
            if (!wide && visible && connected && image != null && !exposure) capture?.let {
                Box(Modifier.align(Alignment.CenterEnd).padding(end = 10.dp)) { Shutter(it, idle && !locked) }
            }
            if (!wide && visible && tools && !exposure && connected && image != null) {
                Row(Modifier.align(Alignment.TopCenter).padding(top = 48.dp)
                    .background(Color.Black.copy(alpha = .78f)).horizontalScroll(rememberScrollState())) {
                    if (pro != null) {
                        TextButton({ whiteBalance = true; exposure = true; tools = false }, enabled = idle && !locked) {
                            Text("白平衡", color = Amber)
                        }
                        TextButton({ pro.movieButton(); tools = false }, enabled = idle && !recording) { Text("录像", color = Amber) }
                    }
                    if (imu != null) TextButton({ showImu = true; tools = false }) { Text("IMU", color = Amber) }
                    TextButton({ peak = when (peak) { 0 -> 90; 90 -> 45; else -> 0 } }) {
                        Text(when (peak) { 0 -> "峰值 关"; 90 -> "峰值 标准"; else -> "峰值 灵敏" },
                            color = if (peak == 0) Color.White else Color(0xFFFF7066))
                    }
                    TextButton({ zebra = when (zebra) { 0 -> 242; 242 -> 255; 255 -> 230; else -> 0 } }) {
                        Text(when (zebra) { 0 -> "斑马 关"; 242 -> "斑马 95%"; 255 -> "斑马 100%"; else -> "斑马 90%" },
                            color = if (zebra > 0) Color.Yellow else Color.White)
                    }
                    TextButton({ histogram = !histogram }) { Text("直方图", color = if (histogram) Color.Yellow else Color.White) }
                    if (remote != null)
                        TextButton({ whiteBalance = false; exposure = true; tools = false }, enabled = idle) { Text("调参", color = Color.White) }
                    TextButton({ peak = 0; zebra = 0; histogram = false; grid = false }) { Text("清除辅助", color = Color.White) }
                }
            }
            if (!wide && visible && !exposure) Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = .66f))
                .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (image == null) edition else source, Modifier.weight(1f),
                    color = Color.White, style = MaterialTheme.typography.labelSmall)
                if (remote != null && usb == null) {
                    Box(Modifier.width(108.dp)) {
                        WifiQuality(compression, previewSize, idle && !locked) { size, level -> previewSize = size; compression = level }
                    }
                } else if (remote != null) TextButton(enabled = !locked && idle, onClick = { compression = if (maximum) -1 else 5 }) {
                    Text(if (maximum) "用原档" else "用最高", color = Color.White)
                }
                TextButton(enabled = idle && !locked, onClick = {
                    if (!probe) probe = true
                    showReport = true
                }) { Text("诊断", color = Color.White) }
            }
            if (showReport) {
                val context = LocalContext.current
                val link = remember(wifi, connected) { wifi?.wifiStatus()?.plus("\n") ?: "" }
                val complete = report.contains("取景中\n") && image != null
                val failed = error != null || !connected
                val history = comparisons.filterKeys { it != "$mode · $profile" }
                    .toSortedMap().entries.joinToString("\n") { (name, sample) -> "$name · $sample" }
                val details = "IkunBridge $edition · $source · ${client.cameraName} · $mode $dimensions · $fps fps\n$link$quality\n$rates\n$timings\n\n" +
                    (wifi?.let { "实验$experiment · 低延迟锁 $lockStatus\n${it.heartbeat()}\n\n" } ?: "") +
                    remote?.lens?.report.orEmpty().let { if (it.isBlank()) "" else "$it\n\n" } +
                    trials.entries.joinToString("") { (key, result) -> "$key · $result\n\n" } +
                    afReport.get().let { if (it.isBlank()) "" else "最近对焦 · $it\n\n" } +
                    (if (history.isEmpty()) "" else "本次监看其他档位（各档最后一次统计）\n$history\n\n") +
                    report.ifBlank { "正在读取取景前的属性…" } +
                    (error?.let { "\n$it" } ?: "") + (if (!connected) "\n相机断开" else "")
                AlertDialog(
                    onDismissRequest = { if (!testing) showReport = false },
                    title = { Text(when { complete -> "取景报告"; failed -> "探测中断"; else -> "正在探测…" }) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            TextButton(enabled = !testing && !locked, onClick = { showReport = false; extended = !extended }) {
                                Text(if (extended) "切换标准取景" else "切换扩展取景")
                            }
                            if (usb != null && !diagnostic && connected) {
                                var power by remember { mutableStateOf(false) }
                                TextButton(onClick = { power = !power }) { Text(if (power) "停止检测" else "供电实验") }
                                if (power) PowerProbe(usb)
                            }
                            if (wifi != null) {
                                val ready = complete && !failed && !testing && !shooting && !focusing && !locked
                                Row {
                                    TextButton(enabled = ready, onClick = {
                                        showReport = false
                                        pure = !pure
                                    }) { Text(if (pure) "纯净监看 · 开" else "纯净监看 · 关") }
                                    TextButton(enabled = ready, onClick = {
                                        showReport = false
                                        lowLatency = !lowLatency
                                    }) { Text(if (lowLatency) "低延迟 · 开" else "低延迟 · 关") }
                                }
                                Text("切换会重启取景并分组计时。纯净暂停曝光轮询，低延迟可能增加耗电。当前锁状态 · $lockStatus",
                                    style = MaterialTheme.typography.bodySmall)
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    for (trial in WifiTrial.entries) {
                                        TextButton(enabled = ready, onClick = { testProgress = -1; testing = true; queued.set(trial) }) {
                                            Text(trial.title)
                                        }
                                    }
                                }
                                Text(if (testing && testProgress >= 0) "读取 JPEG 原图 $testProgress%" else if (testing) "测试中，画面暂时停留…" else
                                    "原图测速先测取景，再读取卡中一张 JPEG，不保存。包间等待指读完上一数据包到读齐下一包头。TCP 扩容持续到断开。",
                                    style = MaterialTheme.typography.labelSmall)
                            }
                            Text(details, style = MaterialTheme.typography.bodySmall)
                            Text("\n尺寸参考：1 / 2 / 3 可能对应 QVGA / VGA / XGA。属性含义依机型而异，实际像素以画面为准。去重按相邻 JPEG 字节比较。",
                                style = MaterialTheme.typography.labelSmall)
                        }
                    },
                    confirmButton = {
                        TextButton(enabled = !testing && (complete || failed), onClick = {
                            context.getSystemService(android.content.ClipboardManager::class.java)
                                .setPrimaryClip(android.content.ClipData.newPlainText("IkunBridge $edition", details))
                        }) { Text(if (failed && !complete) "复制部分报告" else "复制报告") }
                    },
                    dismissButton = {
                        TextButton(enabled = !testing, onClick = { showReport = false }) { Text("返回") }
                    }
                )
            }
            val zoomLabel = if (zoom.scale > 1f) "  ·  %.1f×".format(zoom.scale) else ""
            if (!wide && visible && !exposure) Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = .55f))
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$source$zoomLabel", Modifier.weight(1f), color = Color.White)
                TextButton({ tools = !tools }) { Text("工具", color = if (tools) Color.Yellow else Color.White) }
                TextButton(enabled = zoom.scale == 1f, onClick = { grid = !grid }) { Text(if (zoom.scale > 1f) "放大中" else "九宫格", color = if (grid) Color.Yellow else Color.White) }
                TextButton(onClick = { exitMonitor() }) { Text("退出", color = Color.White) }
            }
        }
    }
}


@Composable
private fun WifiQuality(level: Int, size: Int, enabled: Boolean, choose: (Int, Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        val title = if (level < 0) "原档" else if (size == 2) "流畅 Q$level" else "高清 Q$level"
        RailButton("$title ▾", level >= 0, enabled) { expanded = true }
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            @Composable fun option(target: Int, q: Int, label: String) {
                val selected = level == q && (q < 0 || size == target)
                DropdownMenuItem(text = { Text(if (selected) "✓ $label" else label) },
                    onClick = { expanded = false; choose(target, q) })
            }
            option(3, -1, "机身原档")
            for (q in listOf(2, 4)) option(2, q, "流畅 · 640 宽 · Q$q")
            for (q in 0..5) option(3, q, "高清 · 1024 宽 · Q$q")
        }
    }
}
