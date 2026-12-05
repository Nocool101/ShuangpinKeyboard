package com.shuangpin.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * 笔顺习惯：用户自己点过的「拼音 + 两笔 → 字」。
 *
 * 守的是用户提的「学用户笔顺习惯」：按 乙丿 选过一次「颖」，
 * 下次同样的两笔它就该排第一。
 */
class StrokeHabitTest {

    private fun tmpFile() = Files.createTempFile("stroke-habit", ".tsv").toFile().also { it.delete() }

    @Test
    fun `学会的组合能查到`() {
        val h = StrokeHabit(tmpFile())
        h.learn("ying", "乙丿", "颖")
        assertTrue(h.isPreferred("ying", "乙丿", "颖"))
        assertEquals(setOf("颖"), h.preferredWords("ying", "乙丿"))
    }

    @Test
    fun `没学过的组合不命中`() {
        val h = StrokeHabit(tmpFile())
        assertFalse(h.isPreferred("ying", "丿丶", "颖"))
        assertEquals(emptySet<String>(), h.preferredWords("ying", "丿丶"))
    }

    @Test
    fun `不同拼音互不影响`() {
        val h = StrokeHabit(tmpFile())
        h.learn("ying", "乙丿", "颖")
        assertFalse(h.isPreferred("ying", "乙丿", "影")) // 同学同笔，但字没学过
        assertFalse(h.isPreferred("yin", "乙丿", "颖"))  // 同学同笔，但拼音不同
    }

    @Test
    fun `落盘后重新打开还在`() {
        val file = tmpFile()
        val h1 = StrokeHabit(file)
        h1.learn("ying", "乙丿", "颖")
        h1.flush()
        val h2 = StrokeHabit(file)
        assertTrue(h2.isPreferred("ying", "乙丿", "颖"))
        assertEquals(1, h2.size)
    }

    @Test
    fun `超过上限淘汰最早学的`() {
        val h = StrokeHabit(tmpFile(), maxEntries = 2)
        h.learn("a", "一一", "甲")
        h.learn("b", "一一", "乙")
        h.learn("c", "一一", "丙")
        assertFalse(h.isPreferred("a", "一一", "甲"))
        assertTrue(h.isPreferred("c", "一一", "丙"))
        assertEquals(2, h.size)
    }

    @Test
    fun `清空`() {
        val file = tmpFile()
        val h = StrokeHabit(file)
        h.learn("ying", "乙丿", "颖")
        h.clear()
        assertEquals(0, h.size)
        assertFalse(StrokeHabit(file).isPreferred("ying", "乙丿", "颖"))
    }
}
