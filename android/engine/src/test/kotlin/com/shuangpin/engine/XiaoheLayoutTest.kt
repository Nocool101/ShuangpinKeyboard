package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * **小鹤双拼键盘布局**的测试。
 *
 * 守的是用户提的第一条需求：「把韵母布局换成小鹤双拼键盘布局」。
 *
 * 具体就是：**每个韵母永远在它那个键上**——
 * ao 在 c、ian 在 m、uang 在 l、ing 在 k……
 * 换声母也不动位置（位置记忆绑在键上）。
 *
 * 有歧义的键（r = er/uan/üan，k = ing/uai……）由引擎按声母预先消解，
 * 所以用户按下的一定是对的——见 [FinalLayoutTest] 与引擎里的消歧逻辑。
 */
class XiaoheLayoutTest {

    companion object {
        private lateinit var engine: PinyinEngine

        @BeforeClass
        @JvmStatic
        fun load() {
            engine = TestData.engine()
        }
    }

    /** 标准 QWERTY 三行。韵母位的键就是这套位置，一个都不许挪。 */
    private val rows = listOf(
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
        listOf("z", "x", "c", "v", "b", "n", "m"),
    )

    private val allKeys = rows.flatten().toSet()

    /** 小鹤双拼的标准韵母键位表。 */
    private val expected = mapOf(
        "a" to "a", "o" to "o", "e" to "e", "i" to "i", "u" to "u", "v" to "v",
        "ai" to "d", "ei" to "w", "ao" to "c", "ou" to "z", "iu" to "q", "ie" to "p",
        "ve" to "t", "er" to "r", "an" to "j", "en" to "f", "in" to "b",
        "un" to "y", "vn" to "y", "van" to "r", "ang" to "h", "eng" to "g",
        "ing" to "k", "ong" to "s", "ia" to "x", "ua" to "x", "uo" to "o",
        "uai" to "k", "uan" to "r", "uang" to "l", "iong" to "s", "iao" to "n",
        "ian" to "m", "iang" to "l",
    )

    @Test
    fun `小鹤韵母键位表`() {
        for ((fin, key) in expected) {
            assertEquals("韵母 $fin 应该在 $key 键", key, engine.scheme.finals[fin])
        }
    }

    @Test
    fun `韵母键位都在标准字母键上`() {
        for ((fin, key) in engine.scheme.finals) {
            assertTrue("韵母 $fin 的键位 $key 不在标准键盘上", key in allKeys)
        }
    }

    @Test
    fun `换任何声母都不改变韵母的键位`() {
        // 这是「固定布局」的全部意义：按完声母之后，
        // 每个韵母还在它固定的那个键上——用户不用重新认位置。
        // **零声母（a/e/o）也一样**：首键只是占位，第二键仍是固定韵母键。
        for (initial in allKeys) {
            val resolved = engine.resolveFinals(initial)
            if (resolved.isEmpty()) continue
            for ((key, hit) in resolved) {
                assertTrue("键位 $key 不在标准键盘上", key in allKeys)
                val finalsOnKey = engine.scheme.finalsByKey[key].orEmpty()
                assertTrue(
                    "声母 $initial 下 $key 键给出的韵母 ${hit.fin} 不属于该键（应有 $finalsOnKey）",
                    finalsOnKey.contains(hit.fin),
                )
            }
        }
    }

    @Test
    fun `零声母也走固定韵母键`() {
        // 用户真机反馈：输入「安」时 an 标在 n 键（全拼第二字母），
        // 应该在它固定的韵母键上。固定布局对零声母不能例外：
        // 安=a+j、爱=a+d、昂=a+h、奥=a+c，恩=e+f、欧=o+z。
        val cases = listOf(
            Triple("a", "a", "a"), Triple("a", "d", "ai"),
            Triple("a", "j", "an"), Triple("a", "h", "ang"),
            Triple("a", "c", "ao"),
            Triple("e", "e", "e"), Triple("e", "w", "ei"),
            Triple("e", "f", "en"), Triple("e", "g", "eng"),
            Triple("e", "r", "er"),
            Triple("o", "o", "o"), Triple("o", "z", "ou"),
        )
        for ((entry, key, fin) in cases) {
            val hit = engine.resolveFinals(entry)[key]
            assertNotNull("零声母 $entry + $key 应该可用", hit)
            assertEquals("零声母 $fin 应该在 $key 键", fin, hit!!.fin)
            assertEquals("零声母 $entry + $key 打出 $fin", fin, hit.syllable)
        }

        // 全拼第二字母那条路**不再保留**：a 之后 n 是灰的。
        // 否则界面上 an 又会在 n 键标一次，用户又不知道该按哪个。
        assertNull(engine.resolveFinals("a")["n"])
        assertNull(engine.resolveFinals("e")["i"])
        assertNull(engine.resolveFinals("o")["u"])
    }

    @Test
    fun `歧义键在每个声母下都唯一`() {
        // 歧义预消解：小鹤的 9 个天然歧义键，
        // 声母一旦确定，留下的韵母就唯一了——用户按不下去错的键。
        for (initial in allKeys) {
            val resolved = engine.resolveFinals(initial)
            resolved.forEach { (key, hit) ->
                assertEquals(
                    "声母 $initial 下 $key 键应该只对应一个韵母",
                    1,
                    hit.finals.size,
                )
            }
        }
    }

    @Test
    fun `w 之后所有合法韵母都能按`() {
        // w 是声母：wa/wai/wan/wang/wei/wen/weng/wo/wu。
        // 曾经 yw_finals.txt 把 wan 的韵母写成 uan，于是 w 之后
        // an 键（j）画灰、uan 键（r）反而可用——用户按 w 想打「万」根本按不下去。
        val expected = linkedMapOf(
            "a" to "a", "d" to "ai", "j" to "an", "h" to "ang",
            "w" to "ei", "f" to "en", "g" to "eng", "o" to "o", "u" to "u",
        )
        val resolved = engine.resolveFinals("w")
        for ((key, fin) in expected) {
            val hit = resolved[key] ?: error("w 之后 $key 键（$fin）应该可用，实际不可用")
            assertTrue(
                "w + $key 应该是韵母 $fin，实际是 ${hit.fin}",
                hit.finals.contains(fin),
            )
        }
        // 拼音规则下 wan 的韵母是 uan（r 键，小鹤标准 wr）；
        // 但用户直觉是按 w 再按 an（j 键）——两种切法都要能打出 wan。
        assertEquals("w + r 打出 wan", "wan", resolved["r"]?.syllable)
        assertEquals("w + j 也打出 wan", "wan", resolved["j"]?.syllable)
    }

    @Test
    fun `常用韵母能打出来`() {
        // 抽查几条：键位对不对，直接看打出来的音节
        val cases = listOf(
            listOf("h", "c") to "hao",   // h + ao(c)
            listOf("n", "m") to "nian",  // n + ian(m)
            listOf("k", "l") to "kuang", // k + uang(l)
            listOf("j", "k") to "jing",  // j + ing(k)
            listOf("w", "j") to "wan",   // w + an(j)
            listOf("w", "h") to "wang",  // w + ang(h)
        )
        for ((keys, syllable) in cases) {
            val session = InputSession(engine)
            for (k in keys) session.pressKey(k)
            assertEquals("按 ${keys.joinToString("")} 应该打出 $syllable", syllable, session.pinyin)
        }
    }
}
