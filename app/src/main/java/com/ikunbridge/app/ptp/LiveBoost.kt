package com.ikunbridge.app.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.delay

/** Only the two UINT8 enums observed on Z 30. Scope this object to one camera connection. */
class LiveBoost internal constructor(
    private val descriptor: suspend (Int) -> ByteArray,
    private val recall: () -> Map<Int, Int>? = { null },
    private val save: (Map<Int, Int>?) -> Boolean = { true },
    private val write: suspend (Int, Int) -> Int
) {
    private var targets = mapOf(PtpIp.PROP_LV_SIZE to 3, PtpIp.PROP_LV_COMPRESSION to 5)

    internal fun withCompression(level: Int, size: Int = 3): LiveBoost {
        require(size in 2..3 && level in 0..5 && !dirty && originals.isEmpty())
        targets = mapOf(PtpIp.PROP_LV_SIZE to size, PtpIp.PROP_LV_COMPRESSION to level)
        return this
    }

    private val originals = linkedMapOf<Int, Int>()
    private var dirty = false

    private suspend fun snapshot(): Map<Int, Int> = targets.mapValues { (prop, target) ->
        val data = descriptor(prop)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun byte() = b.get().toInt() and 255
        fun word() = b.short.toInt() and 65535
        if (data.size < 10 || word() != prop || word() != 2 || byte() != 1)
            throw PtpException("0x${prop.toString(16)} 未确认可写 UINT8")
        byte() // factory
        val value = byte()
        if (byte() != 2 || word() != b.remaining()) throw PtpException("属性枚举格式不符")
        val allowed = List(b.remaining()) { byte() }
        if (value !in allowed || target !in allowed || value !in valid(prop))
            throw PtpException("0x${prop.toString(16)} 档位不匹配")
        value
    }

    private suspend fun set(prop: Int, value: Int) {
        var rc = write(prop, value)
        repeat(2) {
            if (rc == 0x2019) {
                delay(120)
                rc = write(prop, value)
            }
        }
        if (rc != PtpIp.RC_OK) throw PtpException("0x${prop.toString(16)} 设置 $value 失败 0x${rc.toString(16)}")
    }

    internal suspend fun applyMax(): String {
        val initial = snapshot()
        val pending = recall()
        if (pending != null) {
            if (pending.keys != targets.keys || pending.any { (prop, value) ->
                    value !in valid(prop) || (initial[prop] != value && initial[prop] != targets[prop])
                }) throw PtpException("上次异常断开后档位已变化，请使用原档检查相机")
            originals.putAll(pending)
            dirty = true
        } else {
            originals.putAll(initial)
            if (initial != targets && !save(originals)) throw PtpException("无法保存取景原值，未修改相机")
        }
        for ((prop, value) in targets) {
            if (initial[prop] == value) continue
            dirty = true
            set(prop, value)
        }
        val current = snapshot()
        if (current != targets) throw PtpException("取景档位回读不符，${label(current)}")
        return "原值 ${label(originals)} → ${label(current)}"
    }

    internal suspend fun verify(): String {
        val values = snapshot()
        return "取景中 ${label(values)}" + if (values == targets) " ✓" else "（相机已调整）"
    }

    internal suspend fun restore(): String? {
        if (!dirty) return null
        val before = runCatching { snapshot() }.getOrNull()
        for ((prop, value) in originals.entries.reversed()) {
            if (before?.get(prop) != value) runCatching { set(prop, value) }
        }
        val ok = runCatching { snapshot() == originals }.getOrDefault(false)
        if (ok) save(null)
        dirty = !ok
        return if (ok) "已恢复 ${label(originals)}" else "未确认恢复，请检查相机；原值 ${label(originals)}"
    }

    companion object {
        private fun label(values: Map<Int, Int>) =
            "尺寸 ${values[PtpIp.PROP_LV_SIZE]} · 画质 ${values[PtpIp.PROP_LV_COMPRESSION]}"
        private fun valid(prop: Int) = when (prop) {
            PtpIp.PROP_LV_SIZE -> 1..3
            PtpIp.PROP_LV_COMPRESSION -> 0..5
            else -> IntRange.EMPTY
        }
        internal fun valueBytes(prop: Int, value: Int): ByteArray {
            require(value in valid(prop))
            return byteArrayOf(value.toByte())
        }
        internal fun packet(prop: Int, value: Int, tid: Int): ByteArray {
            return ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(13).putShort(2).putShort(PtpIp.OP_SetDevicePropValue.toShort())
                .putInt(tid).put(valueBytes(prop, value)).array()
        }
    }
}
