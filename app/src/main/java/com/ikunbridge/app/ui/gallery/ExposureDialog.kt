package com.ikunbridge.app.ui.gallery

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ikunbridge.app.ptp.*
import kotlinx.coroutines.*

@Composable
internal fun ExposureDialog(client: MonitorControls, pro: ProMonitor, whiteBalance: Boolean, canDrive: Boolean, side: Modifier, dismiss: () -> Unit) {
    val values = pro.values
    val view = androidx.compose.ui.platform.LocalView.current
    val scope = rememberCoroutineScope()
    val read = remember(client) { runCatching { client.exposureReader() }.getOrNull() }
    val tabs = if (whiteBalance) listOf(Exposure.WB, Exposure.MOVIE_WB, Exposure.KELVIN)
        else listOf(Exposure.ISO, Exposure.APERTURE, Exposure.SHUTTER, Exposure.EV)
    var mf by remember { mutableStateOf(pro.movie && !whiteBalance) }
    var selected by remember { mutableStateOf(tabs.first()) }
    var setting by remember { mutableStateOf<Setting?>(null) }
    var target by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun request(prop: Exposure, write: Boolean = false) {
        if (busy) return
        mf = false
        val previous = setting
        val value = if (write) target else null
        selected = prop
        busy = true
        message = if (write) "正在写入并回读…" else "读取中…"
        if (!write) setting = null
        scope.launch {
            try {
                val result = read?.invoke(prop, previous, value) ?: throw PtpException("请重新连接相机")
                values[prop] = result.current
                setting = result
                target = result.current
                message = when {
                    write -> "已同步 · 机身保留"
                    result.choices.size < 2 -> "当前模式没有可用调节档位"
                    prop == Exposure.KELVIN -> "先将 WB 设为色温 K"
                    else -> "上下滑动 · 松手写入"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                view.performHapticFeedback(android.view.HapticFeedbackConstants.REJECT)
                values.remove(prop)
                setting = null
                message = e.message ?: "读取失败，请检查相机模式"
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(client) {
        if (mf) return@LaunchedEffect
        request(selected)
        for (prop in tabs.drop(1)) {
            if (prop in values || prop == selected) continue
            try {
                val initial = read?.invoke(prop, null, null) ?: break
                if (prop != selected && prop !in values) values[prop] = initial.current
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // An unavailable property stays blank until explicitly selected.
            }
        }
    }
    fun choose(value: Int) {
        val s = setting ?: return
        if (busy || value !in s.choices) return
        target = value
        if (target != s.current) request(selected, true)
    }
    val panel: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.background(Panel).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                RailButton("‹ 返回", enabled = !busy, modifier = Modifier.weight(1f)) { dismiss() }
                if (pro.movie) RailButton("停止录像", true, !pro.busy && !pro.moving && !pro.dragging, Modifier.weight(1f)) {
                    dismiss()
                    pro.movieButton()
                } else if (!mf) RailButton("刷新", enabled = !busy, modifier = Modifier.weight(1f)) { request(selected) }
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    val current = setting
                    if (mf) FocusRuler(pro, canDrive)
                    else if (current != null && current.choices.size > 1) {
                        ExposureRuler(current, target, !busy, { target = it }, ::choose)
                    } else RailText(current?.let { selected.label(it.current) } ?: "—")
                }
                Column(Modifier.width(68.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                    if (!whiteBalance) RailButton("MF\n手动", mf, !busy) { mf = true }
                    if (!pro.movie) tabs.forEach { prop ->
                        val name = if (prop == Exposure.EV) "EV" else prop.title
                        val value = if (selected == prop && setting != null) target else values[prop]
                        RailButton(name + "\n" + (value?.let { prop.shortLabel(it) } ?: "—"),
                            !mf && selected == prop, !busy && !pro.moving && !pro.dragging) { request(prop) }
                    }
                }
            }
            Column(Modifier.heightIn(max = 58.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally) {
                RailText(if (mf) "上远下近 · 实时跟焦" else message)
                if (!mf && setting != null && !busy && message.startsWith("上下")) RailText("退出后机身保留")
            }
        }
    }
    panel(side.fillMaxHeight())
}
