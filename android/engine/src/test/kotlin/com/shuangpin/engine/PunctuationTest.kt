package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 智能标点：句尾语气 → 标点。
 *
 * 守的是用户的这条需求：「智能联想需要智能显示标点符号」。
 */
class PunctuationTest {

    @Test
    fun `问句给问号`() {
        assertEquals("？", Punctuation.suggest("你是谁"))
        assertEquals("？", Punctuation.suggest("今天天气怎么样"))
        assertEquals("？", Punctuation.suggest("你吃饭了吗"))
        assertEquals("？", Punctuation.suggest("明天几点开会呢"))
        assertEquals("？", Punctuation.suggest("这个多少钱"))
    }

    @Test
    fun `感叹给叹号`() {
        assertEquals("！", Punctuation.suggest("太好了"))
        assertEquals("！", Punctuation.suggest("你真棒"))
        assertEquals("！", Punctuation.suggest("天哪"))
        assertEquals("！", Punctuation.suggest("你好啊"))
        assertEquals("！", Punctuation.suggest("成功了呀"))
    }

    @Test
    fun `连词结尾给逗号`() {
        assertEquals("，", Punctuation.suggest("我同意，但是"))
        assertEquals("，", Punctuation.suggest("如果"))
        assertEquals("，", Punctuation.suggest("不过"))
    }

    @Test
    fun `普通陈述给句号`() {
        assertEquals("。", Punctuation.suggest("今天天气不错"))
        assertEquals("。", Punctuation.suggest("我明天去看电影"))
    }

    @Test
    fun `已经有标点就不再给`() {
        assertNull(Punctuation.suggest("你是谁？"))
        assertNull(Punctuation.suggest("你好，"))
        assertNull(Punctuation.suggest("真棒！"))
        assertNull(Punctuation.suggest("等等。"))
    }

    @Test
    fun `空白结尾不给`() {
        assertNull(Punctuation.suggest("你好 "))
        assertNull(Punctuation.suggest("你好\n"))
    }

    @Test
    fun `非中文上下文不给`() {
        assertNull(Punctuation.suggest("hello"))
        assertNull(Punctuation.suggest("123"))
        assertNull(Punctuation.suggest("用户: ok"))
    }

    @Test
    fun `空上下文不给`() {
        assertNull(Punctuation.suggest(""))
    }

    @Test
    fun `疑问优先于感叹`() {
        // 「你是谁啊」——带「啊」但仍然是问句，问号更准
        assertEquals("？", Punctuation.suggest("你是谁啊"))
        assertEquals("？", Punctuation.suggest("你怎么啦"))
    }
}
