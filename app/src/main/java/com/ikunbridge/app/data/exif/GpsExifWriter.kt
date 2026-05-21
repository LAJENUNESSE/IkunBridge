package com.ikunbridge.app.data.exif

import android.content.Context
import android.location.Location
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface

/**
 * 写入 GPS 信息到已下载照片的 EXIF。
 *
 * 用 ExifInterface(FileDescriptor) 对 MediaStore 或 SAF 的 content:// Uri 直接写，
 * 不需要先拷贝到临时文件。注意必须 "rw" 模式打开 fd 才能 saveAttributes()。
 *
 * 行为：
 * - 已有 GPS（latLong != null）→ 不覆盖，返回 false
 * - 写入失败（权限/格式不支持/IO 异常）→ 静默 log，返回 false，不影响下载主流程
 * - 成功 → true
 */
object GpsExifWriter {

    private const val TAG = "GpsExifWriter"

    fun writeToUri(context: Context, uri: Uri, location: Location): Boolean = runCatching {
        context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            if (exif.latLong != null) {
                Log.d(TAG, "$uri 已有 GPS，跳过")
                return@use false
            }
            exif.setGpsInfo(location)
            exif.saveAttributes()
            true
        } ?: false
    }.onFailure { Log.w(TAG, "写 GPS 失败 $uri: ${it.message}") }.getOrDefault(false)
}
