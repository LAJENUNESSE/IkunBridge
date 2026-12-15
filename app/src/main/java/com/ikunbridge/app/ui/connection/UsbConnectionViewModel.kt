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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * OTG PTP-over-USB 连接测试用 ViewModel。
 */
class UsbConnectionViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as IkunBridgeApp
    private val client = app.usbClient

    private val _errorMessage = app.usbError
    private val _logLines = MutableStateFlow<List<String>>(emptyList())
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    init {
        client.logLines.onEach { line ->
            val ts = timeFmt.format(Date())
            _logLines.value = _logLines.value + "[$ts] $line"
        }.launchIn(viewModelScope)
    }

    val uiState: StateFlow<UsbConnectionUiState> = MutableStateFlow(UsbConnectionUiState()).also { state ->
        combine(client.state, _errorMessage, _logLines, client.batteryLevel) { conn, err, logs, battery ->
            UsbConnectionUiState(
                connection = conn,
                cameraName = client.cameraName,
                errorMessage = err,
                logLines = logs,
                batteryLevel = battery
            )
        }.onEach { state.value = it }
            .launchIn(viewModelScope)
    }.asStateFlow()

    fun connect() = app.connectUsb()

    fun disconnect() {
        client.disconnect()
        app.switchToWifi()
    }

    fun clearLogs() {
        _logLines.value = emptyList()
    }
}

data class UsbConnectionUiState(
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val cameraName: String = "",
    val errorMessage: String? = null,
    val logLines: List<String> = emptyList(),
    val batteryLevel: Int? = null
)
