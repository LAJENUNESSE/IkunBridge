package com.ikunbridge.app.ui.gallery

/** Zoom is relative to the fitted image. Keep the touched image point under the fingers. */
internal data class MonitorZoom(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    fun change(width: Int, height: Int, cx: Float, cy: Float,
               dx: Float, dy: Float, factor: Float): MonitorZoom {
        val next = (scale * factor).coerceIn(1f, 5f)
        if (next <= 1.01f) return MonitorZoom()
        fun axis(length: Int, center: Float, old: Float, pan: Float): Float {
            val limit = length * (next - 1f) / 2f
            val offset = old * (next / scale) + (center - length / 2f) * (1f - next / scale) + pan
            return offset.coerceIn(-limit, limit)
        }
        return MonitorZoom(next, axis(width, cx, x, dx), axis(height, cy, y, dy))
    }
}
