package com.zpro.avbox.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 剧名行跑马灯的启停条件。
 *
 * 曾经的 bug：条件写成 `topLeftVisible || previewMode`，小窗下 `previewMode`
 * 恒为 true ⇒ 跑马灯从进页面起就在滚（不等点出控件），且控件隐藏后不复位
 *（`PlayerSlideVisibility` 隐藏时只是 alpha/位移，内容仍留在组合树里）。
 */
class MarqueeTitleVisibilityTest {

    @Test
    fun previewModeFollowsControlsVisible() {
        // 小窗：控件可见才滚
        assertTrue(shouldMarqueeTitle(previewMode = true, controlsVisible = true, topLeftVisible = false))
        assertFalse(shouldMarqueeTitle(previewMode = true, controlsVisible = false, topLeftVisible = false))
    }

    @Test
    fun previewModeIsNotPermanent() {
        // 小窗下不管 topLeftVisible 怎样，隐藏控件就必须停（否则不会复位）
        assertFalse(
            "小窗不能因为 previewMode 恒 true 就一直滚",
            shouldMarqueeTitle(previewMode = true, controlsVisible = false, topLeftVisible = true),
        )
    }

    @Test
    fun fullscreenFollowsTopLeftVisible() {
        assertTrue(shouldMarqueeTitle(previewMode = false, controlsVisible = true, topLeftVisible = true))
        assertFalse(shouldMarqueeTitle(previewMode = false, controlsVisible = false, topLeftVisible = false))
    }

    @Test
    fun fullscreenDoesNotDependOnPreviewFlag() {
        // 全屏以左侧块可见性为准，即使 controlsVisible 为 true 而 topLeftVisible 为 false
        // 也不该滚（那块内容不在屏上）
        assertFalse(shouldMarqueeTitle(previewMode = false, controlsVisible = true, topLeftVisible = false))
    }

    @Test
    fun hiddenStateIsApplyingToAllModes() {
        // 控件隐藏时应无论模式都不滚 —— 这是「隐藏后复位」的前提
        assertEquals(false, shouldMarqueeTitle(previewMode = true, controlsVisible = false, topLeftVisible = false))
        assertEquals(false, shouldMarqueeTitle(previewMode = false, controlsVisible = false, topLeftVisible = false))
    }
}
