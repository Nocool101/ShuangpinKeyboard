package com.shuangpin.engine

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 附加推荐（Emoji / 日期 / 公式）的规则测试。
 *
 * 这三样都是**本地规则**，所以测试要把「该给的」和「绝不能给的」都钉住：
 * 候选栏里多一颗错的日期/公式，比少给一颗更烦人——
 * 用户会顺手点它，上屏的是一串莫名其妙的东西。
 */
class ExtrasTest {

    private fun at2026_12_07(): Calendar = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 7, 10, 0, 0)
    }

    private fun texts(context: String, now: Calendar = at2026_12_07()): List<String> =
        Extras.suggest(context, now).map { it.text }

    // ---------------------------------------------------------------
    // 公式
    // ---------------------------------------------------------------

    @Test
    fun `四则运算给出结果`() {
        assertEquals(listOf("= 96"), texts("我算一下 12*8"))
        assertEquals(listOf("= 5.6"), texts("3.5+2.1"))
        assertEquals(listOf("= 1024"), texts("2^10"))
        assertEquals(listOf("= 2.5"), texts("10/4"))
        assertEquals(listOf("= 1"), texts("7%3"))
    }

    @Test
    fun `负数和长算式`() {
        assertEquals(listOf("= -6"), texts("-2*3"))
        assertEquals(listOf("= 14"), texts("2+3*4"))
    }

    @Test
    fun `除零与非法算式不给结果`() {
        assertTrue("除零不该给结果", texts("10/0").isEmpty())
        assertTrue("算式中断不给结果", texts("12*8 是多少").isEmpty())
    }

    @Test
    fun `日期形状的算式不算算术`() {
        assertTrue("2026-12-07 是日期，不是 2007", texts("2026-12-07").isEmpty())
        assertTrue("「今天 12-07」不该给 5", texts("今天12-07").isEmpty())
    }

    @Test
    fun `紧挨着字母数字时不当算式`() {
        assertTrue("abc12+3 里的 12+3 不是用户的意思", texts("abc12+3").isEmpty())
    }

    // ---------------------------------------------------------------
    // 日期
    // ---------------------------------------------------------------

    @Test
    fun `今天明天给具体日期`() {
        assertTrue(texts("今天").contains("12月7日"))
        assertTrue(texts("明天").contains("12月8日"))
        assertTrue(texts("后天").contains("12月9日"))
        assertTrue(texts("昨天").contains("12月6日"))
        assertTrue(texts("今天几号").contains("12月7日"))
    }

    @Test
    fun `星期几给星期`() {
        assertTrue(texts("今天星期几").contains("星期一"))
        assertTrue(texts("礼拜几").contains("星期一"))
    }

    @Test
    fun `不是日期语境就不给`() {
        assertTrue("「今天天气」不是在问日期", texts("今天天气").isEmpty())
    }

    // ---------------------------------------------------------------
    // Emoji
    // ---------------------------------------------------------------

    @Test
    fun `情绪词给表情`() {
        assertEquals(listOf("😄"), texts("今天真开心"))
        assertEquals(listOf("🙏"), texts("谢谢"))
        assertEquals(listOf("🎉", "👏"), texts("恭喜"))
        assertEquals(listOf("🎂", "🎉"), texts("生日快乐"))
    }

    @Test
    fun `泛词和单字不给表情`() {
        assertTrue("「你好」不该给 👍", texts("你好").isEmpty())
        assertTrue("「好」太泛", texts("好").isEmpty())
    }

    @Test
    fun `句尾带标点也能给`() {
        assertEquals(listOf("😄"), texts("今天真开心！"))
    }

    // ---------------------------------------------------------------
    // 组合与顺序
    // ---------------------------------------------------------------

    @Test
    fun `空上下文不给任何东西`() {
        assertTrue(Extras.suggest("", at2026_12_07()).isEmpty())
    }
}
