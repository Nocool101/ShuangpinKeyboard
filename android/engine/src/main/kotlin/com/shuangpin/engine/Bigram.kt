package com.shuangpin.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * 紧凑型本地 n-gram（词边界搭配）存储。
 *
 * 将离线裁剪后的常见中文搭配编码为有序 `LongArray`：
 * - 高 55 位（bit 8..62，bit 63 恒为 0）：搭配串的 55 位 SplitMix64 哈希
 * - 低 8 位（bit 0..7）：量化对数得分（1..255；0 表示未命中）
 *
 * 特点：
 * - 零堆分配查询：直接按切片哈希并二分检索 `LongArray`
 * - 内存紧凑：50 万条约 4.0 MB，75 万条约 6.0 MB，无 String 对象开销
 * - 纯 JVM 实现，不依赖 Android SDK
 */
class BigramStore private constructor(
    private val entries: LongArray,
) {
    val size: Int get() = entries.size

    fun isEmpty(): Boolean = entries.isEmpty()

    /** 查询拼接串 `a[aStart..aEnd) + b[bStart..bEnd)` 的量化搭配分（未命中返回 0）。 */
    fun lookupByte(
        a: CharSequence,
        aStart: Int,
        aEnd: Int,
        b: CharSequence,
        bStart: Int,
        bEnd: Int,
    ): Int {
        if (entries.isEmpty()) return 0
        val target = hash55(a, aStart, aEnd, b, bStart, bEnd)
        var lo = 0
        var hi = entries.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val key = entries[mid] ushr 8
            when {
                key < target -> lo = mid + 1
                key > target -> hi = mid - 1
                else -> return (entries[mid] and 0xFFL).toInt()
            }
        }
        return 0
    }

    /** 查询单个完整键的量化搭配分（未命中返回 0）。 */
    fun lookupByte(key: CharSequence): Int =
        lookupByte(key, 0, key.length, "", 0, 0)

    /**
     * 计算「上文 [prevText] → 当前词 [word]」的本地搭配加分（用于句解码和跨词选词）。
     *
     * 为避免多字词被单字高频巧合劫持（如「智能」误中「之」），对长度 ≥ 2 的词要求至少匹配
     * 2 字前缀；对上文按最长上下文优先（3 → 2 → 1 字）查表并给予长度加权。
     */
    fun collocationBoost(
        prevText: String,
        word: String,
        isEnd: Boolean = false,
        weight: Double = DEFAULT_WEIGHT,
        lengthBonus: Double = DEFAULT_LENGTH_BONUS,
    ): Double {
        if (entries.isEmpty() || word.isEmpty()) return 0.0
        val useBos = prevText.isEmpty()
        val prevLen = if (useBos) 1 else min(MAX_CONTEXT_CHARS, prevText.length)
        val prevBase = if (useBos) 0 else prevText.length - prevLen
        val prevSrc: CharSequence = if (useBos) BOS_MARKER else prevText

        val wMax = min(MAX_WORD_CHARS, word.length)
        val wMin = if (word.length == 1) 1 else min(2, word.length)

        var best = 0.0
        for (cLen in prevLen downTo 1) {
            val cStart = prevBase + (prevLen - cLen)
            val isBosSlice = useBos && cLen == 1
            if (isBosSlice && word.length > 2) continue
            for (wLen in wMax downTo wMin) {
                if (isBosSlice && wLen > 2) continue
                val q = lookupByte(prevSrc, cStart, prevBase + prevLen, word, 0, wLen)
                if (q > 0) {
                    val s = (q / SCORE_SCALE) + (cLen + wLen - 2) * lengthBonus
                    if (s > best) best = s
                }
            }
            if (best > 0.0) break
        }

        var boost = best * weight
        if (isEnd) {
            val eos = lookupByte(word, word.length - 1, word.length, EOS_MARKER, 0, 1)
            if (eos > 0) {
                boost += (eos / SCORE_SCALE) * weight * EOS_FACTOR
            }
        }
        return boost
    }

    /** 序列化为 `SHPBIG01` 二进制格式。 */
    fun toBytes(): ByteArray {
        val out = ByteArray(HEADER_BYTES + entries.size * 8)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (b in MAGIC) buf.put(b)
        buf.putInt(entries.size)
        buf.putInt(0)
        for (e in entries) buf.putLong(e)
        return out
    }

    companion object {
        val EMPTY = BigramStore(LongArray(0))

        private val MAGIC = byteArrayOf(
            'S'.code.toByte(), 'H'.code.toByte(), 'P'.code.toByte(), 'B'.code.toByte(),
            'I'.code.toByte(), 'G'.code.toByte(), '0'.code.toByte(), '1'.code.toByte(),
        )
        private const val HEADER_BYTES = 16
        private const val BOS_MARKER = "$"
        private const val EOS_MARKER = "$"

        const val MAX_CONTEXT_CHARS = 3
        const val MAX_WORD_CHARS = 3
        const val SCORE_SCALE = 16.0
        const val DEFAULT_WEIGHT = 2.0
        const val DEFAULT_LENGTH_BONUS = 6.5
        const val EOS_FACTOR = 0.0

        // SplitMix64 / MurmurHash3 fmix64 常量（需与 tools/import_bigram.mjs 严格一致）
        private const val MIX_PRIME = -7046029254386353131L      // 0x9E3779B97F4A7C15
        private const val FMIX_C1 = -4658895280553007687L        // 0xBF58476D1CE4E5B9
        private const val FMIX_C2 = -7723592293110705685L        // 0x94D049BB133111EB

        /** 计算拼接串 `a[aStart..aEnd) + b[bStart..bEnd)` 的 55 位非负哈希。 */
        fun hash55(
            a: CharSequence,
            aStart: Int,
            aEnd: Int,
            b: CharSequence,
            bStart: Int,
            bEnd: Int,
        ): Long {
            var h = MIX_PRIME
            for (i in aStart until aEnd) {
                h = (h xor a[i].code.toLong()) * MIX_PRIME
            }
            for (i in bStart until bEnd) {
                h = (h xor b[i].code.toLong()) * MIX_PRIME
            }
            h = h xor (h ushr 30)
            h *= FMIX_C1
            h = h xor (h ushr 27)
            h *= FMIX_C2
            h = h xor (h ushr 31)
            return h ushr 9
        }

        /** 从 `SHPBIG01` 二进制字节流解析（损坏或格式不匹配时抛错）。 */
        fun fromBytes(bytes: ByteArray): BigramStore {
            require(bytes.size >= HEADER_BYTES) { "Bigram 文件过小：${bytes.size}" }
            for (i in MAGIC.indices) {
                require(bytes[i] == MAGIC[i]) { "Bigram 文件魔数无效" }
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(8)
            val count = buf.int
            buf.int // flags（预留）
            require(count >= 0 && bytes.size == HEADER_BYTES + count * 8) {
                "Bigram 文件长度不匹配：count=$count, bytes=${bytes.size}"
            }
            val entries = LongArray(count)
            for (i in 0 until count) {
                entries[i] = buf.long
            }
            return BigramStore(entries)
        }

        /** 从内存键值对构建 [BigramStore]（分数会钳制到 `1..255`，主要用于单测与离线构建）。 */
        fun fromMap(map: Map<String, Int>): BigramStore {
            if (map.isEmpty()) return EMPTY
            val raw = LongArray(map.size)
            var idx = 0
            for ((k, v) in map) {
                val h = hash55(k, 0, k.length, "", 0, 0)
                val q = v.coerceIn(1, 255).toLong()
                raw[idx++] = (h shl 8) or q
            }
            raw.sort()
            // 去重保护：极小概率哈希冲突时保留高分
            var write = 0
            for (read in raw.indices) {
                val entry = raw[read]
                if (write > 0 && (raw[write - 1] ushr 8) == (entry ushr 8)) {
                    if ((entry and 0xFFL) > (raw[write - 1] and 0xFFL)) {
                        raw[write - 1] = entry
                    }
                } else {
                    raw[write++] = entry
                }
            }
            val deduped = if (write == raw.size) raw else raw.copyOf(write)
            return BigramStore(deduped)
        }
    }
}
