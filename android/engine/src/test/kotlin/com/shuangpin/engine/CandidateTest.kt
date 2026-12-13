package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * 候选栏装配的测试。
 *
 * 候选的**顺序**就是用户看到的优先级，装配逻辑放在引擎层就是为了它可测、
 * 可复用——端侧模型评估用的候选池也是这份（`Candidates.build`）。
 *
 * 顺序：**整句 → 整串命中 → 分出来的词 → 长词扩展 → 单字**。
 */
class CandidateTest {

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

    private lateinit var session: InputSession

    @Before
    fun newSession() {
        session = InputSession(engine)
    }

    /** 打一串双拼键位，得到一个会话。 */
    private fun type(code: String) {
        for (ch in code) session.pressKey(ch.toString())
    }

    /** 打一串音节（自动编成双拼键位）——纠错用例都是按音节写的。 */
    private fun typeSyllables(vararg syllables: String) {
        for (syl in syllables) {
            val code = engine.encode(syl)
            for (ch in code) session.pressKey(ch.toString())
        }
    }

    @Test
    fun `单音节先给单字不给连写词`() {
        // 词库按连写建索引：「西安」的键也是 "xian"，和单音节 xian 撞了。
        // 单音节输入时第一候选必须是单字（用户反馈「打 xian 显示西安」）；
        // 想打「西安」应该打两个音节（xi + an）。
        typeSyllables("xian")
        val cands = Candidates.build(engine, session)
        assertTrue("应该有候选", cands.isNotEmpty())
        assertEquals("第一候选应该是单字「先」", "先", cands.first().text)
        assertEquals("第一候选只能是一个字", 1, cands.first().text.length)
        // 「西安」作为词候选仍然留着（用户还能挑），但不能占第一条
        val idx = cands.indexOfFirst { it.text == "西安" }
        assertTrue("「西安」应该还在候选里（排在单字后面）", idx > 0)
    }

    @Test
    fun `空会话没有候选`() {
        assertTrue(Candidates.build(engine, session).isEmpty())
    }

    @Test
    fun `整句排在最前`() {
        type("nihc")   // ni + hao = 你好
        val cands = Candidates.build(engine, session)
        assertTrue("应该有候选", cands.isNotEmpty())
        assertEquals("整句候选排第一", CandidateKind.SENTENCE, cands.first().kind)
        assertEquals("整句就是「你好」", "你好", cands.first().text)
    }

    @Test
    fun `单字按音节分组排且组号不倒退`() {
        type("nihc")
        val cands = Candidates.build(engine, session)
        val chars = cands.filter { it.kind == CandidateKind.CHAR }
        assertTrue("应该有单字候选", chars.isNotEmpty())
        // 单字候选现在**跟着分组走**：一组一段，从前往后排
        // （用户反馈「滑动选词要从前面选起」）。
        // 组号不能倒退——倒退了就说明又翻回前面那组了。
        val groups = chars.map { it.group }
        assertTrue("单字候选应该属于某个分组：$groups", groups.all { it >= 0 })
        for (i in 1 until groups.size) {
            assertTrue(
                "分组号不能倒退：$groups",
                groups[i] >= groups[i - 1],
            )
        }
    }

    @Test
    fun `分组候选紧跟在整句后面`() {
        type("nihc")
        val cands = Candidates.build(engine, session)
        val sentenceIdx = cands.indexOfFirst { it.kind == CandidateKind.SENTENCE }
        val groupIdx = cands.indexOfFirst { it.kind == CandidateKind.GROUP }
        assertTrue("应该有分组候选", groupIdx >= 0)
        assertTrue(
            "分组候选应紧跟在整句后面：${cands.map { it.kind }}",
            groupIdx > sentenceIdx,
        )
    }

    @Test
    fun `分组里词排在字前面`() {
        type("nihc")
        val cands = Candidates.build(engine, session)
        val groupIdx = cands.indexOfFirst { it.kind == CandidateKind.GROUP }
        val charIdx = cands.indexOfFirst { it.kind == CandidateKind.CHAR }
        assertTrue("应该有分组候选", groupIdx >= 0)
        assertTrue(
            "组内词应排在字前面：${cands.map { it.kind }}",
            groupIdx < charIdx,
        )
    }

    @Test
    fun `长词扩展排在分组候选之后`() {
        type("nihc")
        val cands = Candidates.build(engine, session)
        val extIdx = cands.indexOfFirst { it.kind == CandidateKind.EXTENSION }
        val groupIdx = cands.indexOfFirst { it.kind == CandidateKind.GROUP }
        if (extIdx >= 0) {
            assertTrue("扩展候选应排在分组候选之后", extIdx > groupIdx)
            assertTrue("nihao 应能扩展出长词", cands[extIdx].text.startsWith("你好"))
        }
    }

    @Test
    fun `候选不重复`() {
        type("nihc")
        val cands = Candidates.build(engine, session)
        assertEquals("候选不应重复", cands.size, cands.map { it.text }.distinct().size)
    }

    @Test
    fun `扩展数量有上限`() {
        type("nihc")
        val cands = Candidates.build(engine, session)
        val ext = cands.count { it.kind == CandidateKind.EXTENSION }
        assertTrue("扩展不该超过上限，实际 $ext", ext <= Candidates.MAX_EXTENSION)
    }

    @Test
    fun `单字数量有上限`() {
        type("nihc")
        val cands = Candidates.build(engine, session)
        val chars = cands.count { it.kind == CandidateKind.CHAR }
        assertTrue("单字不该超过上限，实际 $chars", chars <= Candidates.MAX_CHAR)
    }

    @Test
    fun `单字限流后常用字仍在前面`() {
        type("nihc")
        val cands = Candidates.build(engine, session)
        val chars = cands.filter { it.kind == CandidateKind.CHAR }.map { it.text }
        assertTrue("单字候选不该为空", chars.isNotEmpty())
        // 第一个单字应该是**第一个音节**最高频的字
        // （分组从前往后排，不再是「最后一个音节的字优先」）
        val first = engine.candidateCharList("ni").first().toString()
        assertEquals("第一个单字应是最高频的字", first, chars.first())
    }

    @Test
    fun `备选整句排在主整句之后且等长`() {
        // woxiangchifan = 我想吃饭 / 我想吃翻，两条等长整句
        type("woxl iifj".replace(" ", ""))
        val cands = Candidates.build(engine, session)
        assertEquals("主整句排第一", CandidateKind.SENTENCE, cands.first().kind)
        val alts = cands.filter { it.kind == CandidateKind.SENTENCE_ALT }
        assertTrue("应该给得出备选整句", alts.isNotEmpty())
        for (alt in alts) {
            assertEquals("备选整句应与主整句等长", cands.first().text.length, alt.text.length)
        }
        // 备选不能和主候选重复
        assertEquals("备选不该与主候选重复", cands.size, cands.map { it.text }.distinct().size)
    }

    // ---------------------------------------------------------------
    // 自动纠错：条件置顶
    // ---------------------------------------------------------------

    @Test
    fun `错打成词库里没有的东西时纠错候选排第一`() {
        // 「仙人抚我顶」打成了「xianrifuwoding」——
        // 错打的那串在词库里根本没有命中，纠错候选理应顶到最前。
        typeSyllables("xian", "ri", "fu", "wo", "ding")
        val cands = Candidates.build(engine, session, includeCorrections = true)
        assertTrue("应该有候选", cands.isNotEmpty())
        assertEquals("纠错候选该排第一", CandidateKind.CORRECTION, cands.first().kind)
        assertEquals("第一条就是「仙人抚我顶」", "仙人抚我顶", cands.first().text)
    }

    @Test
    fun `精确命中是常用词时纠错候选不顶上去`() {
        // 「丝线」(57 分) 是常用词 → 用户多半就是故意打的 → 精确命中照旧在前
        // （57 ≥ HOIST_MAX_SCORE=50，差 7 分，门槛改动也不会翻盘）
        typeSyllables("si", "xian")
        val cands = Candidates.build(engine, session, includeCorrections = true)
        assertEquals("精确命中该排第一", "丝线", cands.first().text)
        assertTrue("精确命中要带 exact 标记", cands.first().exact)
        val corr = cands.firstOrNull { it.kind == CandidateKind.CORRECTION }
        assertTrue("纠错候选也该在候选栏里", corr != null)
        assertEquals("纠错候选是「实现」", "实现", corr!!.text)
        assertTrue("纠错候选排在精确命中后面", cands.indexOf(corr) > 0)
    }

    @Test
    fun `精确命中是冷门词时纠错候选顶上去`() {
        // 「可耐」(27 分) 是冷门词 → 更可能是「可来」打错出来的
        typeSyllables("ke", "nai")
        val cands = Candidates.build(engine, session, includeCorrections = true)
        assertEquals("纠错候选该顶到第一", CandidateKind.CORRECTION, cands.first().kind)
        assertEquals("第一条就是「可来」", "可来", cands.first().text)
        // 置顶只是换次序，**不删候选**：原精确命中还在栏里
        assertTrue(
            "原精确命中不该被丢掉，实际 ${cands.map { it.text }}",
            cands.any { it.text == "可耐" },
        )
    }

    // ---------------------------------------------------------------
    // 云端消歧：把候选提到前面
    // ---------------------------------------------------------------

    @Test
    fun `优先词被提到最前面`() {
        val items = listOf(
            Candidate("甲", CandidateKind.WORD),
            Candidate("乙", CandidateKind.WORD),
            Candidate("丙", CandidateKind.WORD),
        )
        val out = Candidates.promote(listOf("丙", "甲"), items)
        assertEquals("丙", out[0].text)
        assertEquals("甲", out[1].text)
        assertEquals("乙", out[2].text)
    }

    @Test
    fun `池子外的词不进候选`() {
        val items = listOf(
            Candidate("甲", CandidateKind.WORD),
            Candidate("乙", CandidateKind.WORD),
        )
        // 云端要是发了池子外的词，直接丢掉，绝不能塞进候选栏
        val out = Candidates.promote(listOf("丙", "乙"), items)
        assertEquals("不该出现池子外的词", 2, out.size)
        assertEquals("乙", out[0].text)
        assertEquals("甲", out[1].text)
    }

    @Test
    fun `被提升的候选标上标记且类别不变`() {
        val items = listOf(
            Candidate("甲", CandidateKind.WORD),
            Candidate("乙", CandidateKind.CHAR),
        )
        val out = Candidates.promote(listOf("乙"), items)
        assertTrue("被提升的应该有标记", out.first().promoted)
        assertEquals("类别不能变", CandidateKind.CHAR, out.first().kind)
        assertTrue("没被提升的没有标记", !out[1].promoted)
    }

    @Test
    fun `没有优先词时原样返回`() {
        val items = listOf(Candidate("甲", CandidateKind.WORD))
        assertEquals(items, Candidates.promote(emptyList(), items))
        assertEquals(items, Candidates.promote(listOf("不存在"), items))
    }

    @Test
    fun `按一次零声母单韵母键即显示单字候选且可继续接第二键`() {
        session.pressKey("a")
        assertEquals("a", session.tentativeZeroSyllable)
        val cands = Candidates.build(engine, session)
        assertTrue("按一次 a 就应显示单字候选", cands.isNotEmpty())
        assertEquals("第一候选应为「啊」", "啊", cands.first().text)
        assertTrue("单字候选中应包含「阿」", cands.any { it.text == "阿" && it.pinyin == "a" && it.consumed == 1 })

        // 继续按 n 应顺畅切到 an（「安」等）
        assertTrue(session.pressKey("n"))
        assertEquals(null, session.tentativeZeroSyllable)
        assertEquals("an", session.pinyin)
        val anCands = Candidates.build(engine, session)
        assertTrue("接按 n 后应切到 an 候选", anCands.any { it.text == "安" })

        // 普通声母只按一下时应给出该声母下的高频字词联想，且不算零声母单韵母
        val s2 = InputSession(engine)
        s2.pressKey("b")
        assertEquals(null, s2.tentativeZeroSyllable)
        assertEquals("b", s2.tentativeInitial)
        val bCands = Candidates.build(engine, s2)
        assertTrue("按下声母 b 应能联想候选", bCands.isNotEmpty())
        assertTrue("b 的候选中应包含高频单字「不」", bCands.any { it.text == "不" })
    }

    @Test
    fun `单按声母和句末声母均能联想对应候选词`() {
        // 1. 只按 k：应包含声母 k 的高频字和词（如「看」「可以」「看见」）
        val sk = InputSession(engine)
        sk.pressKey("k")
        assertEquals("k", sk.tentativeInitial)
        val kCands = Candidates.build(engine, sk)
        assertTrue("按下 k 后应有候选", kCands.isNotEmpty())
        assertTrue("按下 k 后应能看到「看见」", kCands.any { it.text == "看见" })
        assertTrue("按下 k 后应能看到「可以」", kCands.any { it.text == "可以" })

        // 2. 输入 kan + j (k j j)：候选区应包含「看见」，且排在最前
        val skanj = InputSession(engine)
        for (c in "kjj") skanj.pressKey(c.toString())
        assertEquals("kan", skanj.pinyin)
        assertEquals("j", skanj.tentativeInitial)
        val kanjCands = Candidates.build(engine, skanj)
        assertTrue("kanj 候选不应为空", kanjCands.isNotEmpty())
        assertEquals("kanj 第一候选应为「看见」", "看见", kanjCands.first().text)

        // 3. 长句末尾：wo + kan + j (w o k j j) -> 应联想出「我看见」
        val swokanj = InputSession(engine)
        for (c in "wokjj") swokanj.pressKey(c.toString())
        val wokanjCands = Candidates.build(engine, swokanj)
        assertTrue("wokanj 候选应包含「我看见」", wokanjCands.any { it.text == "我看见" })

        // 4. 声母 z 不得串音混入 zh 词条（如「中国」「知道」）
        val sz = InputSession(engine)
        sz.pressKey("z")
        val zCands = Candidates.build(engine, sz)
        assertTrue("z 候选不应为空", zCands.isNotEmpty())
        assertTrue("z 不应混入「中国」", zCands.none { it.text == "中国" || it.text == "知道" })
    }

    @Test
    fun `整句末尾或中间按零声母单韵母键时也显示完整候选并可上屏`() {
        // 先输入 "wo men shi da" (w o m f u i d a)，再按一次 e
        type("womfuidae")
        assertEquals(InputStage.FINAL, session.stage)
        assertEquals("e", session.tentativeZeroSyllable)
        assertEquals("womenshidae", session.effectivePinyin)
        assertEquals(listOf("wo", "men", "shi", "da", "e"), session.effectiveSyllables)

        val cands = Candidates.build(engine, session)
        assertTrue("候选应包含末尾 e 对应的字", cands.isNotEmpty())
        val firstSentence = cands.first { it.kind == CandidateKind.SENTENCE }.text
        assertTrue("整句候选应包含前四字「我们是大」且长度为5：$firstSentence", firstSentence.startsWith("我们是大") && firstSentence.length == 5)
        assertTrue("末尾单字候选中应有「饿」", cands.any { it.kind == CandidateKind.CHAR && it.pinyin == "e" && it.text == "饿" })

        // 若再按 n（e -> en），应顺畅切到 en
        val sNext = InputSession(engine)
        for (c in "womfuidaen") sNext.pressKey(c.toString())
        assertEquals(null, sNext.tentativeZeroSyllable)
        assertEquals("womenshidaen", sNext.effectivePinyin)

        // 若不按第二键直接 commitTop，应整句上屏（5字）
        val sCommit = InputSession(engine)
        for (c in "womfuidae") sCommit.pressKey(c.toString())
        val top = sCommit.commitTop()
        assertTrue("直接上屏应包含5个字，实际=$top", top != null && top.startsWith("我们是大") && top.length == 5)
        assertEquals(InputStage.INITIAL, sCommit.stage)
        assertTrue(sCommit.effectivePending.isEmpty())

        // 点选前面分组「我们」(consumed=2) 时，后面的 "shidae" 与待定 e 应继续保留
        val sPrefix = InputSession(engine)
        for (c in "womfuidae") sPrefix.pressKey(c.toString())
        sPrefix.commitPrefix("我们", 2)
        assertEquals("shidae", sPrefix.effectivePinyin)
        assertEquals("e", sPrefix.tentativeZeroSyllable)

        // 点选覆盖到末尾「鹅」(consumed=5) 时，整个会话应清空
        sPrefix.commitPrefix("是大鹅", 3)
        assertEquals("", sPrefix.effectivePinyin)
        assertEquals(InputStage.INITIAL, sPrefix.stage)
    }
}
