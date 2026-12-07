package com.shuangpin.engine

import java.io.File

/**
 * **纠错记忆**：用户接受过一次的「错 → 对」片段，下次直接用。
 *
 * ## 为什么要它
 *
 * 云端纠错是「一次性」的：上一轮把「开辉」改成「开会」，
 * 用户点了接受，这一轮相同的一段文字又从头问模型——
 * 慢、还要再点一次。任务里的第 4 条要求是
 * 「用户改过一次的人名、术语或常用表达，会成为个性化线索，下次优先给出对应结果」。
 *
 * 这里记的不是整句，而是**改动的那一小段**：
 *
 * ```
 *   纠错前：我今天去公司开辉
 *   纠错后：我今天去公司开会
 *   记下来：开辉 → 开会
 * ```
 *
 * 下一回文本里再出现「开辉」，**不用等云端**，本地直接给出改正版，
 * 而且这条记忆会越来越准（用户不接受就不会被记）。
 *
 * ## 边界
 *
 * - 只记 **2~8 个汉字**的片段：单字替换（的/地/得）太宽泛，
 *   记下来会把本来没问题的句子改坏；太长的片段基本不会重复出现。
 * - 最多 [MAX_ENTRIES] 条，按最近使用淘汰（LinkedHashMap 的顺序）。
 * - 只读文件、写文件都在本地，不联网。
 */
class CorrectionMemory(private val file: File?) {

    /** wrong → right，**插入顺序就是最近使用的顺序**（末尾最新）。 */
    private val map = LinkedHashMap<String, String>()

    init {
        load()
    }

    /** 已记多少条（设置页/诊断用）。 */
    @Synchronized
    fun size(): Int = map.size

    /**
     * 记一条替换。
     *
     * @param wrong 用户原来的写法（必须是 2~8 个汉字）
     * @param right 改正后的写法（长度必须一致——只换字不增删）
     */
    @Synchronized
    fun record(wrong: String, right: String) {
        val w = wrong.trim()
        val r = right.trim()
        if (w.isEmpty() || r.isEmpty()) return
        if (w.length !in MIN_LEN..MAX_LEN) return
        if (r.length != w.length) return
        if (!isCjk(w) || !isCjk(r)) return
        if (w == r) return
        // 重新插到末尾：最近用过的排最后（淘汰时先扔最老的）
        map.remove(w)
        map[w] = r
        trim()
        save()
    }

    /**
     * 用记忆改正一段文字。
     *
     * @return 改过的文本；没有命中任何记忆 / 改完一样 → null
     */
    @Synchronized
    fun apply(text: String): String? {
        if (map.isEmpty() || text.isEmpty()) return null
        var out = text
        var changed = false
        // 长片段优先：「开辉」和「辉」同时命中时，先替换长的那条，
        // 否则短规则会把长规则的上下文拆坏。
        val pairs = map.entries.sortedByDescending { it.key.length }
        for ((wrong, right) in pairs) {
            if (!out.contains(wrong)) continue
            out = out.replace(wrong, right)
            changed = true
            // 命中的那条挪到最近使用的位置
            map.remove(wrong)
            map[wrong] = right
        }
        if (!changed) return null
        trim()
        save()
        return out
    }

    /** 清空记忆（设置页「忘记纠错习惯」用）。 */
    @Synchronized
    fun clear() {
        map.clear()
        save()
    }

    // ------------------------------------------------------------------

    private fun trim() {
        while (map.size > MAX_ENTRIES) {
            val oldest = map.keys.firstOrNull() ?: break
            map.remove(oldest)
        }
    }

    private fun load() {
        val f = file ?: return
        if (!f.exists()) return
        try {
            f.forEachLine(Charsets.UTF_8) { line ->
                val i = line.indexOf('\t')
                if (i <= 0) return@forEachLine
                val w = line.substring(0, i).trim()
                val r = line.substring(i + 1).trim()
                if (w.length in MIN_LEN..MAX_LEN && r.length == w.length &&
                    isCjk(w) && isCjk(r) && w != r
                ) {
                    map[w] = r
                }
            }
        } catch (ignored: Throwable) {
            // 读不出来就当没记过——纠错是加分项，不能因为它挂掉
        }
        trim()
    }

    private fun save() {
        val f = file ?: return
        try {
            f.parentFile?.mkdirs()
            // 先写临时文件再改名：写到一半进程被杀，不能把记忆文件写坏
            val tmp = File(f.absolutePath + ".tmp")
            val sb = StringBuilder()
            for ((w, r) in map) sb.append(w).append('\t').append(r).append('\n')
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        } catch (ignored: Throwable) {
            // 落盘失败只影响「下次还记得」，不影响这一次的纠错
        }
    }

    companion object {
        /** 最短记两个字：单字替换（的/地/得）太宽泛，会把正常句子改坏。 */
        private const val MIN_LEN = 2

        /** 最长八个字：再长基本不会原样重复出现。 */
        private const val MAX_LEN = 8

        /** 最多记多少条。 */
        private const val MAX_ENTRIES = 200

        private fun isCjk(s: String): Boolean =
            s.all { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }

        /**
         * 从「纠错前 / 纠错后」里找出改动片段。
         *
         * 只处理**等长**的换字（这正是纠错提示词允许的唯一操作）。
         * 长度不同说明模型改写了句子——不记，那种结果本身就该被丢。
         *
         * @return 每段 (原文, 改正)，只包含 2 个字以上的连续改动
         */
        fun diff(before: String, after: String): List<Pair<String, String>> {
            if (before.isEmpty() || before.length != after.length) return emptyList()
            val out = ArrayList<Pair<String, String>>(2)
            var i = 0
            while (i < before.length) {
                if (before[i] == after[i]) {
                    i++
                    continue
                }
                val start = i
                while (i < before.length && before[i] != after[i]) i++
                val w = before.substring(start, i)
                val r = after.substring(start, i)
                if (w.length in MIN_LEN..MAX_LEN && isCjk(w) && isCjk(r)) {
                    out += w to r
                }
            }
            return out
        }
    }
}
