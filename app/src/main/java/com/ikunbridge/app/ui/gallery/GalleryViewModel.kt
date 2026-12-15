package com.ikunbridge.app.ui.gallery

import android.app.Application
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.data.db.PhotoMetaEntity
import com.ikunbridge.app.image.decodeSampledBitmap
import com.ikunbridge.app.ptp.ConnectionState
import com.ikunbridge.app.ptp.ObjectInfo
import com.ikunbridge.app.ptp.PtpEvent
import com.ikunbridge.app.ptp.PtpIp
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

@Immutable
data class PhotoItem(
    val handle: Int,
    val info: ObjectInfo,
    val thumbnail: ImageBitmap? = null,
    val inCameraNow: Boolean = true,
    val exifTimeMillis: Long? = null,
    val firstSeenAt: Long = 0L
)

@Immutable
data class GalleryUiState(
    val photos: PersistentList<PhotoItem> = persistentListOf(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val storageText: String = "",
    val batteryLevel: Int? = null,
    val progressText: String = "",
    val progressFraction: Float? = null,
    val downloadingText: String = "",
    val downloadingFraction: Float? = null,
    val transientMessage: String? = null,
    val columnCount: Int = 3,
    val selectionMode: Boolean = false,
    val selectedHandles: PersistentSet<Int> = persistentSetOf()
)

class GalleryViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as IkunBridgeApp
    private val dao = app.database.photoMetaDao()
    private val thumbs = app.thumbnailRepository
    private val downloader = app.downloadRepository

    private val _uiState = MutableStateFlow(GalleryUiState())
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    /** 解码后的 ImageBitmap 缓存：accessOrder LRU，上限 [MAX_CACHED_BITMAPS] 条。
     *  原裸 HashMap 无界，长时间浏览会持续增长直到 GC 抖动或 OOM。 */
    private val bitmapCache = object : LinkedHashMap<String, ImageBitmap>(
        /* initialCapacity = */ MAX_CACHED_BITMAPS, /* loadFactor = */ 0.75f, /* accessOrder = */ true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>): Boolean =
            size > MAX_CACHED_BITMAPS
    }
    private val bitmapCacheMutex = Mutex()

    /** 缩略图解码目标像素，按 屏宽 / 当前列数 算。setColumnCount 时同步更新。 */
    @Volatile private var thumbTargetPx: Int =
        (application.resources.displayMetrics.widthPixels / 3).coerceAtLeast(MIN_THUMB_TARGET_PX)

    /** 同一时刻只跑一次对账。 */
    private val syncMutex = Mutex()

    private data class ThumbDecodeResult(val key: String, val bitmap: ImageBitmap)

    /** 缩略图解码结果汇集通道。多个 IO 解码协程并发往里塞，单个合批协程攒批后一次性 update。 */
    private val thumbResultChannel = Channel<ThumbDecodeResult>(Channel.UNLIMITED)

    val isConnected: Boolean
        get() = app.activeClient.value.state.value == ConnectionState.CONNECTED

    init {
        // 订阅 Room：照片列表的真理之源
        // sample 300ms：对账期间 PTP 网络延迟把 Room emit 间隔拉到 100-500ms，
        // 原 debounce(100) 因 PTP 慢得永不"静默"而失效；sample 定时取最近值，强制限频
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            dao.observeAll().sample(300L).collect { entities ->
                applyRoomEntities(entities)
            }
        }
        // 监听相机事件：拍照触发 ObjectAdded，自动入库 + 拉缩略图 + 可选自动下载
        viewModelScope.launch(Dispatchers.IO) {
            app.activeClient.flatMapLatest { it.events }.collect { event -> handleCameraEvent(event) }
        }
        // 订阅 DataStore：设置页改列数 → 同步到 _uiState.columnCount
        viewModelScope.launch {
            app.settingsRepository.settings
                .map { it.gridColumns }
                .distinctUntilChanged()
                .collect { setColumnCount(it, fromDataStore = true) }
        }
        // 订阅电量：连接成功时由客户端自己刷新，UI 跟随
        viewModelScope.launch {
            app.activeClient.flatMapLatest { it.batteryLevel }.collect { lvl ->
                _uiState.update { it.copy(batteryLevel = lvl) }
            }
        }
        // 缩略图合批 emit：攒够 FLUSH_BATCH_SIZE 或等到 FLUSH_INTERVAL_MS 就一次性写 _uiState。
        // 避免 N 张缩略图解码完各自独立 update，把 photos 引用刷爆。
        viewModelScope.launch(Dispatchers.Default) {
            val batch = mutableListOf<ThumbDecodeResult>()
            while (isActive) {
                batch.add(thumbResultChannel.receive())
                val deadline = System.currentTimeMillis() + THUMB_FLUSH_INTERVAL_MS
                while (batch.size < THUMB_FLUSH_BATCH_SIZE) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    val next = withTimeoutOrNull(remaining) { thumbResultChannel.receive() } ?: break
                    batch.add(next)
                }
                applyThumbBatch(batch)
                batch.clear()
            }
        }
        // 进屏自动对账一次
        loadGallery()
    }

    private suspend fun handleCameraEvent(event: PtpEvent) {
        when (event.code) {
            PtpIp.EVT_ObjectAdded -> {
                val handle = event.firstHandle ?: return
                app.monitor.running.first { !it }
                if (!isConnected) return
                // 对账中：那个流程会扫到这张，跳过避免重复 PTP 请求
                if (syncMutex.isLocked) {
                    Log.d(TAG, "ObjectAdded $handle 对账中跳过")
                    return
                }
                ingestNewPhoto(handle)
            }
            PtpIp.EVT_ObjectRemoved -> {
                Log.d(TAG, "ObjectRemoved handle=${event.firstHandle} (UI 不主动删，下次对账会标 off-camera)")
            }
        }
    }

    private suspend fun ingestNewPhoto(handle: Int) {
        val info = app.monitor.galleryRequest { app.activeClient.value.getInfo(handle) } ?: return
        if (info.format != PtpIp.FMT_JPEG) {
            Log.d(TAG, "ObjectAdded 非 JPEG 跳过 $info")
            return
        }
        if (info.filename.isBlank() || info.size <= 0) return

        val now = System.currentTimeMillis()
        val existing = dao.findByNameSize(info.filename, info.size)
        if (existing != null) {
            // 已存在（极少见：相机重新生成同名文件）→ 更新 handle/时间，缩略图不重复拉
            dao.upsert(existing.copy(
                currentHandle = handle,
                lastSyncedAt = now,
                inCameraNow = true
            ))
            Log.d(TAG, "ObjectAdded ${info.filename} 已在 Room，仅更新 handle")
            return
        }

        dao.upsert(PhotoMetaEntity(
            filename = info.filename,
            sizeBytes = info.size,
            currentHandle = handle,
            exifTimeMillis = info.captureDateMillis,
            cachedThumbPath = null,
            downloadedUri = null,
            firstSeenAt = now,
            lastSyncedAt = now,
            inCameraNow = true
        ))
        Log.d(TAG, "ObjectAdded 入库 ${info.filename}, 开始拉缩略图")
        app.monitor.galleryRequest { thumbs.getThumb(handle, info.filename, info.size) }

        // 自动下载原图（设置开关控制）
        val appSettings = app.settingsRepository.settings.first()
        if (appSettings.autoDownloadOriginal) {
            Log.d(TAG, "ObjectAdded 自动下载 ${info.filename}")
            viewModelScope.launch(Dispatchers.IO) {
                val r = app.monitor.galleryRequest { downloader.downloadOne(handle, info.filename, info.size) }
                Log.d(TAG, "ObjectAdded 自动下载结果 ${info.filename}: $r")
            }
        }
    }

    private suspend fun applyRoomEntities(entities: List<PhotoMetaEntity>) = withContext(Dispatchers.Default) {
        val items = entities.map { e ->
            val key = entityKey(e.filename, e.sizeBytes)
            val cached = bitmapCacheMutex.withLock { bitmapCache[key] }
            PhotoItem(
                handle = e.currentHandle ?: 0,
                info = ObjectInfo(
                    handle = e.currentHandle ?: 0,
                    format = PtpIp.FMT_JPEG,
                    size = e.sizeBytes,
                    filename = e.filename
                ),
                thumbnail = cached,
                inCameraNow = e.inCameraNow,
                exifTimeMillis = e.exifTimeMillis,
                firstSeenAt = e.firstSeenAt
            )
        }
        _uiState.update { it.copy(photos = items.toPersistentList()) }

        // 异步把已落盘但还没解码的缩略图加载进 bitmapCache，结果送 channel 由合批协程统一 emit
        entities.forEach { e ->
            if (e.cachedThumbPath == null) return@forEach
            val key = entityKey(e.filename, e.sizeBytes)
            val alreadyCached = bitmapCacheMutex.withLock { bitmapCache.containsKey(key) }
            if (alreadyCached) return@forEach
            viewModelScope.launch(Dispatchers.IO) {
                val bytes = thumbs.peekCached(e.filename, e.sizeBytes) ?: return@launch
                val bmp = decodeSampledBitmap(bytes, thumbTargetPx, thumbTargetPx, preferRgb565 = true)
                    ?: return@launch
                val ib = bmp.asImageBitmap()
                bitmapCacheMutex.withLock { bitmapCache[key] = ib }
                thumbResultChannel.send(ThumbDecodeResult(key, ib))
            }
        }
    }

    /**
     * 合批应用缩略图解码结果到 _uiState。
     * 一次性构建 key → index 映射（O(N)）避免 N 次 indexOfFirst 的 O(N²) 扫描。
     */
    private fun applyThumbBatch(results: List<ThumbDecodeResult>) {
        if (results.isEmpty()) return
        _uiState.update { state ->
            val list = state.photos
            if (list.isEmpty()) return@update state
            val keyToIdx = HashMap<String, Int>(list.size)
            list.forEachIndexed { idx, p -> keyToIdx[entityKey(p.info.filename, p.info.size)] = idx }
            // PersistentList.builder() 在批量 set 内只走一次结构性更新，避免 N 次单点 set 多次 O(log n) copy
            val builder = list.builder()
            var changed = false
            results.forEach { r ->
                val idx = keyToIdx[r.key] ?: return@forEach
                builder[idx] = builder[idx].copy(thumbnail = r.bitmap)
                changed = true
            }
            if (changed) state.copy(photos = builder.build()) else state
        }
    }

    fun loadGallery() {
        viewModelScope.launch(Dispatchers.IO) {
            if (!syncMutex.tryLock()) {
                Log.d(TAG, "loadGallery: 已在对账中，忽略重复触发")
                return@launch
            }
            try {
                runSync()
            } finally {
                syncMutex.unlock()
            }
        }
    }

    private suspend fun runSync() {
        val runStartTs = System.currentTimeMillis()
        Log.d(TAG, "runSync: 开始 ts=$runStartTs")
        _uiState.update { it.copy(
            isLoading = true,
            errorMessage = null,
            progressText = "查询存储信息...",
            progressFraction = null
        ) }

        try {
            if (!isConnected) {
                Log.d(TAG, "runSync: 未连接，跳过对账")
                _uiState.update { it.copy(isLoading = false, progressText = "", progressFraction = null) }
                return
            }

            val storageIds = app.monitor.galleryRequest { app.activeClient.value.getStorageIds() }
            var storageText = ""
            if (storageIds.isNotEmpty()) {
                val si = app.monitor.galleryRequest { app.activeClient.value.getStorageInfo(storageIds[0]) }
                if (si != null) {
                    val freeGb = si.freeSpace / (1024.0 * 1024 * 1024)
                    val totalGb = si.maxCapacity / (1024.0 * 1024 * 1024)
                    storageText = "%.1fG / %.1fG  可拍 %d 张".format(freeGb, totalGb, si.freeImages)
                }
            }
            _uiState.update { it.copy(storageText = storageText, progressText = "拉取照片列表...") }

            val handles = app.monitor.galleryRequest { app.activeClient.value.getHandles(fmt = PtpIp.FMT_JPEG) }
            Log.d(TAG, "runSync: 相机有 ${handles.size} 张")
            val reversed = handles.reversed()
            val total = reversed.size

            _uiState.update { it.copy(
                progressText = if (total > 0) "对账 0/$total" else "",
                progressFraction = if (total > 0) 0f else null
            ) }

            var newCount = 0
            var thumbFetched = 0
            var lastProgressEmit = 0L
            // 老照片更新攒批，对账结束一次性 upsertAll 避免高频 Flow emit
            val toUpdate = mutableListOf<PhotoMetaEntity>()
            for ((index, handle) in reversed.withIndex()) {
                app.monitor.running.first { !it }
                if (!isConnected) {
                    Log.d(TAG, "runSync: 已断开 at $index")
                    break
                }
                val info = app.monitor.galleryRequest { app.activeClient.value.getInfo(handle) } ?: continue
                if (info.filename.isBlank() || info.size <= 0) continue

                val existing = dao.findByNameSize(info.filename, info.size)
                if (existing == null) {
                    // 新照片：立即 upsert（让 UI 看到列表增长），再拉缩略图
                    dao.upsert(PhotoMetaEntity(
                        filename = info.filename,
                        sizeBytes = info.size,
                        currentHandle = handle,
                        exifTimeMillis = info.captureDateMillis,
                        cachedThumbPath = null,
                        downloadedUri = null,
                        firstSeenAt = runStartTs,
                        lastSyncedAt = runStartTs,
                        inCameraNow = true
                    ))
                    app.monitor.galleryRequest { thumbs.getThumb(handle, info.filename, info.size) }  // 内部落盘 + dao.updateThumbPath → Flow 再推一次
                    newCount++
                    thumbFetched++
                } else {
                    // 老照片：攒批，对账末尾一次性 upsertAll
                    // 老缓存补 exifTimeMillis：Room 还没有但本次解析出 CaptureDate → 用 PTP 解析值补全
                    val patchedExifTime = existing.exifTimeMillis ?: info.captureDateMillis
                    toUpdate.add(existing.copy(
                        currentHandle = handle,
                        exifTimeMillis = patchedExifTime,
                        lastSyncedAt = runStartTs,
                        inCameraNow = true
                    ))
                    // 缩略图缺失就立即补（不攒批，立即让 UI 看到）
                    val needFetch = existing.cachedThumbPath == null ||
                        !File(existing.cachedThumbPath).exists()
                    if (needFetch) {
                        app.monitor.galleryRequest { thumbs.getThumb(handle, info.filename, info.size) }
                        thumbFetched++
                    }
                }

                val done = index + 1
                val nowTs = System.currentTimeMillis()
                // 进度节流：最后一张必发，中间至多每 PROGRESS_EMIT_INTERVAL_MS 一次。
                // 否则 500 张照片就是 500 次 _uiState.update + 500 次 ProgressBanner AnimatedContent 动画。
                if (done == total || nowTs - lastProgressEmit >= PROGRESS_EMIT_INTERVAL_MS) {
                    _uiState.update { it.copy(
                        progressText = "对账 $done/$total  (${info.filename})",
                        progressFraction = done.toFloat() / total
                    ) }
                    lastProgressEmit = nowTs
                }

                if (done % 20 == 0) {
                    Log.d(TAG, "runSync: 进度 $done/$total, 新增 $newCount, 拉缩略图 $thumbFetched")
                }
            }

            // 批量更新老照片：一次 Flow emit
            if (toUpdate.isNotEmpty()) {
                dao.upsertAll(toUpdate)
            }
            // 标记本次未出现的（last_synced_at < runStartTs）为 off-camera
            dao.markOffCameraStaleAfter(runStartTs)

            val summary = when {
                newCount > 0 && thumbFetched > newCount ->
                    "对账完成: 新增 $newCount 张, 拉缩略图 $thumbFetched 张"
                newCount > 0 -> "对账完成: 新增 $newCount 张"
                thumbFetched > 0 -> "对账完成: 补拉缩略图 $thumbFetched 张"
                else -> "对账完成: 无变化"
            }
            Log.d(TAG, "runSync: $summary")
            _uiState.update { it.copy(
                isLoading = false,
                progressText = summary,
                progressFraction = null
            ) }
        } catch (e: Exception) {
            Log.e(TAG, "runSync: 异常", e)
            _uiState.update { it.copy(
                isLoading = false,
                errorMessage = e.message ?: e.javaClass.simpleName,
                progressText = "",
                progressFraction = null
            ) }
        }
    }

    fun disconnect() {
        app.activeClient.value.disconnect()
    }

    fun setColumnCount(n: Int, fromDataStore: Boolean = false) {
        val clamped = when {
            n <= 3 -> 3
            n <= 5 -> 5
            else -> 7
        }
        if (clamped == _uiState.value.columnCount) return
        _uiState.value = _uiState.value.copy(columnCount = clamped)
        thumbTargetPx = (app.resources.displayMetrics.widthPixels / clamped).coerceAtLeast(MIN_THUMB_TARGET_PX)
        // DataStore 来源不回写，避免循环（其实有上面的相等守卫也能拦，但显式更清晰）
        if (!fromDataStore) {
            viewModelScope.launch { app.settingsRepository.setGridColumns(clamped) }
        }
    }

    fun enterSelection(initialHandle: Int) {
        _uiState.value = _uiState.value.copy(
            selectionMode = true,
            selectedHandles = persistentSetOf(initialHandle)
        )
    }

    fun toggleSelection(handle: Int) {
        val current = _uiState.value.selectedHandles
        val next = if (handle in current) current.remove(handle) else current.add(handle)
        if (next.isEmpty()) {
            exitSelection()
        } else {
            _uiState.value = _uiState.value.copy(selectedHandles = next)
        }
    }

    fun selectAll() {
        val all = _uiState.value.photos.map { it.handle }.toPersistentSet()
        _uiState.value = _uiState.value.copy(
            selectionMode = true,
            selectedHandles = all
        )
    }

    fun exitSelection() {
        _uiState.value = _uiState.value.copy(
            selectionMode = false,
            selectedHandles = persistentSetOf()
        )
    }

    /**
     * 批量下载当前已选照片。已下载（Room 有 downloadedUri 且 URI 还存在）的自动跳过。
     * 下载期间 selectionMode 保持，方便用户看到选中状态；完成后退出多选。
     */
    fun downloadSelected() {
        val selected = _uiState.value.selectedHandles
        if (selected.isEmpty()) {
            _uiState.update { it.copy(transientMessage = "未选中任何照片") }
            return
        }
        val items = _uiState.value.photos
            .filter { it.handle in selected && it.info.filename.isNotBlank() && it.info.size > 0 }
            .map { Triple(it.handle, it.info.filename, it.info.size) }
        if (items.isEmpty()) {
            _uiState.update { it.copy(transientMessage = "选中的照片信息缺失，请刷新后重试") }
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(
                downloadingText = "下载 0/${items.size}",
                downloadingFraction = 0f
            ) }
            Log.d(TAG, "downloadSelected: 开始 total=${items.size}")
            try {
                val summary = downloader.downloadBatch(items) { done, total, current, _ ->
                    _uiState.update { it.copy(
                        downloadingText = "下载 $done/$total  ($current)",
                        downloadingFraction = done.toFloat() / total
                    ) }
                }
                val msg = buildString {
                    append("下载完成: 成功 ${summary.success}")
                    if (summary.skipped > 0) append("  跳过 ${summary.skipped}")
                    if (summary.failed > 0) append("  失败 ${summary.failed}")
                    if (summary.gpsTagged > 0) append("  GPS ${summary.gpsTagged}")
                }
                Log.d(TAG, "downloadSelected: $msg, failed=${summary.failedFilenames}")
                _uiState.update { it.copy(
                    downloadingText = "",
                    downloadingFraction = null,
                    transientMessage = msg,
                    selectionMode = false,
                    selectedHandles = persistentSetOf()
                ) }
            } catch (e: Exception) {
                Log.e(TAG, "downloadSelected: 异常", e)
                _uiState.update { it.copy(
                    downloadingText = "",
                    downloadingFraction = null,
                    transientMessage = "下载异常: ${e.message ?: e.javaClass.simpleName}"
                ) }
            }
        }
    }

    fun consumeTransientMessage() {
        _uiState.update { it.copy(transientMessage = null) }
    }

    private fun entityKey(filename: String, sizeBytes: Long): String = "${filename}_$sizeBytes"

    companion object {
        private const val TAG = "GalleryViewModel"
        private const val THUMB_FLUSH_BATCH_SIZE = 20
        private const val THUMB_FLUSH_INTERVAL_MS = 200L
        private const val PROGRESS_EMIT_INTERVAL_MS = 150L
        // 列表可见 ~18 张 + 上下预取 ~60 张，3× 缓冲
        private const val MAX_CACHED_BITMAPS = 200
        // 缩略图采样目标下限：避免极端窄屏或 columnCount 异常导致解码到几像素
        private const val MIN_THUMB_TARGET_PX = 100
    }
}
