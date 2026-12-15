package com.ikunbridge.app.ui.gallery

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ikunbridge.app.ptp.Z30UsbClient
import kotlinx.coroutines.*

private data class PowerSample(val phone: Int?, val camera: Int?, val plugged: Boolean?)

@Composable
internal fun PowerProbe(client: Z30UsbClient) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var first by remember { mutableStateOf<PowerSample?>(null) }
    var latest by remember { mutableStateOf<PowerSample?>(null) }
    var minutes by remember { mutableLongStateOf(0L) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(client, owner) {
        val read = runCatching { client.monitorBatteryReader() }.getOrNull()
        val start = SystemClock.elapsedRealtime()
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                val phone = if (scale > 0 && level in 0..scale) level * 100 / scale else null
                val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)?.takeIf { it >= 0 }?.let { it != 0 }
                val camera = try {
                    read?.invoke()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { null }
                val sample = PowerSample(phone, camera, plugged)
                if (first == null) first = sample
                latest = sample
                minutes = (SystemClock.elapsedRealtime() - start) / 60000
                if (camera == null) {
                    failed = true
                    break
                }
                delay(60000)
            }
        }
    }
    fun percent(n: Int?) = n?.let { "$it%" } ?: "—"
    RailText("USB 主机 · ${minutes}分")
    RailText("手机 ${percent(first?.phone)} → ${percent(latest?.phone)}")
    RailText("相机 ${percent(first?.camera)} → ${percent(latest?.camera)}")
    latest?.plugged?.let { RailText(if (it) "手机接入电源" else "手机电池供电") }
    if (failed) RailText("相机电量不可读，采样暂停")
    RailText("方向未知 · 请在机身启用 USB 供电并核对供电图标")
}
