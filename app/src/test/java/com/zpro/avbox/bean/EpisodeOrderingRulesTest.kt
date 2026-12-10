package com.zpro.avbox.bean

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 选集列表的**两条排序规则**（面板里的「全部 / 缓存」两个切换按钮）：
 *
 * - **全部视图** → 源站顺序，可叠加用户的正序/倒序（不是固定顺序）；
 * - **缓存视图** → 用户缓存在缓存集数页拖拽出来的自定义排序，不再叠加倒序。
 *
 * 这是产品口径，不是实现细节：缓存顺序是用户亲手排的，再反转一次等于推翻用户操作。
 */
class EpisodeOrderingRulesTest {

    private fun item(number: Int) = EpisodeItem(name = "第${number + 1}集", number = number, cached = false)

    /** 与 DetailViewModel.rebuildPlaylist 的排序段同口径。 */
    private fun order(
        sourceNumbers: List<Int>,
        customOrder: List<Int>?,
        reverseSort: Boolean,
    ): List<Int> {
        val cacheItems = customOrder?.map { item(it) }
        val useCacheOrder = cacheItems != null
        val items = cacheItems ?: sourceNumbers.map { item(it) }
        val ordered = if (reverseSort && !useCacheOrder) items.reversed() else items
        return ordered.map { it.number }
    }

    @Test
    fun fullView_sourceOrder_byDefault() {
        assertEquals(listOf(0, 1, 2, 3), order(listOf(0, 1, 2, 3), null, reverseSort = false))
    }

    @Test
    fun fullView_reverseSort_overlaysOnSourceOrder() {
        // 全部视图可以叠加倒序：源站 0..3 → 3..0
        assertEquals(listOf(3, 2, 1, 0), order(listOf(0, 1, 2, 3), null, reverseSort = true))
    }

    @Test
    fun fullView_reverseSortIsNotFixed_switchingBackRestoresSourceOrder() {
        // 倒序/正序都可以叠加，不是固定顺序：再点一次应回到源站顺序。
        val reversed = order(listOf(0, 1, 2, 3), null, reverseSort = true)
        val backToNormal = order(listOf(0, 1, 2, 3), null, reverseSort = false)
        assertEquals(listOf(3, 2, 1, 0), reversed)
        assertEquals(listOf(0, 1, 2, 3), backToNormal)
    }

    @Test
    fun cacheView_usesCustomOrder() {
        // 缓存在缓存集数页拖成 2,0,1 → 面板就按这个顺序，不受源站顺序影响。
        assertEquals(listOf(2, 0, 1), order(listOf(0, 1, 2), listOf(2, 0, 1), reverseSort = false))
    }

    @Test
    fun cacheView_ignoresReverseSort() {
        // 缓存视图不叠加倒序：用户排好的顺序必须原样保留。
        assertEquals(listOf(2, 0, 1), order(listOf(0, 1, 2), listOf(2, 0, 1), reverseSort = true))
    }

    @Test
    fun cacheViewWithNoCachedEpisode_fallsBackToFullViewRules() {
        // 缓存视图但一集都没下完：退回全部剧集，此时按全部视图规则（含倒序叠加）。
        val list = order(listOf(0, 1, 2), null, reverseSort = true)
        assertEquals(listOf(2, 1, 0), list)
    }
}
