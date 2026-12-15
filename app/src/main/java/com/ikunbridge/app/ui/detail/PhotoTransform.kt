package com.ikunbridge.app.ui.detail

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize

internal data class PhotoTransform(val scale: Float = 1f, val shift: Offset = Offset.Zero) {
    fun change(view: IntSize, image: IntSize, anchor: Offset, pan: Offset, factor: Float): PhotoTransform {
        val next = (scale * factor).coerceIn(1f, 4f)
        if (next <= 1.01f) return PhotoTransform()
        val fit = minOf(view.width.toFloat()/image.width, view.height.toFloat()/image.height)
        fun axis(length: Int, pixels: Int, position: Float, old: Float, delta: Float): Float {
            val limit = ((pixels * fit * next - length) / 2f).coerceAtLeast(0f)
            val center = position - length / 2f
            return (center + (old - center) * next / scale + delta).coerceIn(-limit, limit)
        }
        return PhotoTransform(next, Offset(
            axis(view.width, image.width, anchor.x, shift.x, pan.x),
            axis(view.height, image.height, anchor.y, shift.y, pan.y)
        ))
    }
}
