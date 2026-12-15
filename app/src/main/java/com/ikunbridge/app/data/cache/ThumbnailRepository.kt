package com.ikunbridge.app.data.cache

import android.content.Context
import android.util.Log
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import com.ikunbridge.app.data.db.PhotoMetaDao
import com.ikunbridge.app.ptp.CameraClient
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 缩略图两层缓存：
 *   L1 内存 LRU（容量 100，~1MB 内存）→ L2 磁盘 cacheDir/thumbs → PTP 拉取 → 落 L2 + L1 + 写 Room
 *
 * key 用 (filename, sizeBytes) 组合，不用 handle —— handle 在相机重启/换卡后会重排。
 *
 * 0x2010 NO_THUMBNAIL_PRESENT 由 [CameraClient.getThumb] 自然返回 null，调用方收到 null 即用占位图。
 */
class ThumbnailRepository(
    context: Context,
    private val clientFlow: StateFlow<CameraClient>,
    private val dao: PhotoMetaDao,
    private val scope: CoroutineScope
) {
    private val l1: LruCache<String, ByteArray> = LruCache(L1_CAPACITY)
    private val thumbDir: File = File(context.cacheDir, "thumbs").apply { mkdirs() }

    /**
     * 返回缩略图 JPEG 字节，命中任一层缓存即返回，否则发 PTP 请求。
     * 失败返回 null（相机说没缩略图、解码失败、IO 异常等）。
     */
    suspend fun getThumb(handle: Int, filename: String, sizeBytes: Long): ByteArray? =
        withContext(Dispatchers.IO) {
            if (filename.isBlank() || sizeBytes <= 0) {
                // 不够 key 用，直接走 PTP，不落缓存（避免 ".jpg" / "_0.jpg" 这种垃圾文件）
                return@withContext clientFlow.value.getThumb(handle)
            }
            val key = cacheKey(filename, sizeBytes)

            l1.get(key)?.let { return@withContext it }

            val file = File(thumbDir, "$key.jpg")
            if (file.exists() && file.length() > 0) {
                runCatching { file.readBytes() }.getOrNull()?.let { bytes ->
                    l1.put(key, bytes)
                    return@withContext bytes
                }
            }

            val fetched = clientFlow.value.getThumb(handle) ?: return@withContext null
            if (fetched.isEmpty()) return@withContext null

            // 网络字节立即 L1.put 让上层早 decode；落盘 / Room 写 / EXIF 解析转异步 fire-and-forget。
            // 异步失败仅 Log.w，下次冷启动 L2 miss 会重拉一次 PTP。
            l1.put(key, fetched)
            scope.launch {
                runCatching { file.writeBytes(fetched) }
                    .onFailure { Log.w(TAG, "thumb 落盘失败 $key: ${it.message}") }
                runCatching { dao.updateThumbPath(filename, sizeBytes, file.absolutePath) }
                    .onFailure { Log.w(TAG, "thumb 路径写 Room 失败 $key: ${it.message}") }
                // 顺手从缩略图字节读 EXIF 拍摄时间作为降级写入：
                // 主路径是 ObjectInfo.captureDateMillis（由 GalleryViewModel 入库时写入）。
                // 只有 Room 中 exif_time_millis 仍为 NULL 时才补，避免覆盖更可靠的 PTP CaptureDate。
                readExifTimeMillis(fetched)?.let { ts ->
                    runCatching { dao.updateExifTimeIfNull(filename, sizeBytes, ts) }
                        .onFailure { Log.w(TAG, "exif 时间写 Room 失败 $key: ${it.message}") }
                }
            }
            fetched
        }

    /** 仅查缓存，不发 PTP。用于"先快速渲染历史"的场景。 */
    suspend fun peekCached(filename: String, sizeBytes: Long): ByteArray? =
        withContext(Dispatchers.IO) {
            if (filename.isBlank() || sizeBytes <= 0) return@withContext null
            val key = cacheKey(filename, sizeBytes)
            l1.get(key)?.let { return@withContext it }
            val file = File(thumbDir, "$key.jpg")
            if (file.exists() && file.length() > 0) {
                runCatching { file.readBytes() }.getOrNull()?.also { bytes ->
                    l1.put(key, bytes)
                    // 老缓存补 exifTimeMillis：仅当 Room 仍为 NULL 时才补（降级路径，不覆盖 CaptureDate）
                    readExifTimeMillis(bytes)?.let { ts ->
                        runCatching { dao.updateExifTimeIfNull(filename, sizeBytes, ts) }
                    }
                }
            } else null
        }

    fun clearAll() {
        l1.evictAll()
        thumbDir.listFiles()?.forEach { it.delete() }
    }

    private fun cacheKey(filename: String, sizeBytes: Long): String {
        val sanitized = filename.replace(NON_SAFE_CHARS, "_")
        return "${sanitized}_$sizeBytes"
    }

    /**
     * 从 JPEG 字节读 EXIF DateTimeOriginal，转 Unix millis。失败返回 null。
     * EXIF 时间无时区信息，按设备 local time 解析。
     */
    private fun readExifTimeMillis(bytes: ByteArray): Long? = runCatching {
        val exif = ExifInterface(ByteArrayInputStream(bytes))
        val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            ?: return@runCatching null
        // EXIF 格式 "yyyy:MM:dd HH:mm:ss"
        val sdf = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
        sdf.timeZone = TimeZone.getDefault()
        sdf.parse(raw)?.time
    }.getOrNull()

    companion object {
        private const val TAG = "ThumbRepo"
        private const val L1_CAPACITY = 100
        private val NON_SAFE_CHARS = Regex("[^A-Za-z0-9._-]")
    }
}
