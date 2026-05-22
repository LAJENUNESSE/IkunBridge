package com.ikunbridge.app.ui.detail

import android.util.LruCache

/**
 * 详情页相邻图预取缓存：存 JPEG 原字节而非解码后的 Bitmap。
 * 单张 1080p JPEG ~500KB-1MB，8MB 上限可缓存约 8-16 张；
 * 若存 ImageBitmap，1080p 解码后约 8MB/张，同上限只能存 1-2 张。
 *
 * 进程级单例，Pager 翻页时由 Screen 层协程写入，VM.loadPhoto 读出后再 decode。
 * cmdMutex 已串行化 Z30Client 命令，预取协程无需额外锁。
 */
object PreviewByteCache {
    private const val MAX_BYTES = 8 * 1024 * 1024

    private val lru = object : LruCache<Int, ByteArray>(MAX_BYTES) {
        override fun sizeOf(key: Int, value: ByteArray): Int = value.size
    }

    fun get(handle: Int): ByteArray? = lru.get(handle)

    fun put(handle: Int, bytes: ByteArray) {
        lru.put(handle, bytes)
    }

    fun clear() {
        lru.evictAll()
    }
}
