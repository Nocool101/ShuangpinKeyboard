package com.shuangpin.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeAndOneHandLayoutTest {

    @Test
    fun `theme mode resolves auto, light, and dark`() {
        assertFalse(ImeTheme.isDark(systemDark = false, themeMode = ImeSettings.THEME_AUTO))
        assertTrue(ImeTheme.isDark(systemDark = true, themeMode = ImeSettings.THEME_AUTO))

        assertFalse(ImeTheme.isDark(systemDark = true, themeMode = ImeSettings.THEME_LIGHT))
        assertFalse(ImeTheme.isDark(systemDark = false, themeMode = ImeSettings.THEME_LIGHT))

        assertTrue(ImeTheme.isDark(systemDark = false, themeMode = ImeSettings.THEME_DARK))
        assertTrue(ImeTheme.isDark(systemDark = true, themeMode = ImeSettings.THEME_DARK))
    }

    @Test
    fun `right-handed layout insets both main block and side punctuation from screen edges`() {
        val totalW = 1080f
        val margin = 36f
        val bounds = ShuangpinKeyboardView.computeHorizontalBounds(
            totalWidth = totalW,
            layout = ShuangpinKeyboardView.Layout.RIGHT,
            widthRatio = 0.80f,
            edgeMargin = margin,
            minAvailWidth = 360f,
        )
        assertEquals(totalW - margin, bounds.blockLeft + bounds.blockWidth, 0.01f)
        assertTrue(bounds.blockLeft > margin)

        val side = ShuangpinKeyboardView.computeSideColumnBounds(
            totalWidth = totalW,
            layout = ShuangpinKeyboardView.Layout.RIGHT,
            blockLeft = bounds.blockLeft,
            blockWidth = bounds.blockWidth,
            edgeMargin = margin,
            stripGap = 12f,
            minStripWidth = 90f,
            maxColumnWidth = 192f,
        )
        assertNotNull(side)
        assertEquals(margin, side!!.left, 0.01f)
        assertTrue(side.left + side.width <= bounds.blockLeft - 12f + 0.01f)
    }

    @Test
    fun `left-handed layout insets both main block and side punctuation from screen edges`() {
        val totalW = 1080f
        val margin = 36f
        val bounds = ShuangpinKeyboardView.computeHorizontalBounds(
            totalWidth = totalW,
            layout = ShuangpinKeyboardView.Layout.LEFT,
            widthRatio = 0.80f,
            edgeMargin = margin,
            minAvailWidth = 360f,
        )
        assertEquals(margin, bounds.blockLeft, 0.01f)
        assertTrue(bounds.blockLeft + bounds.blockWidth < totalW - margin)

        val side = ShuangpinKeyboardView.computeSideColumnBounds(
            totalWidth = totalW,
            layout = ShuangpinKeyboardView.Layout.LEFT,
            blockLeft = bounds.blockLeft,
            blockWidth = bounds.blockWidth,
            edgeMargin = margin,
            stripGap = 12f,
            minStripWidth = 90f,
            maxColumnWidth = 192f,
        )
        assertNotNull(side)
        assertEquals(totalW - margin, side!!.left + side.width, 0.01f)
        assertTrue(side.left >= bounds.blockLeft + bounds.blockWidth + 12f - 0.01f)
    }

    @Test
    fun `full layout uses entire width without edge margin or side column`() {
        val totalW = 1080f
        val bounds = ShuangpinKeyboardView.computeHorizontalBounds(
            totalWidth = totalW,
            layout = ShuangpinKeyboardView.Layout.FULL,
            widthRatio = 0.80f,
            edgeMargin = 0f,
            minAvailWidth = 360f,
        )
        assertEquals(0f, bounds.blockLeft, 0.01f)
        assertEquals(totalW, bounds.blockWidth, 0.01f)

        val side = ShuangpinKeyboardView.computeSideColumnBounds(
            totalWidth = totalW,
            layout = ShuangpinKeyboardView.Layout.FULL,
            blockLeft = bounds.blockLeft,
            blockWidth = bounds.blockWidth,
            edgeMargin = 0f,
            stripGap = 12f,
            minStripWidth = 90f,
            maxColumnWidth = 192f,
        )
        assertNull(side)
    }

    @Test
    fun `stroke pick advances before last syllable and commits on last syllable`() {
        assertEquals(
            ShuangpinImeService.StrokePickAction.ADVANCE,
            ShuangpinImeService.resolveStrokePick(currentSyllable = 0, pendingCount = 3, itemCount = 3),
        )
        assertEquals(
            ShuangpinImeService.StrokePickAction.ADVANCE,
            ShuangpinImeService.resolveStrokePick(currentSyllable = 1, pendingCount = 3, itemCount = 3),
        )
        assertEquals(
            ShuangpinImeService.StrokePickAction.COMMIT,
            ShuangpinImeService.resolveStrokePick(currentSyllable = 2, pendingCount = 3, itemCount = 3),
        )
        assertEquals(
            ShuangpinImeService.StrokePickAction.COMMIT,
            ShuangpinImeService.resolveStrokePick(currentSyllable = 0, pendingCount = 1, itemCount = 1),
        )
    }

    @Test
    fun `stroke swipe selects candidate chars only when stroke input is non-empty`() {
        assertEquals(
            ShuangpinImeService.StrokeSwipeTarget.SYLLABLE_SELECTION,
            ShuangpinImeService.resolveStrokeSwipeTarget(""),
        )
        assertEquals(
            ShuangpinImeService.StrokeSwipeTarget.CHAR_SELECTION,
            ShuangpinImeService.resolveStrokeSwipeTarget("一"),
        )
        assertEquals(
            ShuangpinImeService.StrokeSwipeTarget.CHAR_SELECTION,
            ShuangpinImeService.resolveStrokeSwipeTarget("丿一"),
        )
    }

    @Test
    fun `stroke mode disables long-press caret selection while keeping normal mode intact`() {
        assertFalse(
            ShuangpinKeyboardView.shouldScheduleCaretLongPress(
                swipeEligible = true,
                isSpaceKey = false,
                spaceLongPressForVoice = false,
                mode = ShuangpinKeyboardView.Mode.STROKE,
            )
        )
        assertTrue(
            ShuangpinKeyboardView.shouldScheduleCaretLongPress(
                swipeEligible = true,
                isSpaceKey = false,
                spaceLongPressForVoice = false,
                mode = ShuangpinKeyboardView.Mode.CHINESE,
            )
        )
    }

    @Test
    fun `light and dark palettes give accented finals distinct background and text colors`() {
        for (p in listOf(ImeTheme.LIGHT, ImeTheme.DARK)) {
            assertNotEquals(p.keyBg, p.accentKeyBg)
            assertNotEquals(p.deadBg, p.accentKeyBg)
            assertNotEquals(p.pressedBg, p.accentKeyBg)
            assertNotEquals(p.deadText, p.accentKeyText)
            assertNotEquals(p.ink, p.accentKeyText)
        }
    }

    @Test
    fun `caret indicator hides in stroke mode and when caret is at end`() {
        assertTrue(
            ShuangpinImeService.shouldShowCaretIndicator(
                composingTextLength = 19,
                caret = 9,
                strokeMode = false,
                editingSyllable = null,
            )
        )
        assertFalse(
            ShuangpinImeService.shouldShowCaretIndicator(
                composingTextLength = 19,
                caret = 9,
                strokeMode = true,
                editingSyllable = null,
            )
        )
        assertFalse(
            ShuangpinImeService.shouldShowCaretIndicator(
                composingTextLength = 19,
                caret = 9,
                strokeMode = false,
                editingSyllable = 2,
            )
        )
        assertFalse(
            ShuangpinImeService.shouldShowCaretIndicator(
                composingTextLength = 19,
                caret = 19,
                strokeMode = false,
                editingSyllable = null,
            )
        )
    }

    @Test
    fun `final arrange mode resolves hide mode and skips relayout and redraw`() {
        assertEquals(
            ShuangpinKeyboardView.FinalArrange.FIXED,
            ShuangpinKeyboardView.resolveFinalArrange(ImeSettings.FINAL_ARRANGE_FIXED),
        )
        assertEquals(
            ShuangpinKeyboardView.FinalArrange.FIXED,
            ShuangpinKeyboardView.resolveFinalArrange(null),
        )
        assertEquals(
            ShuangpinKeyboardView.FinalArrange.THUMB,
            ShuangpinKeyboardView.resolveFinalArrange(ImeSettings.FINAL_ARRANGE_THUMB),
        )
        assertEquals(
            ShuangpinKeyboardView.FinalArrange.HIDE,
            ShuangpinKeyboardView.resolveFinalArrange(ImeSettings.FINAL_ARRANGE_HIDE),
        )

        assertTrue(ShuangpinKeyboardView.shouldShowFinals(ShuangpinKeyboardView.FinalArrange.FIXED))
        assertTrue(ShuangpinKeyboardView.shouldShowFinals(ShuangpinKeyboardView.FinalArrange.THUMB))
        assertFalse(ShuangpinKeyboardView.shouldShowFinals(ShuangpinKeyboardView.FinalArrange.HIDE))

        assertFalse(ShuangpinKeyboardView.shouldRelayoutOnStageChange(ShuangpinKeyboardView.FinalArrange.FIXED))
        assertTrue(ShuangpinKeyboardView.shouldRelayoutOnStageChange(ShuangpinKeyboardView.FinalArrange.THUMB))
        assertFalse(ShuangpinKeyboardView.shouldRelayoutOnStageChange(ShuangpinKeyboardView.FinalArrange.HIDE))

        assertTrue(ShuangpinKeyboardView.shouldInvalidateOnSessionSync(ShuangpinKeyboardView.FinalArrange.FIXED))
        assertTrue(ShuangpinKeyboardView.shouldInvalidateOnSessionSync(ShuangpinKeyboardView.FinalArrange.THUMB))
        assertFalse(ShuangpinKeyboardView.shouldInvalidateOnSessionSync(ShuangpinKeyboardView.FinalArrange.HIDE))
    }
}
