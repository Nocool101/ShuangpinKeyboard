package com.shuangpin.engine

/**
 * 根据宿主输入框的 `EditorInfo.inputType` 决定初始键盘面板与密码属性。
 *
 * 放在纯 JVM 引擎层以复用单测基建（常量值对齐 `android.text.InputType`）。
 */
enum class InitialInputMode {
    CHINESE,
    ENGLISH,
    NUMBER,
}

object InputFieldMode {

    const val TYPE_MASK_CLASS = 0x0000000f
    const val TYPE_MASK_VARIATION = 0x00000ff0

    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_CLASS_NUMBER = 0x00000002
    const val TYPE_CLASS_PHONE = 0x00000003
    const val TYPE_CLASS_DATETIME = 0x00000004

    const val TYPE_TEXT_VARIATION_URI = 0x00000010
    const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020
    const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000d0
    const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000e0

    const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010

    /**
     * 判断当前输入框是否属于密码字段（用于 FLAG_SECURE 与剪贴板屏蔽）。
     */
    fun isPassword(inputType: Int): Boolean {
        val klass = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        return when (klass) {
            TYPE_CLASS_TEXT -> variation == TYPE_TEXT_VARIATION_PASSWORD ||
                variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == TYPE_TEXT_VARIATION_WEB_PASSWORD
            TYPE_CLASS_NUMBER -> variation == TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /**
     * 根据 `EditorInfo.inputType` 推断弹出键盘时的默认面板。
     */
    fun resolve(inputType: Int): InitialInputMode {
        val klass = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        return when (klass) {
            TYPE_CLASS_NUMBER, TYPE_CLASS_PHONE, TYPE_CLASS_DATETIME -> InitialInputMode.NUMBER
            TYPE_CLASS_TEXT -> when (variation) {
                TYPE_TEXT_VARIATION_URI,
                TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                TYPE_TEXT_VARIATION_PASSWORD,
                TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                TYPE_TEXT_VARIATION_WEB_PASSWORD,
                -> InitialInputMode.ENGLISH
                else -> InitialInputMode.CHINESE
            }
            else -> InitialInputMode.CHINESE
        }
    }
}
