package com.ikunbridge.app.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 系统级定位提供者（不依赖 Google Play Services，国内 ROM 更稳定）。
 *
 * 策略：依次尝试 GPS / FUSED / NETWORK provider 的 getCurrentLocation；
 * 全部失败则用 lastKnownLocation 兜底（精度较差但聊胜于无）。
 *
 * 没有定位权限直接返回 null，调用方自己处理（设置页里申请权限）。
 */
class LocationProvider(private val context: Context) {

    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun getCurrentLocation(timeoutMs: Long = 10_000): Location? = withContext(Dispatchers.IO) {
        if (!hasPermission()) {
            Log.d(TAG, "无定位权限，跳过")
            return@withContext null
        }
        val providers = buildList {
            // 优先级：GPS（最准）→ FUSED（API 31+ 系统融合）→ NETWORK（基站/WiFi，快但不准）
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
            if (lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) add(LocationManager.FUSED_PROVIDER)
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
        }
        if (providers.isEmpty()) {
            Log.w(TAG, "无任何 provider enabled，用户没开定位")
            return@withContext null
        }

        for (provider in providers) {
            val loc = runCatching {
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine<Location?> { cont ->
                        val signal = CancellationSignal()
                        cont.invokeOnCancellation { signal.cancel() }
                        lm.getCurrentLocation(provider, signal, context.mainExecutor) { loc ->
                            if (cont.isActive) cont.resume(loc)
                        }
                    }
                }
            }.getOrNull()
            if (loc != null) {
                Log.d(TAG, "定位成功 $provider acc=${loc.accuracy}m")
                return@withContext loc
            }
        }

        // 所有 provider 都超时 → 取最后已知位置
        for (provider in providers) {
            val last = runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
            if (last != null) {
                Log.d(TAG, "定位降级到 lastKnown $provider age=${(System.currentTimeMillis() - last.time) / 1000}s")
                return@withContext last
            }
        }

        Log.w(TAG, "所有 provider 都失败")
        null
    }

    companion object {
        private const val TAG = "LocationProvider"
    }
}
