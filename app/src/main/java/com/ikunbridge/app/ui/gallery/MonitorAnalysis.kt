package com.ikunbridge.app.ui.gallery

import kotlin.math.abs

internal class MonitorAnalysis {
    private var luma = IntArray(0)
    fun process(pixels: IntArray, w: Int, h: Int, peak: Int, zebra: Int, histogram: Boolean): IntArray? {
        val n = w * h
        if (luma.size < n) luma = IntArray(n)
        val bins = if (histogram) IntArray(64) else null
        val y = luma
        for (i in 0 until n) {
            val p = pixels[i]
            val v = (54 * ((p shr 16) and 255) + 183 * ((p shr 8) and 255) + 19 * (p and 255) + 128) shr 8
            y[i] = v
            if (bins != null) bins[v shr 2]++
        }
        if (peak == 0 && zebra == 0) return bins
        for (row in 0 until h) {
            for (col in 0 until w) {
                val i = row * w + col
                if (zebra > 0 && y[i] >= zebra) {
                    if (((row + col) and 15) < 7) pixels[i] = 0xff202020.toInt()
                } else if (peak > 0 && row > 0 && row < h-1 && col > 0 && col < w-1) {
                    // Local high-frequency contrast; a hard edge is a cue, not a focus measurement.
                    val response = abs(4 * y[i] - y[i-1] - y[i+1] - y[i-w] - y[i+w])
                    if (response >= peak) pixels[i] = 0xffff3030.toInt()
                }
            }
        }
        return bins
    }
}
