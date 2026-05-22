package com.ikunbridge.app.ui.detail

import android.app.Application
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.data.download.DownloadRepository
import com.ikunbridge.app.ptp.ObjectInfo
import com.ikunbridge.app.ptp.PtpIp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class DetailUiState(
    val info: ObjectInfo? = null,
    val thumbnail: ImageBitmap? = null,
    val preview: ImageBitmap? = null,
    val isLoadingPreview: Boolean = true,
    val isDownloading: Boolean = false,
    val downloadProgress: String = "",
    val errorMessage: String? = null
)

class PhotoDetailViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as IkunBridgeApp
    private val client = app.cameraClient
    private val downloader = app.downloadRepository
    private val thumbs = app.thumbnailRepository

    private val _uiState = MutableStateFlow(DetailUiState())
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

    fun loadPhoto(handle: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val info = client.getInfo(handle)
                // 先用缓存缩略图占位（共享元素过渡期间避免空白），再异步拉大图
                val thumbBitmap = if (info != null && info.filename.isNotBlank() && info.size > 0) {
                    thumbs.peekCached(info.filename, info.size)?.let { bytes ->
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                    }
                } else null
                _uiState.value = _uiState.value.copy(
                    info = info,
                    thumbnail = thumbBitmap,
                    isLoadingPreview = true
                )

                val previewData = client.getLssImage(handle, PtpIp.LSS_FULL_HD)
                    ?: client.getLargeThumb(handle)
                    ?: client.getThumb(handle)

                if (previewData != null && previewData.isNotEmpty()) {
                    val bmp = BitmapFactory.decodeByteArray(previewData, 0, previewData.size)
                    if (bmp != null) {
                        _uiState.value = _uiState.value.copy(
                            preview = bmp.asImageBitmap(),
                            isLoadingPreview = false
                        )
                    }
                } else {
                    _uiState.value = _uiState.value.copy(isLoadingPreview = false)
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isLoadingPreview = false,
                    errorMessage = e.message
                )
            }
        }
    }

    fun downloadOriginal(handle: Int) {
        val info = _uiState.value.info
        if (info == null || info.filename.isBlank() || info.size <= 0) {
            _uiState.value = _uiState.value.copy(downloadProgress = "✗ 文件信息未就绪，稍后再试")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = _uiState.value.copy(
                isDownloading = true,
                downloadProgress = "下载中... ${info.filename} (${formatSize(info.size)})"
            )
            try {
                val text = when (val r = downloader.downloadOne(handle, info.filename, info.size)) {
                    is DownloadRepository.Result.Success -> "✓ 已保存: ${info.filename}"
                    is DownloadRepository.Result.Skipped -> "○ ${r.reason}: ${info.filename}"
                    is DownloadRepository.Result.Failed -> "✗ ${r.reason}"
                }
                _uiState.value = _uiState.value.copy(
                    isDownloading = false,
                    downloadProgress = text
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isDownloading = false,
                    downloadProgress = "✗ ${e.message ?: e.javaClass.simpleName}"
                )
            }
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
        bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }
}
