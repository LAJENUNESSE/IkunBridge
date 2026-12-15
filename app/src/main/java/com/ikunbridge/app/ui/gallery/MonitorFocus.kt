package com.ikunbridge.app.ui.gallery

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.*
import com.ikunbridge.app.ptp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicReference

internal fun MonitorZoom.imagePoint(point: Offset, size: IntSize) = Offset(
    (.5f + (point.x - size.width/2f - x) / (size.width * scale)).coerceIn(0f, 1f),
    (.5f + (point.y - size.height/2f - y) / (size.height * scale)).coerceIn(0f, 1f)
)

internal data class FocusMark(val point: Offset?, val label: String, val result: Int = 0)

// UI submits one request. Only the frame producer touches the AF command sequence.
internal class MonitorFocus(private val client: MonitorControls, private val report: (String) -> Unit) {
    private var detail = ""
    private val checksum = java.util.zip.CRC32()
    val mark = MutableStateFlow<FocusMark?>(null)
    private val pending = AtomicReference<FocusMark?>()
    private var evidence: FocusEvidence? = null
    private var rebase = false
    private var started = 0L

    fun request(point: Offset?) {
        if (mark.value?.result == 0) return
        val next = FocusMark(point, "对焦中")
        mark.value = next
        pending.set(next)
    }

    suspend fun frame(bytes: ByteArray, offset: Int, extended: Boolean) {
        val request = pending.getAndSet(null)
        if (request == null && evidence == null) return
        val header = FocusHeader.parse(bytes, offset, extended)
        if (request != null) {
            val point = request.point?.let { header?.point(it.x, it.y) }
            val mode = if (extended) "扩展" else "标准"
            detail = if (header == null) {
                val prefix = bytes.take(minOf(offset, 50)).joinToString("") { "%02X".format(it) }
                "$mode · 帧头 ${offset}B 未识别 $prefix"
            } else "$mode · ${header.width}×${header.height} · AF ${point ?: "原位置"}"
            if (header == null && request.point != null) {
                report(detail)
                mark.value = request.copy(label = "无法识别坐标 · 请用右侧 AF 或切换取景模式", result = 1)
                return
            }
            try {
                val path = client.focus(point)
                if (path == FocusPath.ORIGINAL_ONLY) {
                    val note = "点位未移动 · 仅原位 AF，请展开屏幕再试"
                    report("$detail · 移动 0xa004 → 原位 AF 已发送 → 移动仍为 0xa004")
                    mark.value = FocusMark(null, note, 3)
                    return
                }
                rebase = path == FocusPath.RETRIED
                if (rebase) detail += " · 0xa004 后重试移动成功"
                report("$detail · 已发送")
                evidence = FocusEvidence(header?.state ?: -1)
                started = SystemClock.elapsedRealtime()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("$detail · ${e.message}")
                mark.value = request.copy(label = e.message ?: "AF 失败", result = 1)
            }
            return
        }
        // The first post-retry sample can still describe the original AF target.
        if (rebase && header != null) {
            rebase = false
            evidence = FocusEvidence(header.state)
        }
        val state = if (header != null) {
            checksum.reset()
            checksum.update(bytes, offset, bytes.size - offset)
            evidence?.observe(header, checksum.value)
        } else 0
        val elapsed = SystemClock.elapsedRealtime() - started
        val result = when {
            state == 2 -> 2
            elapsed < 2500 -> return
            state == 1 -> 1
            else -> 3
        }
        evidence = null
        val label = when (result) {
            2 -> "已合焦"
            1 -> "未合焦"
            else -> "AF 已发送 · 合焦未确认"
        }
        report("$detail · $label · ${elapsed}ms")
        mark.value = mark.value?.copy(result = result, label = label)
    }
}

@Composable
internal fun BoxScope.FocusOverlay(focus: MonitorFocus, zoom: MonitorZoom) {
    val mark by focus.mark.collectAsState()
    val current = mark ?: return
    val view = LocalView.current
    LaunchedEffect(current) {
        if (current.result == 0) return@LaunchedEffect
        if (current.result == 2) view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        delay(if (current.result == 2) 950 else 2400)
        focus.mark.compareAndSet(current, null)
    }
    val color = when (current.result) {
        1 -> Color(0xFFFF746B)
        2 -> Color(0xFF55F198)
        else -> Amber
    }
    current.point?.let { p ->
        Canvas(Modifier.fillMaxSize()) {
            val x = center.x + (p.x - .5f) * size.width * zoom.scale + zoom.x
            val y = center.y + (p.y - .5f) * size.height * zoom.scale + zoom.y
            val r = 23.dp.toPx()
            drawRect(color, Offset(x-r, y-r), Size(2*r, 2*r), style = Stroke(2.dp.toPx()))
            drawCircle(color, 2.dp.toPx(), Offset(x,y))
        }
    }
    Text(current.label, Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
        .background(Color.Black.copy(alpha = .7f)).padding(horizontal = 10.dp, vertical = 5.dp),
        color = color, fontSize = 13.sp)
}
