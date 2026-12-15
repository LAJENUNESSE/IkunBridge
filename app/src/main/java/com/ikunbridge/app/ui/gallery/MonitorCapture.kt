package com.ikunbridge.app.ui.gallery

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.data.db.PhotoMetaEntity
import com.ikunbridge.app.data.download.DownloadRepository.Result
import com.ikunbridge.app.ptp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

internal class MonitorCapture(private val app: IkunBridgeApp, private val controls: MonitorControls) {
    private val pending = AtomicBoolean()
    private val events = ConcurrentLinkedQueue<Int>()
    private val saved = mutableSetOf<Int>()
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow("")

    suspend fun listen() {
        controls.camera.events.collect { event ->
            if (event.code == PtpIp.EVT_ObjectAdded) event.firstHandle?.let { events.add(it) }
        }
    }

    suspend fun interruptedFrame() {
        if (events.isNotEmpty() && !pending.get()) betweenFrames(allowRelease = false)
    }

    fun request(): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        message.value = "准备拍摄…"
        pending.set(true)
        return true
    }

    // Runs between frames, never behind the monitor's own gallery lock.
    suspend fun betweenFrames(allowRelease: Boolean = true) {
        val release = allowRelease && pending.getAndSet(false)
        if (!release && (events.isEmpty() || !busy.compareAndSet(false, true))) return
        try {
            if (release) {
                val before = controls.jpegSnapshot()
                message.value = "拍摄中 · 等待写卡"
                controls.captureCard()
                message.value = "正在查找新 JPEG…"
                for (attempt in 0..6) {
                    delay(if (attempt == 0) 100 else 350)
                    if (before != null && (attempt == 0 || attempt == 3 || attempt == 6)) {
                        controls.jpegSnapshot()?.minus(before)?.forEach { events.add(it) }
                    }
                    if (drain()) return
                }
                message.value = "未检测到新 JPEG · 请检查存储卡和画质设置"
            } else drain()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message.value = e.message ?: "拍摄或传输中断 · 请核对存储卡"
        } finally {
            busy.value = false
        }
    }

    private suspend fun drain(): Boolean {
        var found = false
        while (true) {
            val handle = events.poll() ?: return found
            if (handle in saved) continue
            var info = controls.camera.getInfo(handle)
            for (i in 1..3) {
                if (info != null && info.size > 0) break
                delay(160)
                info = controls.camera.getInfo(handle)
            }
            val photo = info ?: continue
            if (!photo.isJpeg || photo.size <= 0 || photo.filename.isBlank()) continue
            found = true
            val dao = app.database.photoMetaDao()
            val now = System.currentTimeMillis()
            val existing = dao.findByNameSize(photo.filename, photo.size)
            dao.upsert(existing?.copy(currentHandle = handle, lastSyncedAt = now, inCameraNow = true)
                ?: PhotoMetaEntity(photo.filename, photo.size, handle, photo.captureDateMillis,
                    null, null, now, now, true))
            message.value = "传输 ${photo.filename}"
            val result = app.downloadRepository.saveCapture(controls.camera, handle, photo.filename, photo.size) { done, total ->
                if (total > 0) message.value = "原图 ${(done * 100L / total).coerceIn(0,100)}%"
            }
            if (result !is Result.Failed) saved.add(handle)
            if (existing?.cachedThumbPath == null && app.activeClient.value === controls.camera) {
                try {
                    app.thumbnailRepository.getThumb(handle, photo.filename, photo.size)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The gallery can backfill a thumbnail independently of the original.
                }
            }
            message.value = when (result) {
                is Result.Success -> "已保存 ${photo.filename}"
                is Result.Skipped -> "本地已有 ${photo.filename}"
                is Result.Failed -> "未保存 · ${result.reason}"
            }
        }
    }
}

@Composable
internal fun Shutter(capture: MonitorCapture, enabled: Boolean) {
    val busy by capture.busy.collectAsState()
    val view = LocalView.current
    val color = if (enabled && !busy) Color.White else Color.Gray
    Box(Modifier.size(60.dp).border(2.dp, color, CircleShape)
        .semantics { contentDescription = "拍照并自动保存 JPEG 原图" }
        .clickable(enabled = enabled && !busy, role = Role.Button) {
            if (capture.request()) view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        }, contentAlignment = Alignment.Center) {
        if (busy) CircularProgressIndicator(Modifier.size(30.dp), color = Amber)
        else Box(Modifier.size(49.dp).background(color, CircleShape))
    }
}

@Composable
internal fun BoxScope.CaptureStatus(capture: MonitorCapture) {
    val text by capture.message.collectAsState()
    val busy by capture.busy.collectAsState()
    LaunchedEffect(text, busy) {
        if (!busy && text.isNotBlank()) {
            delay(4000)
            capture.message.compareAndSet(text, "")
        }
    }
    if (text.isNotBlank()) Text(text, Modifier.align(Alignment.BottomCenter).padding(12.dp)
        .background(Color.Black.copy(alpha = .8f)).padding(8.dp), color = Color.White, fontSize = 13.sp)
}
