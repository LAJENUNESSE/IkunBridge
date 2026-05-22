package com.ikunbridge.app.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * 用 inJustDecodeBounds 两遍解码：第一遍量原尺寸算 inSampleSize（2 的幂），第二遍正式解码到合适大小。
 *
 * 列表缩略图传 preferRgb565=true（半倍内存）；详情大图传 false（保 ARGB_8888 不损质量）。
 * reqWidthPx/reqHeightPx 为目标像素，超过任一维度即停止继续降采样。
 *
 * 字节为空、原图维度异常返回 null。
 */
fun decodeSampledBitmap(
    bytes: ByteArray,
    reqWidthPx: Int,
    reqHeightPx: Int,
    preferRgb565: Boolean = false
): Bitmap? {
    if (bytes.isEmpty() || reqWidthPx <= 0 || reqHeightPx <= 0) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val w = bounds.outWidth
    val h = bounds.outHeight
    if (w <= 0 || h <= 0) return null

    var inSample = 1
    while (w / (inSample * 2) >= reqWidthPx && h / (inSample * 2) >= reqHeightPx) {
        inSample *= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = inSample
        inPreferredConfig = if (preferRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}
