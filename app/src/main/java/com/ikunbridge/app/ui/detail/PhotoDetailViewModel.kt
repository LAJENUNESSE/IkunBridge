package com.ikunbridge.app.ui.detail

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.data.download.DownloadRepository
import com.ikunbridge.app.image.decodeSampledBitmap
import com.ikunbridge.app.ptp.ConnectionState
import com.ikunbridge.app.ptp.ObjectInfo
import com.ikunbridge.app.ptp.PtpIp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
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

    private val screenWidthPx: Int = application.resources.displayMetrics.widthPixels
    private val screenHeightPx: Int = application.resources.displayMetrics.heightPixels

    private val _uiState = MutableStateFlow(DetailUiState())
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

    // Pager 翻出/翻回 beyondViewportPageCount 范围时,LaunchedEffect(handle) 会再次触发 loadPhoto。
    // 因为每页 VM 是按 key="detail-$handle" 隔离的独立实例,这里用 Job 做幂等 guard,
    // 已加载或正在加载时直接返回,避免重复走降级链/重复 decode。
    private var loadJob: Job? = null

    /** 当前实例对应的 handle。loadPhoto 时记录，用于断网重连后主动刷新。 */
    @Volatile private var currentHandle: Int = -1

    init {
        // 监听连接状态：每次进入 CONNECTED 且本 VM 已有 preview（=旧数据）时强制刷新一次
        viewModelScope.launch {
            client.state
                .filter { it == ConnectionState.CONNECTED }
                .collect {
                    if (currentHandle >= 0 && _uiState.value.preview != null) {
                        loadPhoto(currentHandle, force = true)
                    }
                }
        }
    }

    fun loadPhoto(handle: Int, force: Boolean = false) {
        currentHandle = handle
        if (loadJob?.isActive == true) return
        if (!force && _uiState.value.preview != null) return
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val info = client.getInfo(handle)
                // 先用缓存缩略图占位（共享元素过渡期间避免空白），再异步拉大图
                val thumbBitmap = if (info != null && info.filename.isNotBlank() && info.size > 0) {
                    thumbs.peekCached(info.filename, info.size)?.let { bytes ->
                        decodeSampledBitmap(bytes, THUMB_PLACEHOLDER_PX, THUMB_PLACEHOLDER_PX, preferRgb565 = true)
                            ?.asImageBitmap()
                    }
                } else null

                // 先查相邻图预取缓存：命中则跳过网络，直接 decode 并显示
                val cachedBytes = PreviewByteCache.get(handle)
                if (cachedBytes != null && cachedBytes.isNotEmpty()) {
                    val cachedBmp = decodeSampledBitmap(cachedBytes, screenWidthPx, screenHeightPx)
                        ?.asImageBitmap()
                    _uiState.value = _uiState.value.copy(
                        info = info,
                        thumbnail = thumbBitmap,
                        preview = cachedBmp,
                        isLoadingPreview = false
                    )
                    return@launch
                }

                _uiState.value = _uiState.value.copy(
                    info = info,
                    thumbnail = thumbBitmap,
                    isLoadingPreview = true
                )

                val previewData = client.getLssImage(handle, PtpIp.LSS_FULL_HD)
                    ?: client.getLargeThumb(handle)
                    ?: client.getThumb(handle)

                if (previewData != null && previewData.isNotEmpty()) {
                    // 回写 cache 给翻页快速命中（无论哪一级降级成功都写）
                    PreviewByteCache.put(handle, previewData)
                    val bmp = decodeSampledBitmap(previewData, screenWidthPx, screenHeightPx)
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

    private companion object {
        // 占位缩略图采样目标（共享元素转场期短暂显示，被大图覆盖前不需要全分辨率）
        const val THUMB_PLACEHOLDER_PX = 256
    }
}
