package com.ikunbridge.app.ui.gallery

import androidx.compose.runtime.*
import com.ikunbridge.app.ptp.*
import kotlinx.coroutines.*

internal class ProMonitor(private val remote: MonitorControls, private val scope: CoroutineScope) {
    val values = mutableStateMapOf<Exposure, Int>()
    var manual by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var movie by mutableStateOf(false)
    var status by mutableStateOf("")
    private var revision = 0
    private val parameters = listOf(Exposure.ISO, Exposure.APERTURE, Exposure.SHUTTER, Exposure.EV)
    private val changes = kotlinx.coroutines.channels.Channel<Exposure>(kotlinx.coroutines.channels.Channel.CONFLATED)

    suspend fun events() {
        remote.camera.events.collect { e ->
            when (e.code) {
                PtpIp.EVT_DevicePropChanged -> {
                    parameters.find { it.id == e.params.firstOrNull() }?.let { changes.trySend(it) }
                    return@collect
                }
                PtpIp.EV_NikonMovieStart -> { movie = true; status = "● REC · 机身录像中" }
                PtpIp.EV_NikonMovieComplete -> { movie = false; status = "录像已完成" }
                PtpIp.EV_NikonMovieInterrupted -> { movie = false; status = "录像中断，请检查机身" }
                else -> return@collect
            }
            revision++
            if (!movie) scope.launch(Dispatchers.IO) {
                try { remote.lens.finished() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { withContext(Dispatchers.Main) { status = "请检查机身应用控制模式" } }
            }
        }
    }

    suspend fun refresh() {
        val read = runCatching { remote.exposureReader() }.getOrNull() ?: return
        var next = 0
        var pending: Exposure? = null
        while (currentCoroutineContext().isActive) {
            if (busy || moving || drag.active()) { delay(80); continue }
            val prop = pending ?: parameters[next].also { next = (next + 1) % parameters.size }
            try {
                values[prop] = read(prop, null, null).current
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { values.remove(prop) }
            // Keep a minimum gap even when a dial emits a burst of events.
            delay(45)
            pending = withTimeoutOrNull(115) { changes.receive() }
        }
    }

    fun movieButton() {
        if (busy) return
        val start = !movie
        val version = revision
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { remote.lens.movie(start) }
                if (version == revision) {
                    movie = start
                    status = if (start) "已请求录像 · 待机身确认" else "已请求停止 · 请核对机身"
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (version == revision) status = e.message ?: "请核对机身录像状态"
            } finally { busy = false }
        }
    }

    val drag = FocusDrag()
    var dragging by mutableStateOf(false)
    var moving by mutableStateOf(false)
    suspend fun driveFrame() {
        if (!manual || busy) return
        val steps = drag.take()
        if (steps == 0) return
        moving = true
        try {
            remote.lens.move(steps)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            drag.reset()
            status = (if (movie) "录像请看机身 · " else "") + "MF · ${e.message}"
        } finally { moving = false }
    }

    fun summary(): String {
        fun value(p: Exposure) = values[p]?.let { p.shortLabel(it) } ?: "—"
        return "ISO ${value(Exposure.ISO)}    ${value(Exposure.APERTURE)}    ${value(Exposure.SHUTTER)}    EV ${value(Exposure.EV)}"
    }
}

