package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * 整句 N-best 切分的测试。
 *
 * 为什么要有它：原来 [PinyinEngine.segmentWords] 只给一条最优切分，
 * 于是**等长候选几乎总是只有一条**——端侧重排模型没东西可排
 * （实测每条用例的等长候选中位只有 1 个，只有 24.4% 的用例有 2 个以上）。
 *
 * 这里守三条：
 * 1. 第一条必须和原来的最优切分**完全一致**（不许因为改了算法而改变既有行为）
 * 2. 所有备选必须**等长**（长度 = 音节数），否则模型的长度偏置会失效
 * 3. 备选不重复、数量有上限
 */
class SegmentBestTest {

    companion object {
        private lateinit var data: ImeData
        private lateinit var engine: PinyinEngine

        @BeforeClass
        @JvmStatic
        fun load() {
            data = TestData.data
            engine = data.engine("xiaohe")
        }
    }

    private fun syllables(text: String): List<String> =
        text.split(" ").map { it.trim() }.filter { it.isNotEmpty() }

    @Test
    fun `第一条与原来的最优切分一致`() {
        val cases = listOf(
            "wo xiang chi fan",
            "dui shi gu ze ren dan wei",
            "ni hao",
            "zhong guo ren min",
            "shi jian dao di yi ban",
        )
        for (text in cases) {
            val syl = syllables(text)
            val best = engine.segmentWords(syl).joinToString("")
            val alts = engine.segmentSentences(syl, 8)
            assertTrue("$text 应至少给出一条整句", alts.isNotEmpty())
            assertEquals("$text 的第一条备选应等于最优切分", best, alts.first())
        }
    }

    @Test
    fun `所有备选等长`() {
        val cases = listOf(
            "wo xiang chi fan",
            "dui shi gu ze ren dan wei",
            "zhong guo ren min",
        )
        for (text in cases) {
            val syl = syllables(text)
            for (alt in engine.segmentSentences(syl, 8)) {
                assertEquals(
                    "$text 的备选「$alt」长度应等于音节数 ${syl.size}",
                    syl.size,
                    alt.length,
                )
            }
        }
    }

    @Test
    fun `备选不重复且数量有上限`() {
        val syl = syllables("wo xiang chi fan")
        val alts = engine.segmentSentences(syl, 3)
        assertTrue("备选不该超过 limit，实际 ${alts.size}", alts.size <= 3)
        assertEquals("备选不该重复", alts.size, alts.distinct().size)
    }

    @Test
    fun `能给出不止一种切分`() {
        val syl = syllables("wo xiang chi fan")
        val alts = engine.segmentSentences(syl, 8)
        println("wo xiang chi fan -> $alts")
        assertTrue("应该给得出多种切分，实际=$alts", alts.size >= 2)
    }

    @Test
    fun `备选整句能覆盖长句中的同音词变体`() {
        val syl = syllables("zhe shi zhi hui")
        val alts = engine.segmentSentences(syl, 8)
        assertTrue(
            "应包含多个同音词组合供重排模型挑选，实际=$alts",
            alts.any { it.contains("智慧") || it.contains("指挥") } && alts.size >= 3,
        )
    }

    @Test
    fun `单音节不会被双字连写词污染导致整句长度超标`() {
        val syl = syllables("xian ren fu wo ding jie fa shou")
        val sent = engine.segmentWords(syl).joinToString("")
        assertEquals("应为 8 个字且不被 jie->饥饿 撑成 9 个字，实际=$sent", 8, sent.length)
        assertTrue("应包含仙人抚我顶，实际=$sent", sent.startsWith("仙人抚我顶"))
    }

    @Test
    fun `长诗句组合不被端侧重排拆成碎词`() {
        val s = InputSession(engine)
        for (syl in syllables("xian ren fu wo ding jie fa shou chang sheng")) {
            for (ch in engine.encode(syl)) s.pressKey(ch.toString())
        }
        val items = Candidates.build(engine, s)
        val first = items.first()
        assertEquals("仙人抚我顶结发受长生", first.text)
        assertTrue("纯长成语/诗句拼接应标记 exact 保护不被重排拆散", first.exact)
    }

    @Test
    fun `limit 为零时返回空`() {
        val syl = syllables("ni hao")
        assertTrue(engine.segmentSentences(syl, 0).isEmpty())
    }

    @Test
    fun `空音节返回空`() {
        assertTrue(engine.segmentSentences(emptyList(), 5).isEmpty())
    }
}
