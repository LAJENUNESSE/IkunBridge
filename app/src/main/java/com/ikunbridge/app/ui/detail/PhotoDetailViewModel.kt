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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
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
            app.activeClient.flatMapLatest { it.state }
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
                val client = app.activeClient.value
                val info = client.getInfo(handle) ?: throw IllegalStateException("无法读取照片信息，请重新连接相机")
                val thumb = thumbs.peekCached(info.filename, info.size)?.let {
                    decodeSampledBitmap(it, THUMB_PLACEHOLDER_PX, THUMB_PLACEHOLDER_PX, preferRgb565 = true)
                        ?.asImageBitmap()
                }
                _uiState.update { it.copy(info = info, thumbnail = thumb, isLoadingPreview = true, errorMessage = null) }
                // 缓存或相机返回空数据、无法解码时，继续尝试下一种预览。
                for (level in 0..3) {
                    val bytes = when (level) {
                        0 -> if (force) null else PreviewByteCache.get(handle)
                        1 -> client.getLssImage(handle, PtpIp.LSS_FULL_HD)
                        2 -> client.getLargeThumb(handle)
                        else -> client.getThumb(handle)
                    } ?: continue
                    if (bytes.isEmpty()) continue
                    val bmp = decodeSampledBitmap(bytes, screenWidthPx, screenHeightPx) ?: continue
                    if (level != 0) PreviewByteCache.put(handle, bytes)
                    _uiState.update { it.copy(preview = bmp.asImageBitmap(), isLoadingPreview = false) }
                    return@launch
                }
                _uiState.update { it.copy(isLoadingPreview = false, errorMessage = "相机未返回可用的预览图") }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoadingPreview = false, errorMessage = e.message ?: "预览失败") }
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
            _uiState.update { it.copy(isDownloading = true, downloadProgress = "下载中... ${info.filename} (${formatSize(info.size)})") }
            try {
                val result = downloader.downloadOne(handle, info.filename, info.size) { done, total ->
                    val status = if (done == total) "接收完毕，等待确认和保存…"
                        else "USB 接收 ${done * 100L / total}% · ${formatSize(done.toLong())} / ${formatSize(total.toLong())}"
                    _uiState.update { it.copy(downloadProgress = status) }
                }
                val text = when (val r = result) {
                    is DownloadRepository.Result.Success -> "✓ 已保存: ${info.filename}"
                    is DownloadRepository.Result.Skipped -> "○ ${r.reason}: ${info.filename}"
                    is DownloadRepository.Result.Failed -> "✗ ${r.reason}"
                }
                _uiState.update { it.copy(isDownloading = false, downloadProgress = text) }
            } catch (e: Exception) {
                _uiState.update { it.copy(isDownloading = false, downloadProgress = "✗ ${e.message ?: e.javaClass.simpleName}") }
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
