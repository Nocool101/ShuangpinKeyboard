package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * **单字偏好**的测试。
 *
 * 守的是用户提出的那条需求的前半截：
 * 「我每次都要翻到第三页去挑那个字，它就记不住吗」。
 *
 * 也就是说：
 * - 主动挑过的单字，下次同一音节先给这个字
 * - 但**不能**影响「默认首字」（整句垫底、前缀补齐靠它，跟着变就全跑偏了）
 */
class CharPreferenceTest {

    private lateinit var file: File

    @Before
    fun newFile() {
        file = File.createTempFile("charpref", ".tsv")
        file.delete()
    }

    private fun pref(max: Int = 100, clock: () -> Long = { 1_000L }) =
        FileCharPreference(file, max, clock)

    // ------------------------------------------------------------------
    // 记与查
    // ------------------------------------------------------------------

    @Test
    fun `选过的字能查出来`() {
        val p = pref()
        p.learn("guo", "果")
        val hit = p.lookup("guo")
        assertEquals(1, hit.size)
        assertEquals("果", hit[0])
    }

    @Test
    fun `没选过的音节查不到`() {
        val p = pref()
        p.learn("guo", "果")
        assertTrue(p.lookup("guo2").isEmpty())
    }

    @Test
    fun `多字的不记`() {
        // 这个词条该由 UserDict 负责，不是单字偏好
        val p = pref()
        p.learn("guo", "果子")
        assertTrue(p.lookup("guo").isEmpty())
        assertEquals(0, p.size)
    }

    @Test
    fun `空音节和空字不记`() {
        val p = pref()
        p.learn("", "果")
        p.learn("guo", "")
        assertEquals(0, p.size)
    }

    @Test
    fun `选得多的排前面`() {
        val p = pref()
        p.learn("guo", "国")
        p.learn("guo", "果")
        p.learn("guo", "果")
        assertEquals("果", p.lookup("guo")[0])
        assertEquals("国", p.lookup("guo")[1])
    }

    @Test
    fun `最近选的压过选得多的旧字`() {
        // 用户要求「第一个是上次选的」：次数多的旧字不该压住刚选的
        var clock = 1_000L
        val p = pref(clock = { clock })
        p.learn("guo", "国")
        clock = 2_000L
        p.learn("guo", "国")
        clock = 3_000L
        p.learn("guo", "果")
        assertEquals(listOf("果", "国"), p.lookup("guo"))
    }

    @Test
    fun `次数一样时最近选的排前面`() {
        var clock = 1_000L
        val p = pref(clock = { clock })
        p.learn("guo", "国")
        clock = 2_000L
        p.learn("guo", "果")
        assertEquals(listOf("果", "国"), p.lookup("guo"))
    }

    @Test
    fun `一个音节最多给五条`() {
        var clock = 1_000L
        val p = pref(clock = { ++clock })
        for (ch in listOf("果", "国", "过", "活", "锅", "郭")) p.learn("guo", ch)
        assertEquals(FileCharPreference.MAX_PER_SYLLABLE, p.lookup("guo").size)
        // 留下的是最近的五个（最老的「果」被淘汰）
        assertTrue(p.lookup("guo").none { it == "果" })
    }

    @Test
    fun `不同音节互不影响`() {
        val p = pref()
        p.learn("guo", "果")
        p.learn("shi", "是")
        assertEquals(listOf("果"), p.lookup("guo"))
        assertEquals(listOf("是"), p.lookup("shi"))
    }

    // ------------------------------------------------------------------
    // 落盘
    // ------------------------------------------------------------------

    @Test
    fun `落盘后能重新读出来`() {
        val p = pref()
        p.learn("guo", "果")
        p.learn("guo", "果")
        p.flush()
        val back = pref()
        assertEquals(listOf("果"), back.lookup("guo"))
    }

    @Test
    fun `清空之后文件也是空的`() {
        val p = pref()
        p.learn("guo", "果")
        p.flush()
        p.clear()
        assertEquals(0, p.size)
        assertEquals(0, pref().size)
    }

    @Test
    fun `没改动过就不写盘`() {
        // dirty = false 时 flush 直接返回——不然每次起服务都要白写一遍文件
        val p = pref()
        p.flush()
        assertTrue("没有改动就不该凭空造出一个文件", !file.exists())
    }

    @Test
    fun `条目太多会淘汰最不常用的`() {
        var clock = 1_000L
        val p = pref(max = 2, clock = { clock })
        p.learn("guo", "果")
        clock = 2_000L
        p.learn("guo", "国")
        clock = 3_000L
        p.learn("guo", "过")
        // 最多 2 条：「果」选得最早、次数最少，先被淘汰
        assertEquals(2, p.size)
        assertTrue(p.lookup("guo").containsAll(listOf("国", "过")))
    }
}
