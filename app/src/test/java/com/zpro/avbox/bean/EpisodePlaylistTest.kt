package com.zpro.avbox.bean

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 选集列表的相邻项解析。
 *
 * 关键不变量：[EpisodeItem.number] 恒为**源站集号**，`items` 的顺序只表达展示顺序。
 * 缓存视图按用户拖拽的自定义顺序排列时，"下一集"必须是**展示顺序**的下一项，
 * 而传给播放器的是源站集号（否则续播点会按显示下标分裂）。
 */
class EpisodePlaylistTest {

    private fun playlist(
        numbers: List<Int>,
        current: Int,
        cacheMode: Boolean = false,
    ) = EpisodePlaylist(
        items = numbers.map { EpisodeItem(name = "第${it + 1}集", number = it, cached = false) },
        currentNumber = current,
        cacheMode = cacheMode,
    )

    @Test
    fun sourceOrder_nextIsSourceNext() {
        val list = playlist(listOf(0, 1, 2, 3), current = 1)
        assertEquals(1, list.currentPosition())
        assertEquals(2, list.neighbourNumber(forward = true))
        assertEquals(0, list.neighbourNumber(forward = false))
    }

    @Test
    fun customCacheOrder_followsDisplayOrderNotSourceOrder() {
        // 缓存页拖过顺序：源站 3,0,2,1 —— 第 0 集之后应播第 2 集，而不是源站的第 1 集。
        val list = playlist(listOf(3, 0, 2, 1), current = 0, cacheMode = true)
        assertEquals(1, list.currentPosition())
        assertEquals(2, list.neighbourNumber(forward = true))
        assertEquals(3, list.neighbourNumber(forward = false))
    }

    @Test
    fun boundary_returnsNull() {
        val list = playlist(listOf(0, 1, 2), current = 2)
        assertNull(list.neighbourNumber(forward = true))
        val first = playlist(listOf(0, 1, 2), current = 0)
        assertNull(first.neighbourNumber(forward = false))
    }

    @Test
    fun currentNotInList_returnsNull() {
        // 线路切换的中间态：当前集不在展示列表里，不该算出相邻项。
        val list = playlist(listOf(0, 1), current = 99)
        assertEquals(-1, list.currentPosition())
        assertNull(list.neighbourNumber(forward = true))
    }

    @Test
    fun reversedOrder_autoPlayGoesDownInEpisodeNumber() {
        // 倒序列表：展示顺序是 5,4,3,2,1。在第 3 集时「下一集」应是第 2 集（集号递减）。
        // 这就是「倒序要影响自动连播顺序」的判定口径。
        val list = playlist(listOf(5, 4, 3, 2, 1), current = 3)
        assertEquals(2, list.neighbourNumber(forward = true))
        assertEquals(4, list.neighbourNumber(forward = false))
    }

    @Test
    fun ascendingOrder_autoPlayGoesUpInEpisodeNumber() {
        val list = playlist(listOf(1, 2, 3, 4, 5), current = 3)
        assertEquals(4, list.neighbourNumber(forward = true))
        assertEquals(2, list.neighbourNumber(forward = false))
    }
}
