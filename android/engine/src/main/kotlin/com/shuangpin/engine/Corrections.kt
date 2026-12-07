package com.shuangpin.engine

/**
 * **长句纠错**：一整句里错了一个字，把它找出来并纠正。
 *
 * ## 为什么需要它
 *
 * [Typos.corrections] 只纠**整串**：候选词必须和音节数一样长。
 * 一旦打的是一整句（不是词库里的一个词），那条规则**根本不触发**——
 * 这正是「大篇幅打文档错别字特别多」的原因：
 * 打得越长，整串越不可能是词库里的一个词，纠错就越没用。
 *
 * 「今天仙人抚我顶」里把 ren 打成 ri，整串 "jintianxianrifuwoding"
 * 在词库里查无此词 → 老规则给不出任何纠错候选。
 *
 * ## 怎么找
 *
 * 拿**分词结果**当线索：拼音打错的那个词，词库里没有它，
 * DP 只能把它切碎。于是「这一段词」就是错的地方。
 *
 * 例子（分词结果）：
 *
 * ```
 * 今天 | 西安 | 日服 | 我顶        ← 用户实际打出来的（全是词库里的怪词）
 * 今天 | 仙人抚我顶                ← 纠正后
 * ```
 *
 * 窗口取「连续几个词」，总音节数不超过 [MAX_WINDOW]，
 * 拿这一段的拼音去试近音/错键变体（[Typos.corrections]）。
 *
 * ## 怎么防止乱纠
 *
 * 1. 窗口的拼音**本身就是个词** → 用户打对了，不纠；
 * 2. 纠出来的词要在 DP 的打分上**明显更好**（[MARGIN]）——
 *    「日服」「我顶」这种怪词的分本来就低，
 *    换成「仙人抚我顶」才划算；换个同样冷门的词不算数。
 *
 * ## 放在后台跑
 *
 * 这个计算不便宜（要试几十种变体），**不能挡着打字**。
 * 调用方（App 层）应该在输入停下来之后放后台线程跑，
 * 结果回来了再更新候选栏。
 */
object Corrections {

    /** 错误窗口最长几个音节（更长的多半不是词）。 */
    const val MAX_WINDOW = 5

    /**
     * 纠正后的词要比原来「好」这么多分（DP 的打分口径）才认。
     *
     * 门槛定这么高，是因为**词库里全是怪词**：
     * 「日服」「我顶」「西安」都是词库里的词，
     * 打错的那一段往往也能切出几个像模像样的怪词来。
     * 只有当纠正后的词**明显更常用**时，它才是真的纠正。
     */
    const val MARGIN = 60

    /** 低频精确命中词允许近音纠错的分数差门槛。 */
    const val LOW_PHRASE_MARGIN = 20

    /** 最多给出几条纠正后的整句。 */
    const val MAX_RESULTS = 2

    private data class WindowFix(
        val startSyl: Int,
        val endSyl: Int,
        val word: String,
        val gain: Int,
    )

    /**
     * 找出一整句里的错别字。
     *
     * @param engine 引擎（要它的词库、音节表、分词）
     * @param syllables 用户这一轮输入的音节序列
     * @return 纠正后的整句（最多 [MAX_RESULTS] 条）
     */
    fun forSentence(engine: PinyinEngine, syllables: List<String>): List<String> {
        if (syllables.size < 2) return emptyList()
        val spans = engine.segmentWordSpans(syllables)
        if (spans.isEmpty()) return emptyList()

        val fixes = ArrayList<WindowFix>()
        for (w in spans.indices) {
            var count = 0
            for (end in w until spans.size) {
                count += spans[end].count
                if (count > MAX_WINDOW) break
                val window = spans.subList(w, end + 1)
                val syls = window.flatMap { it.syllables }
                if (syls.size < 2) continue
                val key = syls.joinToString("")
                val topPhrase = engine.dictionary.phrases.top(key)
                // 常见词本身打对了，不纠；冷门词（< HOIST_MAX_SCORE）且恰好落在单个跨度上，允许近音组尝试纠错
                if (topPhrase != null &&
                    (topPhrase.score >= Candidates.HOIST_MAX_SCORE || window.size > 1)
                ) {
                    continue
                }
                val corrs = Typos.corrections(engine.dictionary, engine.table, syls)
                if (corrs.isEmpty()) continue
                val before = window.sumOf { it.edgeScore }
                for (corr in corrs) {
                    if (topPhrase != null && corr.tier != Typos.TIER_NEAR) continue
                    val after = corr.score + PinyinEngine.LONG_BONUS * (syls.size - 1) - PinyinEngine.WORD_PENALTY
                    val gain = after - before
                    val need = if (topPhrase != null) LOW_PHRASE_MARGIN else MARGIN
                    if (gain > need) {
                        fixes += WindowFix(
                            startSyl = spans[w].start,
                            endSyl = spans[end].start + spans[end].count,
                            word = corr.word,
                            gain = gain,
                        )
                    }
                }
            }

            // 边界逃逸：错词首音节被前一个多音节伪词吞掉时（如「我们仙人抚我顶」被切为「我 | 门限 | 日服 | 我顶」），
            // 从前一跨度末音节起再试一次纠错窗口。
            if (w > 0 && spans[w - 1].count >= 2 && (spans[w].count == 1 || spans[w].score < 60)) {
                val escapeStart = spans[w].start - 1
                val prevWindowScore = spans[w - 1].edgeScore
                val prefixSpans = if (escapeStart > 0) {
                    engine.segmentWordSpans(syllables.subList(0, escapeStart))
                } else {
                    emptyList()
                }
                val prefixTailScore = prefixSpans.sumOf { it.edgeScore } -
                    spans.take(w - 1).sumOf { it.edgeScore }
                for (end in w until spans.size) {
                    val escapeEnd = spans[end].start + spans[end].count
                    val len = escapeEnd - escapeStart
                    if (len > MAX_WINDOW) break
                    if (len < 2) continue
                    val syls = syllables.subList(escapeStart, escapeEnd)
                    val key = syls.joinToString("")
                    if (engine.dictionary.phrases.top(key) != null) continue
                    val corrs = Typos.corrections(engine.dictionary, engine.table, syls)
                    if (corrs.isEmpty()) continue
                    val before = prevWindowScore + spans.subList(w, end + 1).sumOf { it.edgeScore }
                    for (corr in corrs) {
                        val after = prefixTailScore + corr.score +
                            PinyinEngine.LONG_BONUS * (len - 1) - PinyinEngine.WORD_PENALTY
                        val gain = after - before
                        if (gain > MARGIN) {
                            fixes += WindowFix(escapeStart, escapeEnd, corr.word, gain)
                        }
                    }
                }
            }
        }
        if (fixes.isEmpty()) return emptyList()
        fixes.sortByDescending { it.gain }

        val out = LinkedHashSet<String>()
        val best = fixes.first()
        // 若存在互不重叠的第二处错词窗口，优先给出双窗口联合纠正与单窗口最优纠正
        val second = fixes.firstOrNull { it.endSyl <= best.startSyl || it.startSyl >= best.endSyl }
        if (second != null) {
            val ordered = if (best.startSyl < second.startSyl) listOf(best, second) else listOf(second, best)
            out += assembleSentence(engine, syllables, ordered)
        }
        for (f in fixes) {
            if (out.size >= MAX_RESULTS) break
            out += assembleSentence(engine, syllables, listOf(f))
        }
        return out.toList()
    }

    private fun assembleSentence(
        engine: PinyinEngine,
        syllables: List<String>,
        orderedFixes: List<WindowFix>,
    ): String {
        val sb = StringBuilder()
        var pos = 0
        for (f in orderedFixes) {
            if (f.startSyl > pos) {
                sb.append(engine.segmentWords(syllables.subList(pos, f.startSyl)).joinToString(""))
            }
            sb.append(f.word)
            pos = f.endSyl
        }
        if (pos < syllables.size) {
            sb.append(engine.segmentWords(syllables.subList(pos, syllables.size)).joinToString(""))
        }
        return sb.toString()
    }
}
