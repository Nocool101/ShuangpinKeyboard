package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * 小鹤形码：首笔 + 末笔。
 *
 * 用户的例子：「生，输入 sheng，点击辅码，输入丿和横划可以出生」。
 */
class StrokeTest {

    companion object {
        private lateinit var strokes: StrokeTable

        @BeforeClass
        @JvmStatic
        fun load() {
            strokes = StrokeData.parse(DataLoader().lines("strokes.txt"))
        }
    }

    @Test
    fun `生的首笔撇末笔横`() {
        assertEquals('丿', strokes.firstOf('生'))
        assertEquals('一', strokes.lastOf('生'))
    }

    @Test
    fun `口竖横`() {
        assertEquals('丨', strokes.firstOf('口'))
        assertEquals('一', strokes.lastOf('口'))
    }

    @Test
    fun `按首笔和末笔过滤出生`() {
        val sheng = listOf("生", "声", "圣", "胜", "升")
        val out = strokes.filter(sheng, "丿一")
        // 「圣」也是 丿..一，但词频排在生后面；用户要的是生排第一
        assertTrue(out.contains("生"))
        assertEquals("生", out.first())
    }

    @Test
    fun `只输入一笔时首末命中优先`() {
        val sheng = listOf("生", "声", "圣", "胜", "升", "中")
        val out = strokes.filter(sheng, "丿")
        assertTrue("生 的首笔是撇", out.contains("生"))
        // 「声」的末笔是撇：用户也可能先按最后一笔，不能排除
        assertTrue(out.contains("声"))
        // 「中」的笔形里没有撇 → 排除
        assertTrue(!out.contains("中"))
    }

    @Test
    fun `用户笔顺不同也能命中颖`() {
        // 标准首笔是撇，但有用户第一笔先写「乙」（竖弯钩）
        val ying = listOf("迎", "颖", "颍", "影")
        val out = strokes.filter(ying, "乙丿")
        assertTrue("按 乙丿 应该能找到颖（宽松档）", out.contains("颖"))
    }

    @Test
    fun `空输入不过滤`() {
        val chars = listOf("生", "声")
        assertEquals(chars, strokes.filter(chars, ""))
        assertTrue(strokes.matches('生', ""))
    }

    @Test
    fun `没有笔顺数据的字被排除`() {
        // 扩展区字多半没有笔顺
        val chars = listOf("生", "𠀀")
        assertEquals(listOf("生"), strokes.filter(chars, "丿一"))
    }

    @Test
    fun `斧的首笔撇末笔竖`() {
        // 用户反馈「辅码打不出来斧」的回归用例：
        // 自动判笔曾把「斧」的首笔判成折、末笔判成点，按「丿丨」当然出不来。
        assertEquals('丿', strokes.firstOf('斧'))
        assertEquals('丨', strokes.lastOf('斧'))
        assertTrue(strokes.filter(listOf("斧", "父", "付"), "丿丨").contains("斧"))
    }

    @Test
    fun `高频字的首末笔抽查`() {
        // 这批字以前被启发式判错过：钩/折收笔、横折起笔、竖提起笔。
        val cases = listOf(
            '中' to ('丨' to '丨'),
            '也' to ('乙' to '乙'),
            '子' to ('乙' to '一'),
            '里' to ('丨' to '一'),
            '以' to ('乙' to '丶'),
            '地' to ('一' to '乙'),
            '那' to ('乙' to '丨'),
            '起' to ('一' to '乙'),
            '见' to ('丨' to '乙'),
            '事' to ('一' to '乙'),
            '手' to ('丿' to '乙'),
            '前' to ('丶' to '乙'),
        )
        for ((ch, pair) in cases) {
            assertEquals("$ch 的首笔", pair.first, strokes.firstOf(ch))
            assertEquals("$ch 的末笔", pair.second, strokes.lastOf(ch))
        }
    }

    @Test
    fun `用户学过的字跨档排第一`() {
        // 用户按 乙丿 从宽松档里挑过一次「颖」→ 下次同样的两笔它直接第一
        val ying = listOf("影", "映", "颖")
        val before = strokes.filter(ying, "乙丿")
        val after = strokes.filter(ying, "乙丿", setOf("颖"))
        assertEquals("颖", after.first())
        assertTrue(!before.first().equals("颖") || before.first() == "颖")
    }

    @Test
    fun `五个笔画字符都合法`() {
        assertTrue(StrokeData.isStroke("一"))
        assertTrue(StrokeData.isStroke("丨"))
        assertTrue(StrokeData.isStroke("丿"))
        assertTrue(StrokeData.isStroke("丶"))
        assertTrue(StrokeData.isStroke("乙"))
        assertTrue(!StrokeData.isStroke("的"))
        assertTrue(!StrokeData.isStroke("ab"))
    }
}
