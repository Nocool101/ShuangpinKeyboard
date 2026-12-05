package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * **单字偏好接到候选栏**的测试。
 *
 * 守的是两件事：
 * 1. 挑过的单字真的排到了候选栏单字段的最前面；
 * 2. **默认首字**还是词库原来那一个——整句垫底、前缀补齐都靠它，
 *    它跟着偏好变，整句候选就会全跑偏。
 */
class CharPreferenceEngineTest {

    companion object {
        private lateinit var data: ImeData

        @BeforeClass
        @JvmStatic
        fun load() {
            data = TestData.data
        }
    }

    /** 内存版偏好：单测不需要碰文件。 */
    private class MemPref : CharPreference {
        private val map = HashMap<String, MutableList<String>>()

        override fun learn(syllable: String, ch: String) {
            if (syllable.isEmpty() || ch.length != 1) return
            val list = map.getOrPut(syllable) { mutableListOf() }
            list.remove(ch)
            list.add(0, ch)   // 最近选的排前面
        }

        override fun lookup(syllable: String): List<String> = map[syllable].orEmpty()

        override val size: Int
            get() = map.size

        override fun all(): List<CharEntry> = emptyList()

        override fun clear() {
            map.clear()
        }
    }

    private fun type(engine: PinyinEngine, syllable: String): InputSession {
        val session = InputSession(engine)
        for (ch in engine.encode(syllable)) session.pressKey(ch.toString())
        return session
    }

    private fun typeAll(engine: PinyinEngine, vararg syllables: String): InputSession {
        val session = InputSession(engine)
        for (syl in syllables) {
            for (ch in engine.encode(syl)) session.pressKey(ch.toString())
        }
        return session
    }

    @Test
    fun `没有偏好时跟词库顺序完全一致`() {
        val engine = TestData.engine()
        engine.charPreference = null
        val base = engine.candidateCharList("guo")
        assertEquals(base, engine.candidateCharListPreferred("guo"))
    }

    @Test
    fun `偏好只上浮、不删字也不改字`() {
        val engine = TestData.engine()
        val base = engine.candidateCharList("guo")
        val target = base[3]
        val pref = MemPref()
        pref.learn("guo", target)
        engine.charPreference = pref

        val hoisted = engine.candidateCharListPreferred("guo")
        assertEquals("第一个是挑过的那个字", target, hoisted.first())
        assertEquals("字数不变", base.size, hoisted.size)
        assertEquals("内容不变（只是顺序）", base.toSet(), hoisted.toSet())
    }

    @Test
    fun `挑过的字真的排到候选栏单字段最前`() {
        val engine = TestData.engine()
        val base = engine.candidateCharList("guo")
        val target = base[3]
        val pref = MemPref()
        pref.learn("guo", target)
        engine.charPreference = pref

        val session = type(engine, "guo")
        val chars = Candidates.build(engine, session).filter { it.kind == CandidateKind.CHAR }
        assertTrue("应该有单字候选", chars.isNotEmpty())
        assertEquals("挑过的字排第一", target, chars.first().text)
        assertEquals("这个单字带着它自己的音节", "guo", chars.first().pinyin)
    }

    @Test
    fun `单音节输入时偏好字直接排第一`() {
        // 单音节的「整句」就是词库首字，它会占住第一条；
        // 偏好字必须能越过它，否则用户还是得滑一格。
        val engine = TestData.engine()
        val base = engine.candidateCharList("guo")
        val target = base[3]
        val pref = MemPref()
        pref.learn("guo", target)
        engine.charPreference = pref

        val items = Candidates.build(engine, type(engine, "guo"))
        assertTrue("应该有候选", items.isNotEmpty())
        assertEquals("偏好字应该是第一条", target, items.first().text)
        assertEquals("它带着自己的音节", "guo", items.first().pinyin)
    }

    @Test
    fun `最近选的两个字按时间倒序排最前`() {
        // 用户要求：第一个是上次选的，第二个是上上次选的
        val engine = TestData.engine()
        val pref = MemPref()
        pref.learn("guo", "果")     // 早
        pref.learn("guo", "国")     // 最近
        engine.charPreference = pref

        val items = Candidates.build(engine, type(engine, "guo"))
        assertEquals("国", items[0].text)
        assertEquals("果", items[1].text)
    }

    @Test
    fun `多音节的整句不受单字偏好影响`() {
        // 「ni hao」→「你好」。给 hao 设偏好，整句不能跟着变。
        val engine = TestData.engine()
        val baseHao = engine.candidateCharList("hao")
        val pref = MemPref()
        pref.learn("hao", baseHao[2])
        engine.charPreference = pref

        val items = Candidates.build(engine, typeAll(engine, "ni", "hao"))
        assertTrue("应该有候选", items.isNotEmpty())
        assertEquals("整句还是「你好」", "你好", items.first().text)
    }

    @Test
    fun `偏好字不在这个音节的候选里就不影响顺序`() {
        val engine = TestData.engine()
        val base = engine.candidateCharList("guo")
        val pref = MemPref()
        // 私用区字符，词库里不可能有
        pref.learn("guo", "\uE000")
        engine.charPreference = pref
        assertEquals(base, engine.candidateCharListPreferred("guo"))
    }

    @Test
    fun `默认首字还是词库原来那个`() {
        // 这条最关键：`candidateCharList` 是「默认首字」的来源
        //（整句垫底、前缀补齐、分组切分都读它的第一个）。
        // 它要是跟着偏好变了，用户挑过一次生僻字之后整句候选就全跑偏。
        val engine = TestData.engine()
        val base = engine.candidateCharList("guo")
        val pref = MemPref()
        pref.learn("guo", base[3])
        engine.charPreference = pref
        assertEquals(base, engine.candidateCharList("guo"))
    }
}
