package com.zpro.avbox.ui

import com.zpro.avbox.ui.SourceOptionOrder.Chip
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * “换源”下拉面板的选项顺序。
 *
 * 核心诉求：**切换源时顺序必须不变**。原先把当前源提到队首，导致用户点一下
 * 整个列表重排，观感是“跳一下”。
 */
class SourceOptionOrderTest {

    private val chips = listOf(
        Chip("c", "源C"),
        Chip("a", "源A"),
        Chip("b", "源B"),
    )

    @Test
    fun orderIsSortedByKeyNotBySelection() {
        // 无论当前选中谁都得到同一顺序
        val fromA = SourceOptionOrder.options(chips, "a", "源A")
        val fromB = SourceOptionOrder.options(chips, "b", "源B")
        val fromC = SourceOptionOrder.options(chips, "c", "源C")
        assertEquals(fromA, fromB)
        assertEquals(fromB, fromC)
        assertEquals(listOf("源A", "源B", "源C"), fromA)
    }

    @Test
    fun currentSourceIsIncludedEvenIfAbsentFromChips() {
        // publishSourceChips 会排除当前源，面板必须把它补回来
        val options = SourceOptionOrder.options(chips, "z", "源Z")
        assertEquals(listOf("源A", "源B", "源C", "源Z"), options)
    }

    @Test
    fun currentSourceNotDuplicatedWhenAlreadyInChips() {
        val options = SourceOptionOrder.options(chips, "a", "源A")
        assertEquals(1, options.count { it == "源A" })
    }

    @Test
    fun switchingBetweenTwoSourcesKeepsIndexOfEachStable() {
        // 用户在索引 2 点了一项，切换后该项仍在索引 2（不会跑去队首）
        val before = SourceOptionOrder.options(chips, "a", "源A")
        val after = SourceOptionOrder.options(chips, "b", "源B")
        assertEquals(before.indexOf("源C"), after.indexOf("源C"))
        assertEquals(before.indexOf("源B"), after.indexOf("源B"))
    }

    @Test
    fun emptyCurrentKeyKeepsChipOrderAsIs() {
        // 当前源还没确定时不做排序，避免加载中先抖一下
        val options = SourceOptionOrder.options(chips, "", null)
        assertEquals(listOf("源C", "源A", "源B"), options)
    }

    @Test
    fun blankNameIsNotAddedAsDanglingOption() {
        val options = SourceOptionOrder.options(chips, "z", "")
        assertEquals(listOf("源A", "源B", "源C"), options)
    }

    @Test
    fun emptyChipsStillYieldsCurrentSource() {
        val options = SourceOptionOrder.options(emptyList(), "only", "唯一源")
        assertEquals(listOf("唯一源"), options)
    }
}
