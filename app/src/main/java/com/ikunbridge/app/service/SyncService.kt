package com.ikunbridge.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.pm.PackageManager
import android.Manifest
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.MainActivity
import com.ikunbridge.app.ptp.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

/**
 * 前台服务：连接相机时启动，让进程优先级提升到 foreground，避免系统杀进程导致 PTP 会话断开。
 *
 * 生命周期由 [IkunBridgeApp] 统一管理：activeClient.state == CONNECTED 且 settings.keepAliveNotif == true 时启动。
 * UI 不直接调用 [start] / [stop]。
 */
class SyncService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watchJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = applicationContext as IkunBridgeApp
        val currentClient = app.activeClient.value
        val initial = buildNotification(
            cameraName = currentClient.cameraName.ifBlank { "Nikon" },
            state = currentClient.state.value,
            batteryLevel = currentClient.batteryLevel.value
        )
        val wantsLocation = intent?.getBooleanExtra(EXTRA_LOCATION, false) == true
        val hasLocation = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val sync = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        try {
            if (wantsLocation && hasLocation) {
                try {
                    startForeground(NOTIF_ID, initial, sync or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                } catch (e: SecurityException) {
                    Log.w(TAG, "定位不可用，降级为数据同步", e)
                    startForeground(NOTIF_ID, initial, sync)
                }
            } else {
                startForeground(NOTIF_ID, initial, sync)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "系统未允许前台保活，保留相机会话", e)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        watchJob?.cancel()
        watchJob = scope.launch {
            combine(
                app.activeClient.flatMapLatest { it.state },
                app.activeClient.flatMapLatest { it.batteryLevel }
            ) { st, lvl ->
                st to lvl
            }.collectLatest { (state, battery) ->
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(
                    NOTIF_ID,
                    buildNotification(
                        cameraName = app.activeClient.value.cameraName.ifBlank { "Nikon" },
                        state = state,
                        batteryLevel = battery
                    )
                )
                if (state == ConnectionState.DISCONNECTED || state == ConnectionState.ERROR) {
                    Log.d(TAG, "状态变为 $state，自我停止")
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        watchJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(cameraName: String, state: ConnectionState, batteryLevel: Int?): Notification {
        val statusText = when (state) {
            ConnectionState.CONNECTED -> {
                val batPart = batteryLevel?.let { " · 电量 $it%" } ?: ""
                "已连接 · $cameraName$batPart"
            }
            ConnectionState.CONNECTING -> "连接中..."
            ConnectionState.DISCONNECTED -> "未连接"
            ConnectionState.ERROR -> "连接出错"
        }
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 0, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("IkunBridge")
            .setContentText(statusText)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pi)
            .build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "相机连接保活",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "保持 PTP/IP 连接不被系统回收"
                    setShowBadge(false)
                    enableLights(false)
                    enableVibration(false)
                }
            )
        }
    }

    companion object {
        private const val TAG = "SyncService"
        private const val CHANNEL_ID = "ikunbridge_sync"
        private const val NOTIF_ID = 1001

        private const val EXTRA_LOCATION = "gpsTagging"

        fun start(context: Context, gpsTagging: Boolean) {
            val intent = Intent(context, SyncService::class.java)
            intent.putExtra(EXTRA_LOCATION, gpsTagging)
            try {
                context.startForegroundService(intent)
            } catch (e: RuntimeException) {
                Log.w(TAG, "系统拒绝启动前台服务", e)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, SyncService::class.java)
            context.stopService(intent)
        }
    }
}
