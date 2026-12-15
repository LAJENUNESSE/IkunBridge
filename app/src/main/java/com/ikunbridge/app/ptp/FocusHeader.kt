package com.ikunbridge.app.ptp

// Nikon live-view headers are big-endian. PTP command words remain little-endian.
internal data class FocusHeader(val width: Int, val height: Int, val w: Int, val h: Int,
    val cx: Int, val cy: Int, val driving: Boolean, val state: Int) {
    fun point(u: Float, v: Float): Pair<Int, Int> {
        require(u in 0f..1f && v in 0f..1f)
        return (cx + (u - .5f) * w).toInt().coerceIn(0, width - 1) to
            (cy + (v - .5f) * h).toInt().coerceIn(0, height - 1)
    }

    companion object {
        fun parse(data: ByteArray, jpegOffset: Int, extended: Boolean): FocusHeader? {
            if (jpegOffset !in 50..data.size) return null
            fun word(i: Int) = ((data[i].toInt() and 255) shl 8) or (data[i+1].toInt() and 255)
            val base = if (extended) 16 else 12
            val width = word(base)
            val height = word(base+2)
            val w = word(base+4)
            val h = word(base+6)
            val cx = word(base+8)
            val cy = word(base+10)
            if (width !in 160..16384 || height !in 90..16384 ||
                w !in 1..width || h !in 1..height ||
                cx !in w/2..(width-w/2) || cy !in h/2..(height-h/2)) return null
            val drive = data[if (extended) 41 else 38].toInt()
            val state = data[if (extended) 42 else 48].toInt()
            return FocusHeader(width, height, w, h, cx, cy, drive == 1, state)
        }
    }
}

internal class FocusEvidence(private val initial: Int) {
    private var changed = false
    private var last = 0
    private var count = 0
    // Ignore a retained MATCH from the previous operation and transient states.
    private var previousJpeg = -1L
    fun observe(header: FocusHeader, jpeg: Long): Int {
        if (header.driving || header.state != initial) changed = true
        val now = if (header.driving) 0 else header.state
        if (now != last) count = 0
        if (jpeg != previousJpeg) count++
        previousJpeg = jpeg
        last = now
        return if (changed && now in 1..2 && count >= 2) now else 0
    }
}
