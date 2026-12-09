package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * **双拼数据全量体检**。
 *
 * 逐条遍历音节表，核对：
 * 1. 每个音节都能编成**两键**、且能反解回原音节（编码可逆）；
 * 2. 每个声母下「合法韵母」与音节表一一对应（不多不少）；
 * 3. 零声母 12 个音节全部可打；
 * 4. y/w 开头（整体认读/改写）的音节全部可打。
 *
 * 这些是「打不出来某个字」类 bug 的总闸——单测按具体字写永远漏。
 */
class PinyinDataAuditTest {

    companion object {
        private lateinit var engine: PinyinEngine

        @BeforeClass
        @JvmStatic
        fun load() {
            engine = TestData.engine()
        }
    }

    @Test
    fun `所有音节两键编码可逆`() {
        val bad = ArrayList<String>()
        for (syl in engine.table.syllables) {
            val code = engine.encode(syl)
            if (code.length != 2) {
                bad += "$syl→[$code]（不是两键）"
                continue
            }
            if (engine.decode(code) != syl) {
                bad += "$syl→$code→${engine.decode(code)}"
            }
        }
        assertTrue("这些音节编码不可逆：$bad", bad.isEmpty())
    }

    @Test
    fun `每个声母下合法韵母与音节表一一对应`() {
        val bad = ArrayList<String>()
        for (initial in engine.table.initialOrder) {
            val resolved = engine.resolveFinals(
                engine.scheme.initials[initial] ?: initial,
            )
            val finals = engine.table.finalsByInitial[initial].orEmpty()
            for (fin in finals) {
                val syl = engine.table.byInitialFinal["$initial|$fin"]
                assertNotNull("音节表缺 $initial|$fin", syl)
                // 该韵母必须能在韵母位上按到
                val hit = resolved.values.firstOrNull { it.finals.contains(fin) }
                if (hit == null) bad += "声母 $initial 下韵母 $fin（$syl）没有对应键位"
            }
            // 反向：键位给出的每个音节都得在音节表里
            for (hit in resolved.values) {
                val syl = hit.syllable ?: continue
                if (syl !in engine.table.syllables) bad += "键位给出非法音节 $syl"
            }
        }
        assertTrue("韵母/音节对不上：$bad", bad.isEmpty())
    }

    @Test
    fun `零声母音节全部可打`() {
        val expected = listOf("a", "ai", "an", "ang", "ao", "e", "ei", "en", "eng", "er", "o", "ou")
        val bad = ArrayList<String>()
        for (syl in expected) {
            val code = engine.encode(syl)
            if (code.length != 2 || engine.decode(code) != syl) {
                bad += "$syl→[$code]"
            }
        }
        assertTrue("零声母打不出：$bad", bad.isEmpty())
        // 固定布局：零声母第二键就是该韵母的固定键（安 = a+j，爱 = a+d）。
        // 之前按全拼第二字母（安 = a+n），用户看到 an 标在 n 键上就不知道怎么按了。
        assertEquals("aj", engine.encode("an"))
        assertEquals("ad", engine.encode("ai"))
        assertEquals("ac", engine.encode("ao"))
        // 入口键就是 a/e/o
        assertEquals("a", engine.encode("a")[0].toString())
        assertEquals("e", engine.encode("e")[0].toString())
        assertEquals("o", engine.encode("o")[0].toString())
    }

    @Test
    fun `y w 开头的音节全部可打`() {
        val bad = ArrayList<String>()
        val yw = engine.table.syllables.filter { it.startsWith("y") || it.startsWith("w") }
        assertTrue("音节表里应该有 y/w 音节", yw.size >= 20)
        for (syl in yw) {
            val code = engine.encode(syl)
            val back = engine.decode(code)
            if (code.length != 2 || back != syl) bad += "$syl→[$code]→${back}"
        }
        assertTrue("y/w 音节打不出：$bad", bad.isEmpty())
        // 抽查几个「用户反馈过」的：wan 标准 wr、wang wh、ying yk
        assertEquals("wr", engine.encode("wan"))
        assertEquals("wh", engine.encode("wang"))
        assertEquals("yk", engine.encode("ying"))
        // w 之后 an 是用户直觉的第二种切法，也必须能打
        assertEquals("wan", engine.resolveFinals("w")["j"]?.syllable)
    }

    @Test
    fun `没有重复音节`() {
        val all = engine.table.syllables
        assertEquals("音节表不该有重复", all.size, all.toSet().size)
    }
}
