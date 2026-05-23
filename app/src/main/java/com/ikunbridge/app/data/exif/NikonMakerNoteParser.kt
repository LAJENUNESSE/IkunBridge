package com.ikunbridge.app.data.exif

/**
 * 从 JPEG 字节流解析 Nikon MakerNote 总快门数。
 *
 * 算法与 Python 端 z30_ptp.parse_nikon_shutter_count 完全一致：
 *   JPEG → APP1 (FFE1) → "Exif\0\0" → TIFF header
 *     → IFD0 找 ExifIFD (0x8769)
 *     → ExifIFD 找 MakerNote (0x927C, UNDEFINED)
 *     → "Nikon\0" + version(2) + padding(2) + 内嵌 TIFF header
 *     → 内嵌 IFD0 找 TotalShutterReleases (0x00A7, LONG, cnt=1)
 *
 * 系统自带 androidx.exifinterface 无法读取 MakerNote 内层 tag，所以纯字节手解。
 * 256 KB 头部足够（Z30 实测）。
 */
object NikonMakerNoteParser {

    fun parseShutterCount(jpeg: ByteArray): Int? {
        if (jpeg.size < 4 || u8(jpeg, 0) != 0xFF || u8(jpeg, 1) != 0xD8) return null

        // 1. 找 APP1 + "Exif\0\0"
        var i = 2
        var tiff = -1
        while (i + 4 < jpeg.size) {
            if (u8(jpeg, i) != 0xFF) return null
            val marker = u8(jpeg, i + 1)
            if (marker == 0xD9 || marker == 0xDA) return null  // EOI / SOS
            val segLen = (u8(jpeg, i + 2) shl 8) or u8(jpeg, i + 3)
            if (marker == 0xE1 && i + 10 <= jpeg.size &&
                jpeg[i + 4] == 'E'.code.toByte() &&
                jpeg[i + 5] == 'x'.code.toByte() &&
                jpeg[i + 6] == 'i'.code.toByte() &&
                jpeg[i + 7] == 'f'.code.toByte() &&
                jpeg[i + 8] == 0.toByte() &&
                jpeg[i + 9] == 0.toByte()
            ) {
                tiff = i + 10
                break
            }
            i += 2 + segLen
        }
        if (tiff < 0 || tiff + 8 > jpeg.size) return null

        // 2. TIFF header
        val be = when {
            jpeg[tiff] == 'I'.code.toByte() && jpeg[tiff + 1] == 'I'.code.toByte() -> false
            jpeg[tiff] == 'M'.code.toByte() && jpeg[tiff + 1] == 'M'.code.toByte() -> true
            else -> return null
        }
        if (readU16(jpeg, tiff + 2, be) != 0x002A) return null
        val ifd0Off = readU32(jpeg, tiff + 4, be)

        // 3. IFD0 → ExifIFD (0x8769)
        val exifTag = findTag(jpeg, tiff, ifd0Off, 0x8769, be) ?: return null
        val exifIfdOff = readU32(jpeg, exifTag.valueOffset, be)

        // 4. ExifIFD → MakerNote (0x927C)
        val mnTag = findTag(jpeg, tiff, exifIfdOff, 0x927C, be) ?: return null
        // UNDEFINED 数据：cnt > 4 时 value 字段是相对 TIFF 起点的偏移
        val mnDataOff = if (mnTag.count > 4) readU32(jpeg, mnTag.valueOffset, be)
                        else (mnTag.valueOffset - tiff)
        val mnStart = tiff + mnDataOff
        if (mnStart + 18 > jpeg.size) return null
        if (jpeg[mnStart] != 'N'.code.toByte() ||
            jpeg[mnStart + 1] != 'i'.code.toByte() ||
            jpeg[mnStart + 2] != 'k'.code.toByte() ||
            jpeg[mnStart + 3] != 'o'.code.toByte() ||
            jpeg[mnStart + 4] != 'n'.code.toByte() ||
            jpeg[mnStart + 5] != 0.toByte()
        ) return null

        // 5. 内嵌 TIFF
        val innerTiff = mnStart + 10
        val ibe = when {
            jpeg[innerTiff] == 'I'.code.toByte() && jpeg[innerTiff + 1] == 'I'.code.toByte() -> false
            jpeg[innerTiff] == 'M'.code.toByte() && jpeg[innerTiff + 1] == 'M'.code.toByte() -> true
            else -> return null
        }
        if (readU16(jpeg, innerTiff + 2, ibe) != 0x002A) return null
        val innerIfd0Off = readU32(jpeg, innerTiff + 4, ibe)

        // 6. 内嵌 IFD0 找 TotalShutterReleases (0x00A7, LONG)
        val shutterTag = findTag(jpeg, innerTiff, innerIfd0Off, 0x00A7, ibe) ?: return null
        return readU32(jpeg, shutterTag.valueOffset, ibe)
    }

    private data class IfdEntry(val type: Int, val count: Int, val valueOffset: Int)

    private fun findTag(b: ByteArray, base: Int, off: Int, wantTag: Int, big: Boolean): IfdEntry? {
        if (base + off + 2 > b.size) return null
        val n = readU16(b, base + off, big)
        for (k in 0 until n) {
            val eo = base + off + 2 + k * 12
            if (eo + 12 > b.size) return null
            val tag = readU16(b, eo, big)
            if (tag == wantTag) {
                return IfdEntry(
                    type = readU16(b, eo + 2, big),
                    count = readU32(b, eo + 4, big),
                    valueOffset = eo + 8
                )
            }
        }
        return null
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF

    private fun readU16(b: ByteArray, off: Int, big: Boolean): Int {
        val a = u8(b, off)
        val c = u8(b, off + 1)
        return if (big) (a shl 8) or c else (c shl 8) or a
    }

    private fun readU32(b: ByteArray, off: Int, big: Boolean): Int {
        val a = u8(b, off)
        val c = u8(b, off + 1)
        val d = u8(b, off + 2)
        val e = u8(b, off + 3)
        return if (big) (a shl 24) or (c shl 16) or (d shl 8) or e
               else (e shl 24) or (d shl 16) or (c shl 8) or a
    }
}
