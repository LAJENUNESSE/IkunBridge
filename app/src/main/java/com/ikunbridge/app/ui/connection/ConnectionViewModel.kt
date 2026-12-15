package com.ikunbridge.app.ui.connection

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.ptp.ConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 连接相机页面的状态管理。
 *
 * 包装 [Z30Client]，把底层 PTP/IP 连接状态翻译成 UI 友好的 [ConnectionUiState]，
 * 并提供 [connect] / [disconnect] 两个动作。
 */
class ConnectionViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as IkunBridgeApp
    private val client = app.cameraClient
    val activeClient = app.activeClient

    private val _errorMessage = MutableStateFlow<String?>(null)
    private val _logLines = MutableStateFlow<List<String>>(emptyList())
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    init {
        client.logLines.onEach { line ->
            val ts = timeFmt.format(Date())
            _logLines.value = _logLines.value + "[$ts] $line"
        }.launchIn(viewModelScope)
    }

    /** UI 订阅这个 StateFlow 渲染界面。 */
    val uiState: StateFlow<ConnectionUiState> = MutableStateFlow(ConnectionUiState()).also { state ->
        combine(client.state, _errorMessage, _logLines, client.batteryLevel) { conn, err, logs, battery ->
            ConnectionUiState(
                connection = conn,
                cameraName = client.cameraName,
                errorMessage = err,
                logLines = logs,
                batteryLevel = battery
            )
        }.onEach { state.value = it }
            .launchIn(viewModelScope)
    }.asStateFlow()

    fun connect() {
        if (client.state.value == ConnectionState.CONNECTING ||
            client.state.value == ConnectionState.CONNECTED) return

        _errorMessage.value = null
        viewModelScope.launch {
            try {
                if (client.connect()) app.switchToWifi()
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: e.javaClass.simpleName
            }
        }
    }

    fun disconnect() {
        client.disconnect()
        _errorMessage.value = null
    }

    fun clearLogs() {
        _logLines.value = emptyList()
    }

    override fun onCleared() {
        super.onCleared()
        // client 是全局共享的，不在此处断开
    }
}

data class ConnectionUiState(
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val cameraName: String = "",
    val errorMessage: String? = null,
    val logLines: List<String> = emptyList(),
    val batteryLevel: Int? = null
)
