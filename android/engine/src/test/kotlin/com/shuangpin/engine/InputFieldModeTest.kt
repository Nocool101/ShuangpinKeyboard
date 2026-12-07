package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputFieldModeTest {

    @Test
    fun `数字电话日期时间输入框自动切数字面板`() {
        assertEquals(InitialInputMode.NUMBER, InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_NUMBER))
        assertEquals(InitialInputMode.NUMBER, InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_PHONE))
        assertEquals(InitialInputMode.NUMBER, InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_DATETIME))
        assertEquals(
            InitialInputMode.NUMBER,
            InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_NUMBER or InputFieldMode.TYPE_NUMBER_VARIATION_PASSWORD),
        )
    }

    @Test
    fun `密码邮箱网址输入框自动切英文面板`() {
        assertEquals(
            InitialInputMode.ENGLISH,
            InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_PASSWORD),
        )
        assertEquals(
            InitialInputMode.ENGLISH,
            InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_WEB_PASSWORD),
        )
        assertEquals(
            InitialInputMode.ENGLISH,
            InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
        )
        assertEquals(
            InitialInputMode.ENGLISH,
            InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_URI),
        )
        assertEquals(
            InitialInputMode.ENGLISH,
            InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
        )
        assertEquals(
            InitialInputMode.ENGLISH,
            InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS),
        )
    }

    @Test
    fun `普通文本输入框默认切中文面板`() {
        assertEquals(InitialInputMode.CHINESE, InputFieldMode.resolve(0))
        assertEquals(InitialInputMode.CHINESE, InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_TEXT))
        assertEquals(
            InitialInputMode.CHINESE,
            InputFieldMode.resolve(InputFieldMode.TYPE_CLASS_TEXT or ActionKey.TYPE_TEXT_FLAG_MULTI_LINE),
        )
    }

    @Test
    fun `密码字段判定覆盖文本密码与数字密码`() {
        assertTrue(InputFieldMode.isPassword(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(InputFieldMode.isPassword(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(InputFieldMode.isPassword(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(InputFieldMode.isPassword(InputFieldMode.TYPE_CLASS_NUMBER or InputFieldMode.TYPE_NUMBER_VARIATION_PASSWORD))
        assertFalse(InputFieldMode.isPassword(InputFieldMode.TYPE_CLASS_TEXT))
        assertFalse(InputFieldMode.isPassword(InputFieldMode.TYPE_CLASS_TEXT or InputFieldMode.TYPE_TEXT_VARIATION_URI))
        assertFalse(InputFieldMode.isPassword(InputFieldMode.TYPE_CLASS_NUMBER))
    }
}
