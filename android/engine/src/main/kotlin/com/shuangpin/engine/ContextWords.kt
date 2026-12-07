package com.shuangpin.engine

/**
 * **本地即时语境纠错**：不等云端，按音节和整句语境直接给出改正版。
 *
 * ## 为什么要有它
 *
 * 云端「随打随纠」要 1~1.5 秒（防抖 + 模型推理）。用户打
 * `daxueshishengmejieqi`，候选栏第一先是本地拼的「大学是生么节气」，
 * 等 1~2 秒才变成「大雪是什么节气」——太慢。
 *
 * 这里用一张**封闭词表**（高频词 + 24 节气）在本地做两件事：
 *
 * 1. **多打/少打字母**：`sheng`（多一个 g）也能认出是 `shen`（什么）；
 * 2. **语境选词**：整句里有「节气」时，把 `daxue` 拼出来的「大学」
 *    换成语境正确的「大雪」。
 *
 * 全部是纯字符串运算，耗时 < 1 ms，在 `renderCandidates` 里每次直接算。
 *
 * ## 匹配规则
 *
 * 词表里每个词都带**逐字拼音**（`parts`），按音节逐字比较：
 *
 * - 每个音节与对应拼音的编辑距离之和 **≤ 1** 才算命中；
 * - 这样「sheng / me → shen / me」能纠（差 1 个字母），
 *   而「shi / sheng / me → wei / shen / me」不会（差 3 个字母，整句会被改坏）。
 *
 * ## 边界
 *
 * - 只在「音节数 == 整句字数」时工作（一个音节一个字），
 *   多字音节（西安 xi'an）对不上就不动；
 * - 只做**同音/近音**替换，不增删字；
 * - 词表是封闭的，没命中就交给云端兜底。
 */
object ContextWords {

    /** 整个词最多容忍一个字母的错误。 */
    private const val MAX_ERRORS = 1

    /**
     * 一个可替换的词。
     *
     * @param word        正确写法
     * @param parts       逐字拼音（`["shen","me"]`）
     * @param contextKeys 需要整句里出现其中任意一个词才启用；空 = 通用词
     */
    private data class Hint(
        val word: String,
        val parts: List<String>,
        val contextKeys: Set<String> = emptySet(),
    )

    /** 通用高频词：错拼（多/少字母）时纠正。 */
    private val COMMON = listOf(
        Hint("什么", listOf("shen", "me")),
        Hint("怎么", listOf("zen", "me")),
        Hint("为什么", listOf("wei", "shen", "me")),
        Hint("什么时候", listOf("shen", "me", "shi", "hou")),
        Hint("知道", listOf("zhi", "dao")),
        Hint("这个", listOf("zhe", "ge")),
        Hint("那个", listOf("na", "ge")),
        Hint("我们", listOf("wo", "men")),
        Hint("他们", listOf("ta", "men")),
        Hint("你们", listOf("ni", "men")),
        Hint("可以", listOf("ke", "yi")),
        Hint("因为", listOf("yin", "wei")),
        Hint("所以", listOf("suo", "yi")),
        Hint("但是", listOf("dan", "shi")),
        Hint("如果", listOf("ru", "guo")),
        Hint("现在", listOf("xian", "zai")),
        Hint("已经", listOf("yi", "jing")),
        Hint("还是", listOf("hai", "shi")),
        Hint("这样", listOf("zhe", "yang")),
        Hint("那样", listOf("na", "yang")),
        Hint("没有", listOf("mei", "you")),
        Hint("一下", listOf("yi", "xia")),
    )

    /** 二十四节气：只在「节气 / 农历」语境下替换。 */
    private val SEASONS = listOf(
        Hint("立春", listOf("li", "chun"), setOf("节气", "农历")),
        Hint("雨水", listOf("yu", "shui"), setOf("节气", "农历")),
        Hint("惊蛰", listOf("jing", "zhe"), setOf("节气", "农历")),
        Hint("春分", listOf("chun", "fen"), setOf("节气", "农历")),
        Hint("清明", listOf("qing", "ming"), setOf("节气", "农历")),
        Hint("谷雨", listOf("gu", "yu"), setOf("节气", "农历")),
        Hint("立夏", listOf("li", "xia"), setOf("节气", "农历")),
        Hint("小满", listOf("xiao", "man"), setOf("节气", "农历")),
        Hint("芒种", listOf("mang", "zhong"), setOf("节气", "农历")),
        Hint("夏至", listOf("xia", "zhi"), setOf("节气", "农历")),
        Hint("小暑", listOf("xiao", "shu"), setOf("节气", "农历")),
        Hint("大暑", listOf("da", "shu"), setOf("节气", "农历")),
        Hint("立秋", listOf("li", "qiu"), setOf("节气", "农历")),
        Hint("处暑", listOf("chu", "shu"), setOf("节气", "农历")),
        Hint("白露", listOf("bai", "lu"), setOf("节气", "农历")),
        Hint("秋分", listOf("qiu", "fen"), setOf("节气", "农历")),
        Hint("寒露", listOf("han", "lu"), setOf("节气", "农历")),
        Hint("霜降", listOf("shuang", "jiang"), setOf("节气", "农历")),
        Hint("立冬", listOf("li", "dong"), setOf("节气", "农历")),
        Hint("小雪", listOf("xiao", "xue"), setOf("节气", "农历")),
        Hint("大雪", listOf("da", "xue"), setOf("节气", "农历")),
        Hint("冬至", listOf("dong", "zhi"), setOf("节气", "农历")),
        Hint("小寒", listOf("xiao", "han"), setOf("节气", "农历")),
        Hint("大寒", listOf("da", "han"), setOf("节气", "农历")),
    )

    /** 长词优先匹配（不然「什么」会先把「什么时候」拆掉）。 */
    private val HINTS: List<Hint> = (SEASONS + COMMON).sortedByDescending { it.word.length }

    /**
     * 给出本地改正版。
     *
     * @param syllables 每个音节的拼音（`da`, `xue`, `shi`, `sheng`…）
     * @param sentence  本地拼出来的整句
     * @param context   整句 + 上文（判断语境用）
     * @return 改正后的整句；没有命中 / 不需要改 → null
     */
    fun fix(syllables: List<String>, sentence: String, context: String): String? {
        if (syllables.isEmpty() || sentence.isEmpty()) return null
        // 一个音节一个字才能对齐；多字音节（西安 xi'an）对不上，交给云端
        if (syllables.size != sentence.length) return null

        var out: String? = null
        var i = 0
        while (i < syllables.size) {
            var matched = false
            for (hint in HINTS) {
                val len = hint.word.length
                if (len <= 1 || hint.parts.size != len) continue
                if (i + len > syllables.size) continue
                // 语境词需要整句里有语境关键词
                if (hint.contextKeys.isNotEmpty() &&
                    hint.contextKeys.none { context.contains(it) }
                ) continue
                // 逐音节比较：整个词最多错一个字母
                var errors = 0
                for (k in 0 until len) {
                    errors += editDistance(syllables[i + k], hint.parts[k])
                    if (errors > MAX_ERRORS) break
                }
                if (errors > MAX_ERRORS) continue
                val base = out ?: sentence
                val current = base.substring(i, i + len)
                if (current == hint.word) continue
                out = base.replaceRange(i, i + len, hint.word)
                i += len
                matched = true
                break
            }
            if (!matched) i++
        }
        if (out == null || out == sentence) return null
        return out
    }

    /** 标准编辑距离（插入 / 删除 / 替换，代价都是 1）。 */
    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        // 长度差太大不用算（最多容忍 1 个错误）
        if (a.length - b.length > MAX_ERRORS || b.length - a.length > MAX_ERRORS) {
            return MAX_ERRORS + 1
        }
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val t = prev
            prev = cur
            cur = t
        }
        return prev[b.length]
    }
}
