package com.ikunbridge.app

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.ikunbridge.app.navigation.AppNavigation
import com.ikunbridge.app.ui.theme.IkunBridgeTheme

class MainActivity : ComponentActivity() {

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* 允或拒都不阻塞主流程；缺通知权限仅看不到状态栏，缺读图权限仅卸载重装后判重失效 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as IkunBridgeApp
        val crash = app.usbCrash
        if (crash != null) {
            android.app.AlertDialog.Builder(this)
                .setTitle("上次 USB 连接时应用异常退出")
                .setMessage("已暂停自动连接。可复制诊断信息，或在 USB 直连相机区域手动重试。")
                .setPositiveButton("复制诊断信息") { _, _ ->
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("IkunBridge USB", crash))
                }
                .setNegativeButton("关闭", null)
                .show()
        } else if (savedInstanceState == null) {
            app.connectAttachedCamera()
        }
        enableEdgeToEdge()
        if (crash == null) maybeRequestRuntimePermissions()
        setContent {
            IkunBridgeTheme {
                AppNavigation()
            }
        }
    }

    private fun maybeRequestRuntimePermissions() {
        val needed = mutableListOf<String>()
        // POST_NOTIFICATIONS：Android 13+ 前台服务通知
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!hasPermission(android.Manifest.permission.POST_NOTIFICATIONS)) {
                needed += android.Manifest.permission.POST_NOTIFICATIONS
            }
            // READ_MEDIA_IMAGES：卸载重装后查重必需，否则 MediaProvider 过滤掉 owner=NULL 的孤儿记录
            if (!hasPermission(android.Manifest.permission.READ_MEDIA_IMAGES)) {
                needed += android.Manifest.permission.READ_MEDIA_IMAGES
            }
        }
        // Android 14+ partial access 走 VISUAL_USER_SELECTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (!hasPermission(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)) {
                needed += android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            }
        }
        if (needed.isNotEmpty()) {
            permLauncher.launch(needed.toTypedArray())
        }
    }

    private fun hasPermission(name: String): Boolean =
        ContextCompat.checkSelfPermission(this, name) == PackageManager.PERMISSION_GRANTED
}