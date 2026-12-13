package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * 键面标签的测试。
 *
 * 这里守的是一个曾经很难查的 bug：
 * 键面标签在 layout 阶段算死存进 Key，状态变了也不重算——
 * 于是「按了声母还在韵母界面」「w 之后 o 键显示零」「sh 之后没有韵母 i」
 * 全都是同一个根因。所以标签计算必须放在绘制时求值的纯函数里。
 */
class KeyboardFaceTest {

    companion object {
        private lateinit var data: ImeData
        private lateinit var engine: PinyinEngine

        @BeforeClass
        @JvmStatic
        fun load() {
            data = TestData.data
            engine = data.engine("xiaohe")
        }
    }

    // 每个用例独立的会话——共用一个会被上一个用例的状态污染
    private lateinit var session: InputSession

    @Before
    fun newSession() {
        session = InputSession(engine)
    }

    private fun face(key: String) =
        KeyboardFaces.forKey(engine.scheme, session.stage, session.finals, key)

    @Test
    fun `声母位显示声母和韵母提示`() {
        assertEquals(InputStage.INITIAL, session.stage)

        val v = face("v")
        assertEquals("v 键在声母位应显示 zh", "zh", v.big)
        assertEquals("副标签是该键的韵母提示", "ü/ui", v.sub)
        assertEquals("角标是键位字母", "v", v.badge)
        assertFalse(v.dead)

        // 零声母入口
        val o = face("o")
        assertEquals("o 是零声母入口", "零", o.big)
        assertEquals("零声母键没有韵母提示", null, o.sub)

        // 整体认读
        assertEquals("整体认读", "整体认读", face("w").sub)
    }

    @Test
    fun `按了声母后键面立刻切到韵母位`() {
        session.pressKey("n")
        assertEquals(InputStage.FINAL, session.stage)

        // 有效韵母：主标签是韵母，左上角角标是键位字母
        val d = face("d")
        assertEquals("n+d 的韵母是 ai", "ai", d.big)
        assertEquals("角标是键位字母 d", "d", d.badge)
        assertTrue("合法键要高亮", d.accent)
        assertFalse("合法键不能是灰的", d.dead)
        assertEquals("韵母位不再有副标签", null, d.sub)

        // 无效键：灰掉，主标签退成通用提示
        val y = face("y")
        assertTrue("n+y 不是合法音节，应该灰掉", y.dead)
        assertFalse(y.accent)
        assertEquals("y 键在 n 后面不合法", "un/ün", y.big)
        assertEquals("无效键的角标仍是字母", "y", y.badge)
    }

    @Test
    fun `w 之后 o 键主标签是 o 角标是 o`() {
        session.pressKey("w")
        assertEquals(InputStage.FINAL, session.stage)

        val o = face("o")
        // 「窝/我」的韵母是 **o**（o 键）——不是 uo。
        // （以前 yw_finals 里写的是 wo:'uo'，按 w 之后 o 键显示 uo，
        //  害得「wang」打不出来：ang 根本不在可选的韵母里。）
        assertEquals("韵母位主标签是韵母 o", "o", o.big)
        assertEquals("键位字母放在角标", "o", o.badge)
        assertFalse("o 键在 w 后面是合法的", o.dead)
        assertTrue(o.accent)
    }

    @Test
    fun `w 之后 h 键是 ang`() {
        // 「王/往/网」= w + h（ang）——这是「wang」能打出来的关键
        session.pressKey("w")
        assertEquals(InputStage.FINAL, session.stage)

        val h = face("h")
        assertEquals("韵母位主标签是韵母 ang", "ang", h.big)
        assertEquals("键位字母放在角标", "h", h.badge)
        assertFalse("h 键在 w 后面是合法的", h.dead)
        assertTrue(h.accent)
    }

    @Test
    fun `sh 之后有韵母 i`() {
        // 小鹤双拼里 sh 的键位是 u
        session.pressKey("u")
        assertEquals(InputStage.FINAL, session.stage)

        val i = face("i")
        assertEquals("sh+i 的韵母是 i", "i", i.big)
        assertEquals("角标是字母 i", "i", i.badge)
        assertFalse("i 键在 sh 后面是合法的", i.dead)
        assertTrue(i.accent)
    }

    @Test
    fun `按 a 之后 an 在固定键 j 上`() {
        // 用户真机反馈：输入「安」时 an 标在 n 键（全拼第二字母），
        // 看着像键位错了。零声母也走固定布局：a+j = 安，a+d = 爱。
        session.pressKey("a")
        assertEquals(InputStage.FINAL, session.stage)

        val j = face("j")
        assertEquals("零声母 a 之后 j 键显示 an", "an", j.big)
        assertEquals("角标是键位字母 j", "j", j.badge)
        assertFalse("j 键在 a 后面是合法的", j.dead)
        assertTrue(j.accent)

        val d = face("d")
        assertEquals("a 之后 d 键是 ai", "ai", d.big)
        assertTrue(d.accent)

        // 全拼第二字母的 n 不再作为零声母的韵母键，不能两头都标 an
        val n = face("n")
        assertTrue("a 之后 n 键应该灰掉", n.dead)
        assertEquals("无效键退回通用提示（iao）", "iao", n.big)
    }

    @Test
    fun `退格回到声母位后键面也要跟着换回来`() {
        session.pressKey("n")
        assertEquals(InputStage.FINAL, session.stage)
        assertTrue(face("d").accent)

        session.backspace()   // 韵母位 -> 声母位
        assertEquals(InputStage.INITIAL, session.stage)

        val d = face("d")
        assertEquals("回到声母位后 d 显示声母 d", "d", d.big)
        assertFalse("声母位不该高亮", d.accent)
    }
    @Test
    fun `声母位与韵母位的标签集合不重叠`() {
        session.pressKey("n")
        val finalStage = session.finals
        val finalsOnly = finalStage.keys

        session.backspace()
        val initialStage = session.finals

        // 退格后韵母集合必须清空，否则键面还按韵母位画
        assertTrue("退格后应回到声母位", initialStage.isEmpty())
        assertTrue("韵母位至少有若干可用键", finalsOnly.size >= 16)
    }

    @Test
    fun `不显韵母模式下主标签始终显示加粗字母且特殊声母放到副标签`() {
        // 声母位下，u/i/v/a/e/o 也以字母为主标签，sh/ch/zh/零 移到副标签
        val u0 = KeyboardFaces.forKey(engine.scheme, session.stage, session.finals, "u", showFinals = false)
        assertEquals("u 键主标签应为字母 u", "u", u0.big)
        assertEquals("u 键副标签应为 sh", "sh", u0.sub)
        assertEquals(null, u0.badge)

        val i0 = KeyboardFaces.forKey(engine.scheme, session.stage, session.finals, "i", showFinals = false)
        assertEquals("i", i0.big)
        assertEquals("ch", i0.sub)
        assertEquals(null, i0.badge)

        val v0 = KeyboardFaces.forKey(engine.scheme, session.stage, session.finals, "v", showFinals = false)
        assertEquals("v", v0.big)
        assertEquals("zh", v0.sub)
        assertEquals(null, v0.badge)

        val a0 = KeyboardFaces.forKey(engine.scheme, session.stage, session.finals, "a", showFinals = false)
        assertEquals("a", a0.big)
        assertEquals("零", a0.sub)
        assertEquals(null, a0.badge)

        // 按完声母进入 FINAL 阶段后键面保持不变（不切韵母、不高亮、不变灰）
        session.pressKey("n")
        assertEquals(InputStage.FINAL, session.stage)

        val d = KeyboardFaces.forKey(engine.scheme, session.stage, session.finals, "d", showFinals = false)
        assertEquals("主标签仍保持字母 d", "d", d.big)
        assertEquals("副标签仍保持 ai", "ai", d.sub)
        assertEquals("d 键角标应为空", null, d.badge)
        assertFalse("不再高亮韵母键", d.accent)
        assertFalse("不再标灰", d.dead)

        val y = KeyboardFaces.forKey(engine.scheme, session.stage, session.finals, "y", showFinals = false)
        assertEquals("主标签仍保持 y", "y", y.big)
        assertEquals("副标签仍保持整体认读", "整体认读", y.sub)
        assertFalse("无效键也不变灰", y.dead)
        assertFalse(y.accent)

        val u1 = KeyboardFaces.forKey(engine.scheme, session.stage, session.finals, "u", showFinals = false)
        assertEquals(u0, u1)
    }
}
