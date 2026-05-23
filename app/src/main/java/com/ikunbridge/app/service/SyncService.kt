package com.ikunbridge.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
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
import kotlinx.coroutines.launch

/**
 * 前台服务：连接相机时启动，让进程优先级提升到 foreground，避免系统杀进程导致 PTP 会话断开。
 *
 * 生命周期由 [IkunBridgeApp] 统一管理：cameraClient.state == CONNECTED 且 settings.keepAliveNotif == true 时启动。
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
        val initial = buildNotification(
            cameraName = app.cameraClient.cameraName.ifBlank { "Nikon" },
            state = app.cameraClient.state.value,
            batteryLevel = app.cameraClient.batteryLevel.value
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // dataSync | location：前者保活，后者让自动下载时定位访问不被当后台拒绝
            startForeground(
                NOTIF_ID, initial,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIF_ID, initial)
        }

        watchJob?.cancel()
        watchJob = scope.launch {
            combine(app.cameraClient.state, app.cameraClient.batteryLevel) { st, lvl ->
                st to lvl
            }.collectLatest { (state, battery) ->
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(
                    NOTIF_ID,
                    buildNotification(
                        cameraName = app.cameraClient.cameraName.ifBlank { "Nikon" },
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
        return START_STICKY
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

        fun start(context: Context) {
            val intent = Intent(context, SyncService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, SyncService::class.java)
            context.stopService(intent)
        }
    }
}
