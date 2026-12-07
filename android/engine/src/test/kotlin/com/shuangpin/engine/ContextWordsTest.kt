package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 本地即时语境纠错的测试。
 *
 * 这是「0 延迟」那条路：云端 1~2 秒才回来的结果，本地要在 `renderCandidates`
 * 里当场算出来。算错了比不算更糟——会把用户本来正确的句子改坏，
 * 所以边界（音节不对齐、没语境、已经正确）都要钉住。
 */
class ContextWordsTest {

    private fun fix(pinyin: List<String>, sentence: String, context: String = sentence): String? =
        ContextWords.fix(pinyin, sentence, context)

    @Test
    fun `节气语境把大学改成大雪`() {
        // 用户实测场景：daxueshishengmejieqi → 大学是生么节气
        assertEquals(
            "大雪是什么节气",
            fix(
                listOf("da", "xue", "shi", "sheng", "me", "jie", "qi"),
                "大学是生么节气",
            ),
        )
    }

    @Test
    fun `没有节气语境就不改普通同音词`() {
        // 没有「节气」时，只修多打字母的「生么」→「什么」，
        // 不能把「大学」也改掉（用户可能真的在说大学）。
        assertEquals(
            "大学是什么东西",
            fix(
                listOf("da", "xue", "shi", "sheng", "me", "dong", "xi"),
                "大学是生么东西",
                context = "大学是生么东西",
            ),
        )
    }

    @Test
    fun `已经正确就不动`() {
        assertNull(
            fix(
                listOf("da", "xue", "shi", "shen", "me", "jie", "qi"),
                "大雪是什么节气",
                context = "大雪是什么节气",
            )
        )
    }

    @Test
    fun `音节数与字数对不上就不动`() {
        // 「西安」是一个音节两个字，整句不对齐 → 交给云端
        assertNull(fix(listOf("xi", "an", "hao"), "西安好", context = "西安好"))
        assertNull(fix(listOf("ni", "hao"), "你好啊", context = "你好啊"))
    }

    @Test
    fun `多打一个字母也能纠`() {
        assertEquals("什么时候", fix(listOf("sheng", "me", "shi", "hou"), "生么时候"))
        assertEquals("我们知道", fix(listOf("wo", "men", "zhi", "dao"), "我门知道"))
    }

    @Test
    fun `长词优先`() {
        assertEquals(
            "什么时候走",
            fix(listOf("sheng", "me", "shi", "hou", "zou"), "生么时候走"),
        )
    }

    @Test
    fun `词表外的错字不动`() {
        assertNull(fix(listOf("zhu", "yi", "bao", "nan"), "注意保南"))
    }
}
