package com.ikunbridge.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import com.ikunbridge.app.data.cache.ThumbnailRepository
import com.ikunbridge.app.data.db.IkunBridgeDatabase
import com.ikunbridge.app.data.download.DownloadRepository
import com.ikunbridge.app.data.location.LocationProvider
import com.ikunbridge.app.data.settings.SettingsRepository
import com.ikunbridge.app.ptp.CameraClient
import com.ikunbridge.app.ptp.ConnectionState
import com.ikunbridge.app.ptp.Z30Client
import com.ikunbridge.app.ptp.Z30UsbClient
import com.ikunbridge.app.service.SyncService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

class IkunBridgeApp : Application() {

    /** 全局共享的 Wi-Fi PTP/IP 客户端 */
    lateinit var cameraClient: CameraClient
        private set

    /** OTG 版 PTP-over-USB 客户端 */
    lateinit var usbClient: CameraClient
        private set

    /** 当前活跃的相机客户端：Wi-Fi 或 USB。下游通过此获取当前传输层。 */
    lateinit var activeClient: StateFlow<CameraClient>
        private set

    private lateinit var _activeClient: MutableStateFlow<CameraClient>

    lateinit var database: IkunBridgeDatabase
        private set

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var thumbnailRepository: ThumbnailRepository
        private set

    lateinit var downloadRepository: DownloadRepository
        private set

    lateinit var locationProvider: LocationProvider
        private set

    /** 进程级 IO scope：fire-and-forget 的磁盘/DB 写入挂这里，避免占 UI 协程。 */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val monitor = com.ikunbridge.app.ptp.LiveViewSession { Log.w(TAG, it) }

    private var usbJob: kotlinx.coroutines.Job? = null
    private val _usbError = MutableStateFlow<String?>(null)
    val usbError = _usbError.asStateFlow()

    private val crashFile by lazy { java.io.File(noBackupFilesDir, "usb-last-crash.txt") }
    var usbCrash: String? = null
        private set

    private fun installUsbCrashGuard() {
        usbCrash = runCatching { crashFile.takeIf { it.exists() }?.readText() }.getOrNull()
        val previous = Thread.getDefaultUncaughtExceptionHandler() ?: return
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                if (usbClient.state.value == ConnectionState.CONNECTING ||
                    usbClient.state.value == ConnectionState.CONNECTED || activeClient.value === usbClient) {
                    // 只在本机记录异常类型和栈帧，避免收集照片路径或其他消息内容。
                    val trace = generateSequence(error) { it.cause }.take(5).joinToString("\n") {
                        it.javaClass.name + "\n" + it.stackTrace.take(10).joinToString("\n")
                    }
                    crashFile.writeText(trace)
                }
            } finally {
                previous.uncaughtException(thread, error)
            }
        }
    }

    fun connectAttachedCamera() {
        if (usbCrash != null) return
        // 插线启动时，系统可能已在注册广播之前完成枚举。
        if (getSystemService(UsbManager::class.java)?.deviceList?.values?.any {
                it.vendorId == NIKON_VENDOR_ID
            } == true) connectUsb()
    }

    fun connectUsb() {
        if (usbJob?.isCompleted == false || usbClient.state.value == ConnectionState.CONNECTED) return
        if (usbCrash != null) {
            usbCrash = null
            runCatching { crashFile.delete() }
        }
        _usbError.value = null
        usbJob = appScope.launch {
            try {
                if (usbClient.connect() && usbClient.state.value == ConnectionState.CONNECTED) {
                    switchToUsb()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _usbError.value = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "USB 连接失败", e)
            }
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val dev = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                    if (dev.vendorId != NIKON_VENDOR_ID) return
                    if (usbCrash == null) connectUsb()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val dev = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                    if (dev.vendorId != NIKON_VENDOR_ID) return
                    Log.d(TAG, "USB 拔出 Nikon 设备")
                    usbJob?.cancel()
                    if (_activeClient.value == usbClient) {
                        usbClient.disconnect()
                        switchToWifi()
                        Log.d(TAG, "USB 拔出，已切回 Wi-Fi 客户端")
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        cameraClient = Z30Client(applicationContext)
        usbClient = Z30UsbClient(applicationContext)
        _activeClient = MutableStateFlow(cameraClient)
        activeClient = _activeClient.asStateFlow()
        installUsbCrashGuard()

        database = IkunBridgeDatabase.get(applicationContext)
        settingsRepository = SettingsRepository(applicationContext)
        thumbnailRepository = ThumbnailRepository(
            context = applicationContext,
            clientFlow = _activeClient,
            dao = database.photoMetaDao(),
            scope = applicationScope
        )
        locationProvider = LocationProvider(applicationContext)
        downloadRepository = DownloadRepository(
            context = applicationContext,
            clientFlow = _activeClient,
            dao = database.photoMetaDao(),
            settings = settingsRepository,
            location = locationProvider
        )

        // 注册 USB 热插拔监听
        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        registerReceiver(usbReceiver, usbFilter)

        // 根据当前活跃客户端的状态 + 设置决定前台保活服务启停
        appScope.launch {
            combine(
                activeClient.flatMapLatest { it.state },
                settingsRepository.settings
            ) { state, settings ->
                if (state == ConnectionState.CONNECTED && settings.keepAliveNotif) settings.gpsTagging else null
            }.distinctUntilChanged().collect { gpsTagging ->
                if (gpsTagging != null) SyncService.start(this@IkunBridgeApp, gpsTagging)
                else SyncService.stop(this@IkunBridgeApp)
            }
        }
    }

    /** 切换到 Wi-Fi 客户端 */
    fun switchToWifi() {
        _activeClient.value = cameraClient
    }

    /** 切换到 USB 客户端（前置条件：USB 已连接） */
    fun switchToUsb() {
        _activeClient.value = usbClient
    }

    override fun onTerminate() {
        super.onTerminate()
        runCatching { unregisterReceiver(usbReceiver) }
    }

    companion object {
        private const val TAG = "IkunBridgeApp"
        private const val NIKON_VENDOR_ID = 0x04B0
    }
}
