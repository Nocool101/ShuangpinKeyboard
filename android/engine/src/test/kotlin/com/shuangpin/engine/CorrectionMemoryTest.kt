package com.shuangpin.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 纠错记忆的测试。
 *
 * 这条功能的全部价值在「下次直接命中」：记错了比不记更糟——
 * 它会把用户本来没问题的句子改坏，而且是**静默地改**。
 * 所以边界（单字不记、长度不同不记、非中文不记）都要钉死。
 */
class CorrectionMemoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun memory(file: File? = null) = CorrectionMemory(file)

    @Test
    fun `记一条就能在下次命中`() {
        val m = memory()
        m.record("开辉", "开会")
        assertEquals("我今天去公司开会", m.apply("我今天去公司开辉"))
    }

    @Test
    fun `没命中返回 null`() {
        val m = memory()
        m.record("开辉", "开会")
        assertNull(m.apply("今天天气不错"))
    }

    @Test
    fun `长片段优先于短片段`() {
        val m = memory()
        m.record("开会", "开惠")      // 短的那条先记
        m.record("公司开会", "公司开慧")
        // 长片段先替换：留下「公司开慧」；
        // 反过来的话会先命中「开会」，变成「公司开惠」。
        assertEquals("公司开慧", m.apply("公司开会"))
    }

    @Test
    fun `单字替换不记`() {
        val m = memory()
        m.record("的", "地")
        assertEquals(0, m.size())
        assertNull(m.apply("漂亮的跑"))
    }

    @Test
    fun `长度不同不记`() {
        val m = memory()
        m.record("开辉了", "开会")
        assertEquals(0, m.size())
    }

    @Test
    fun `非中文不记`() {
        val m = memory()
        m.record("abc", "abd")
        assertEquals(0, m.size())
    }

    @Test
    fun `diff 找出连续改动片段`() {
        // 连续换了两个字才算「片段」——只换一个字（辉→会）不记，
        // 那种改动太短，到处套用会把正常句子改坏。
        val pairs = CorrectionMemory.diff("我们去只会城市", "我们去智慧城市")
        assertEquals(listOf("只会" to "智慧"), pairs)
    }

    @Test
    fun `diff 长度不同直接放弃`() {
        assertTrue(CorrectionMemory.diff("我系广东人", "我是广东人呀").isEmpty())
    }

    @Test
    fun `diff 跳过单字改动`() {
        // 只差一个「的」→「地」：这是语法问题，不是错别字，不该学
        assertTrue(CorrectionMemory.diff("漂亮的跑", "漂亮地跑").isEmpty())
    }

    @Test
    fun `落盘之后重新加载还在`() {
        val f = tmp.newFile("correction_memory.tsv")
        memory(f).record("保南", "保暖")
        // 模拟进程重启：新实例读同一个文件
        val reopened = memory(f)
        assertEquals("注意保暖", reopened.apply("注意保南"))
        assertEquals(1, reopened.size())
    }

    @Test
    fun `文件内容坏掉也不影响使用`() {
        val f = tmp.newFile("bad.tsv")
        f.writeText("没有分隔符\n开辉\t开会\n\t\n", Charsets.UTF_8)
        val m = memory(f)
        assertEquals(1, m.size())
        assertEquals("开会", m.apply("开辉"))
    }
}
