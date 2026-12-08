package com.shuangpin.ime

import android.content.Context
import android.content.res.Configuration

/**
 * 键盘、候选栏、选字面板与设置浮层的统一配色（跟随系统深色模式）。
 */
data class ImePalette(
    val dark: Boolean,
    val bg: Int,
    val keyBg: Int,
    val pressedBg: Int,
    val actionBg: Int,
    val deadBg: Int,
    val keyBorder: Int,
    val deadBorder: Int,
    val ink: Int,
    val sub: Int,
    val muted: Int,
    val badge: Int,
    val deadText: Int,
    val accent: Int,
    val accentKeyBg: Int,
    val accentKeyText: Int,
    val accentKeyBadge: Int,
    val panelBg: Int,
    val panelSegBg: Int,
    val cardSurface: Int,
    val chipNeutralBg: Int,
    val sliderTrack: Int,
    val divider: Int,
    val handleBar: Int,
    val caretBg: Int,
    val caretText: Int,
    val firstText: Int,
    val firstBg: Int,
    val userText: Int,
    val userBg: Int,
    val sentenceAltText: Int,
    val extText: Int,
    val nextWordText: Int,
    val punctBg: Int,
    val corrText: Int,
    val corrBg: Int,
    val corrSentenceText: Int,
    val corrSentenceBg: Int,
    val promotedText: Int,
    val promotedBg: Int,
    val clipText: Int,
    val clipBg: Int,
    val pinyinBadge: Int,
    val selectedPinyin: Int,
    val strokeCharBg: Int,
    val voiceRecordingText: Int,
)

object ImeTheme {

    val LIGHT = ImePalette(
        dark = false,
        bg = 0xFFE9EBF0.toInt(),
        keyBg = 0xFFFFFFFF.toInt(),
        pressedBg = 0xFFC5D6FF.toInt(),
        actionBg = 0xFFDDE1E8.toInt(),
        deadBg = 0xFFE2E5EA.toInt(),
        keyBorder = 0xFFD8DCE4.toInt(),
        deadBorder = 0xFFD0D5DF.toInt(),
        ink = 0xFF171B23.toInt(),
        sub = 0xFF5B6472.toInt(),
        muted = 0xFF98A1B0.toInt(),
        badge = 0xFF7A8494.toInt(),
        deadText = 0xFF9AA3B2.toInt(),
        accent = 0xFF2F6DF6.toInt(),
        accentKeyBg = 0xFFE1EAFF.toInt(),
        accentKeyText = 0xFF1545B8.toInt(),
        accentKeyBadge = 0xFF3E6ED8.toInt(),
        panelBg = 0xFFE9EBF0.toInt(),
        panelSegBg = 0xFFE1E4EA.toInt(),
        cardSurface = 0xFFFFFFFF.toInt(),
        chipNeutralBg = 0xFFEDEFF3.toInt(),
        sliderTrack = 0xFFC8CDD8.toInt(),
        divider = 0xFFC8CDD8.toInt(),
        handleBar = 0xFF9AA3B2.toInt(),
        caretBg = 0xFFE8F0FE.toInt(),
        caretText = 0xFF171B23.toInt(),
        firstText = 0xFFA8620A.toInt(),
        firstBg = 0xFFFFF8E8.toInt(),
        userText = 0xFFB4541A.toInt(),
        userBg = 0xFFFDF0E3.toInt(),
        sentenceAltText = 0xFF3F4757.toInt(),
        extText = 0xFF5B6472.toInt(),
        nextWordText = 0xFF2F6DF6.toInt(),
        punctBg = 0xFFEDF3FE.toInt(),
        corrText = 0xFF0F7B4A.toInt(),
        corrBg = 0xFFE4F4EA.toInt(),
        corrSentenceText = 0xFF8E44AD.toInt(),
        corrSentenceBg = 0xFFF3E8F8.toInt(),
        promotedText = 0xFF1F5FBF.toInt(),
        promotedBg = 0xFFEDF3FE.toInt(),
        clipText = 0xFF0E7C7B.toInt(),
        clipBg = 0xFFE2F4F3.toInt(),
        pinyinBadge = 0xFF8A94A6.toInt(),
        selectedPinyin = 0xFFD9E4FF.toInt(),
        strokeCharBg = 0xFFF3F5F9.toInt(),
        voiceRecordingText = 0xFFC62828.toInt(),
    )

    val DARK = ImePalette(
        dark = true,
        bg = 0xFF14161B.toInt(),
        keyBg = 0xFF282C34.toInt(),
        pressedBg = 0xFF2C3E66.toInt(),
        actionBg = 0xFF1E222A.toInt(),
        deadBg = 0xFF1A1D24.toInt(),
        keyBorder = 0xFF343944.toInt(),
        deadBorder = 0xFF252932.toInt(),
        ink = 0xFFE8ECF4.toInt(),
        sub = 0xFFABB4C4.toInt(),
        muted = 0xFF7D8799.toInt(),
        badge = 0xFF8C96A8.toInt(),
        deadText = 0xFF565E6E.toInt(),
        accent = 0xFF4D85FF.toInt(),
        accentKeyBg = 0xFF1E2D4A.toInt(),
        accentKeyText = 0xFF9BC0FF.toInt(),
        accentKeyBadge = 0xFF7CA4E8.toInt(),
        panelBg = 0xFF14161B.toInt(),
        panelSegBg = 0xFF1D2028.toInt(),
        cardSurface = 0xFF1F232B.toInt(),
        chipNeutralBg = 0xFF2B303B.toInt(),
        sliderTrack = 0xFF3A4150.toInt(),
        divider = 0xFF383E4A.toInt(),
        handleBar = 0xFF5E6676.toInt(),
        caretBg = 0xFF22314F.toInt(),
        caretText = 0xFFE8ECF4.toInt(),
        firstText = 0xFFF5B041.toInt(),
        firstBg = 0xFF2E2618.toInt(),
        userText = 0xFFF08C4B.toInt(),
        userBg = 0xFF2E2118.toInt(),
        sentenceAltText = 0xFFCDD4E0.toInt(),
        extText = 0xFF9BA4B5.toInt(),
        nextWordText = 0xFF7AA7FF.toInt(),
        punctBg = 0xFF1F2B42.toInt(),
        corrText = 0xFF52D18F.toInt(),
        corrBg = 0xFF192E23.toInt(),
        corrSentenceText = 0xFFC88CE6.toInt(),
        corrSentenceBg = 0xFF2B1F33.toInt(),
        promotedText = 0xFF7AA7FF.toInt(),
        promotedBg = 0xFF1F2B42.toInt(),
        clipText = 0xFF4FD1C5.toInt(),
        clipBg = 0xFF172D2D.toInt(),
        pinyinBadge = 0xFF8C96A8.toInt(),
        selectedPinyin = 0xFFD9E4FF.toInt(),
        strokeCharBg = 0xFF282C34.toInt(),
        voiceRecordingText = 0xFFFF6B6B.toInt(),
    )

    fun isDark(config: Configuration): Boolean =
        (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun isDark(systemDark: Boolean, themeMode: String): Boolean = when (themeMode) {
        ImeSettings.THEME_LIGHT -> false
        ImeSettings.THEME_DARK -> true
        else -> systemDark
    }

    fun isDark(config: Configuration, themeMode: String): Boolean =
        isDark(isDark(config), themeMode)

    fun palette(
        context: Context,
        themeMode: String = ImeSettings(context).themeMode,
    ): ImePalette =
        if (isDark(context.resources.configuration, themeMode)) DARK else LIGHT
}
