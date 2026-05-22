package com.ikunbridge.app

import android.app.Application
import com.ikunbridge.app.data.cache.ThumbnailRepository
import com.ikunbridge.app.data.db.IkunBridgeDatabase
import com.ikunbridge.app.data.download.DownloadRepository
import com.ikunbridge.app.data.location.LocationProvider
import com.ikunbridge.app.data.settings.SettingsRepository
import com.ikunbridge.app.ptp.ConnectionState
import com.ikunbridge.app.ptp.Z30Client
import com.ikunbridge.app.service.SyncService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class IkunBridgeApp : Application() {

    /** 全局共享的 PTP/IP 客户端，所有 ViewModel 通过此访问相机 */
    lateinit var cameraClient: Z30Client
        private set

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

    override fun onCreate() {
        super.onCreate()
        cameraClient = Z30Client(applicationContext)
        database = IkunBridgeDatabase.get(applicationContext)
        settingsRepository = SettingsRepository(applicationContext)
        thumbnailRepository = ThumbnailRepository(
            context = applicationContext,
            client = cameraClient,
            dao = database.photoMetaDao(),
            scope = applicationScope
        )
        locationProvider = LocationProvider(applicationContext)
        downloadRepository = DownloadRepository(
            context = applicationContext,
            client = cameraClient,
            dao = database.photoMetaDao(),
            settings = settingsRepository,
            location = locationProvider
        )

        // 连接 + 设置允许 → 启动前台保活服务；任一变化（断开或关开关）→ 停止
        appScope.launch {
            combine(cameraClient.state, settingsRepository.settings) { state, settings ->
                state == ConnectionState.CONNECTED && settings.keepAliveNotif
            }.distinctUntilChanged().collect { shouldRun ->
                if (shouldRun) SyncService.start(this@IkunBridgeApp)
                else SyncService.stop(this@IkunBridgeApp)
            }
        }
    }
}
