package com.ikunbridge.app.data.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.location.Location
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.ikunbridge.app.data.db.PhotoMetaDao
import com.ikunbridge.app.data.exif.GpsExifWriter
import com.ikunbridge.app.data.location.LocationProvider
import com.ikunbridge.app.data.settings.AppSettings
import com.ikunbridge.app.data.settings.SettingsRepository
import com.ikunbridge.app.ptp.CameraClient
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * 照片下载仓库：PTP 拉原图 → 写盘（MediaStore 或 SAF）→ 回写 Room.downloaded_uri。
 *
 * 单张走 [downloadOne]，批量走 [downloadBatch]（一次性读 settings，循环复用）。
 * 判重基于 Room.downloaded_uri，URI 失效（用户删了文件）会自动重下。
 */
class DownloadRepository(
    private val context: Context,
    private val clientFlow: StateFlow<CameraClient>,
    private val dao: PhotoMetaDao,
    private val settings: SettingsRepository,
    private val location: LocationProvider
) {

    sealed class Result {
        data class Success(val uri: Uri) : Result()
        data class Skipped(val reason: String) : Result()
        data class Failed(val reason: String) : Result()
    }

    data class BatchSummary(
        val total: Int,
        val success: Int,
        val skipped: Int,
        val failed: Int,
        val gpsTagged: Int,
        val failedFilenames: List<String>
    )

    // Monitor originals stay byte-for-byte intact, including camera EXIF.
    internal suspend fun saveCapture(client: CameraClient, handle: Int, filename: String,
        size: Long, progress: (Int, Int) -> Unit): Result = withContext(Dispatchers.IO) {
        download(handle, filename, size, settings.settings.first(), null, false, progress, client)
    }

    suspend fun downloadOne(
        handle: Int,
        filename: String,
        sizeBytes: Long,
        force: Boolean = false,
        progress: ((Int, Int) -> Unit)? = null
    ): Result = withContext(Dispatchers.IO) {
        val current = settings.settings.first()
        // 单张下载也尝试一次定位（开了 GPS 标记开关时）
        val loc = if (current.gpsTagging) location.getCurrentLocation() else null
        download(handle, filename, sizeBytes, current, loc, force, progress)
    }

    suspend fun downloadBatch(
        items: List<Triple<Int, String, Long>>,
        force: Boolean = false,
        onProgress: suspend (done: Int, total: Int, current: String, lastResult: Result) -> Unit
    ): BatchSummary = withContext(Dispatchers.IO) {
        val total = items.size
        val current = settings.settings.first()
        // 批量一次性获取定位，循环复用，避免每张都拉一次 GPS（要好几秒）
        val loc = if (current.gpsTagging) location.getCurrentLocation() else null
        if (current.gpsTagging) {
            Log.d(TAG, "批量下载定位结果: ${loc?.let { "${it.latitude},${it.longitude} (${it.provider})" } ?: "null"}")
        }
        var success = 0
        var skipped = 0
        var failed = 0
        var gpsTagged = 0
        val failedNames = mutableListOf<String>()
        items.forEachIndexed { index, (handle, filename, sizeBytes) ->
            val r = download(handle, filename, sizeBytes, current, loc, force)
            when (r) {
                is Result.Success -> {
                    success++
                    if (loc != null && current.gpsTagging) {
                        if (GpsExifWriter.writeToUri(context, r.uri, loc)) gpsTagged++
                    }
                }
                is Result.Skipped -> skipped++
                is Result.Failed -> {
                    failed++
                    failedNames += filename
                }
            }
            onProgress(index + 1, total, filename, r)
        }
        BatchSummary(total, success, skipped, failed, gpsTagged, failedNames)
    }

    private suspend fun download(
        handle: Int,
        filename: String,
        sizeBytes: Long,
        appSettings: AppSettings,
        location: Location?,
        force: Boolean,
        progress: ((Int, Int) -> Unit)? = null,
        source: CameraClient? = null
    ): Result {
        if (filename.isBlank() || sizeBytes <= 0) {
            return Result.Failed("缺少文件名或大小")
        }

        val existing = dao.findByNameSize(filename, sizeBytes)
        if (!force && existing?.downloadedUri != null) {
            val uri = runCatching { Uri.parse(existing.downloadedUri) }.getOrNull()
            if (uri != null && uriStillValid(uri)) {
                return Result.Skipped("已下载")
            }
            // URI 失效（被外部删除）→ 清掉记录，往下走重新下
            runCatching { dao.updateDownloadedUri(filename, sizeBytes, "") }
        }

        // Room 之外的二次判重：磁盘上同名同尺寸文件已存在（卸载重装后 Room 空，但磁盘文件还在）
        if (!force) {
            val foundUri = if (!appSettings.downloadTreeUri.isNullOrBlank()) {
                runCatching { findInSaf(filename, sizeBytes, Uri.parse(appSettings.downloadTreeUri)) }
                    .onFailure { Log.w(TAG, "SAF 查重失败 $filename: ${it.message}") }
                    .getOrNull()
            } else {
                findInMediaStore(filename, sizeBytes)
            }
            if (foundUri != null) {
                Log.d(TAG, "磁盘已有 $filename ($sizeBytes B)，恢复 Room 记录")
                runCatching { dao.updateDownloadedUri(filename, sizeBytes, foundUri.toString()) }
                return Result.Skipped("已存在")
            }
        }

        val bytes = (source ?: clientFlow.value).getObject(handle, progress) ?: return Result.Failed("PTP 拉取失败")
        if (bytes.size.toLong() != sizeBytes) {
            return Result.Failed("原图大小不符 (${bytes.size}/$sizeBytes 字节)，未保存")
        }

        val resultUri = runCatching {
            val treeUriStr = appSettings.downloadTreeUri
            if (!treeUriStr.isNullOrBlank()) {
                writeToSaf(filename, bytes, Uri.parse(treeUriStr))
            } else {
                writeToMediaStore(filename, bytes)
            }
        }.onFailure { Log.w(TAG, "写盘失败 $filename: ${it.message}", it) }
            .getOrNull() ?: return Result.Failed("写盘失败")

        // GPS EXIF：单张走这里写（批量走 downloadBatch 里统一写以便统计 gpsTagged）
        if (location != null && appSettings.gpsTagging) {
            GpsExifWriter.writeToUri(context, resultUri, location)
        }

        runCatching { dao.updateDownloadedUri(filename, sizeBytes, resultUri.toString()) }
            .onFailure { Log.w(TAG, "Room 回写失败 $filename: ${it.message}") }

        return Result.Success(resultUri)
    }

    private fun uriStillValid(uri: Uri): Boolean = runCatching {
        context.contentResolver.openInputStream(uri)?.use { true } ?: false
    }.getOrDefault(false)

    /**
     * MediaStore 中查找 Pictures/IkunBridge/{filename} 且 size 完全匹配的文件。
     * 用于卸载重装后 Room 空但磁盘文件还在的恢复路径。
     *
     * 重要：卸载后 owner_package_name 被设为 NULL，MediaProvider 的 AccessChecker
     * 会自动加 WHERE owner_package_name IN (调用方包名)，过滤掉孤儿记录。
     * 必须申请并获得 READ_MEDIA_IMAGES 权限才能查到这些孤儿文件。
     */
    private fun findInMediaStore(filename: String, sizeBytes: Long): Uri? = runCatching {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.SIZE)
        // RELATIVE_PATH 实际存储会有尾斜杠（"Pictures/IkunBridge/"），但写入时可能两种格式都见过，兼容
        val targetPath = "${Environment.DIRECTORY_PICTURES}/IkunBridge"
        val selection = "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND (" +
            "${MediaStore.Images.Media.RELATIVE_PATH} = ? OR " +
            "${MediaStore.Images.Media.RELATIVE_PATH} = ?)"
        val args = arrayOf(filename, targetPath, "$targetPath/")
        context.contentResolver.query(collection, projection, selection, args, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val size = c.getLong(1)
                if (size == sizeBytes) {
                    return@runCatching ContentUris.withAppendedId(collection, id)
                }
            }
        }
        null
    }.onFailure { Log.w(TAG, "MediaStore 查重失败 $filename: ${it.message}") }.getOrNull()

    /**
     * SAF 树下查找同名同尺寸文件。findFile 是 O(N) 遍历，单次下载可接受。
     */
    private fun findInSaf(filename: String, sizeBytes: Long, treeUri: Uri): Uri? {
        val tree = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        val match = tree.findFile(filename) ?: return null
        return if (match.length() == sizeBytes) match.uri else null
    }

    private fun writeToMediaStore(filename: String, bytes: ByteArray): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/IkunBridge")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore.insert 返回 null")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("openOutputStream null")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        return uri
    }

    private fun writeToSaf(filename: String, bytes: ByteArray, treeUri: Uri): Uri {
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IllegalStateException("DocumentFile.fromTreeUri 返回 null")
        if (!tree.canWrite()) throw IllegalStateException("SAF 目录无写权限，请重新选择")
        val doc = tree.createFile("image/jpeg", filename)
            ?: throw IllegalStateException("createFile 返回 null")
        try {
            context.contentResolver.openOutputStream(doc.uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("openOutputStream null")
        } catch (t: Throwable) {
            runCatching { doc.delete() }
            throw t
        }
        return doc.uri
    }

    companion object {
        private const val TAG = "DownloadRepo"
    }
}
