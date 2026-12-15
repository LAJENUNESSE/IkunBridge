package com.ikunbridge.app.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.data.settings.AppSettings
import com.ikunbridge.app.ptp.ConnectionState
import com.ikunbridge.app.ptp.ShutterCountResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 设置页 ViewModel。
 *
 * 把 [com.ikunbridge.app.data.settings.SettingsRepository] 的 Flow 转成 StateFlow 给 UI 订阅，
 * 并提供逐项 setter。
 */
class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = (application as IkunBridgeApp).settingsRepository
    private val app = application as IkunBridgeApp

    val settings: StateFlow<AppSettings> = repo.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings.DEFAULT
    )

    private val _shutterStatus = MutableStateFlow<ShutterQueryStatus>(ShutterQueryStatus.Idle)
    val shutterStatus: StateFlow<ShutterQueryStatus> = _shutterStatus.asStateFlow()

    fun setAutoSyncThumbs(value: Boolean) = viewModelScope.launch { repo.setAutoSyncThumbs(value) }
    fun setWifiOnlySync(value: Boolean) = viewModelScope.launch { repo.setWifiOnlySync(value) }
    fun setAutoDownloadOriginal(value: Boolean) = viewModelScope.launch { repo.setAutoDownloadOriginal(value) }
    fun setKeepAliveNotif(value: Boolean) = viewModelScope.launch { repo.setKeepAliveNotif(value) }
    fun setGridColumns(value: Int) = viewModelScope.launch { repo.setGridColumns(value) }
    fun setDownloadTreeUri(uri: String?) = viewModelScope.launch { repo.setDownloadTreeUri(uri) }
    fun setGpsTagging(value: Boolean) = viewModelScope.launch { repo.setGpsTagging(value) }

    fun queryShutterCount() {
        if (_shutterStatus.value is ShutterQueryStatus.Loading) return
        if (app.activeClient.value.state.value != ConnectionState.CONNECTED) {
            _shutterStatus.value = ShutterQueryStatus.Error("相机未连接")
            return
        }
        _shutterStatus.value = ShutterQueryStatus.Loading
        viewModelScope.launch(Dispatchers.IO) {
            _shutterStatus.value = try {
                val r = app.activeClient.value.getShutterCount()
                if (r == null) ShutterQueryStatus.Error("无 JPEG 或解析失败")
                else ShutterQueryStatus.Success(r)
            } catch (e: Exception) {
                ShutterQueryStatus.Error(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun clearShutterResult() {
        _shutterStatus.value = ShutterQueryStatus.Idle
    }
}

sealed class ShutterQueryStatus {
    object Idle : ShutterQueryStatus()
    object Loading : ShutterQueryStatus()
    data class Success(val result: ShutterCountResult) : ShutterQueryStatus()
    data class Error(val message: String) : ShutterQueryStatus()
}
