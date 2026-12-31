package com.github.avbox.osc.offline

import com.github.avbox.osc.data.OfflineEpisode
import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineEpisodeOrderTest {

    private fun episode(index: Int): OfflineEpisode = OfflineEpisode().also {
        it.id = index + 1
        it.sourceKey = "src"
        it.vodId = "vid"
        it.flag = "flag"
        it.episodeIndex = index
        it.episodeName = "第${index + 1}集"
    }

    private val episodes = listOf(episode(0), episode(1), episode(2), episode(3))

    @Test
    fun apply_withoutOrderFallsBackToEpisodeIndex() {
        assertEquals(
            listOf(0, 1, 2, 3),
            OfflineEpisodeOrder.apply(episodes.shuffled(), null).map { it.episodeIndex },
        )
        assertEquals(
            listOf(0, 1, 2, 3),
            OfflineEpisodeOrder.apply(episodes.reversed(), emptyList()).map { it.episodeIndex },
        )
    }

    @Test
    fun apply_followsCustomOrder() {
        val order = listOf(3, 0, 2, 1)
        assertEquals(
            order,
            OfflineEpisodeOrder.apply(episodes, order).map { it.episodeIndex },
        )
    }

    @Test
    fun apply_appendsEpisodesMissingFromOrder() {
        // 自定义顺序只记得 1、0；后下载的 2、3 按集号补在后面，不会丢
        val order = listOf(1, 0)
        assertEquals(
            listOf(1, 0, 2, 3),
            OfflineEpisodeOrder.apply(episodes, order).map { it.episodeIndex },
        )
    }

    @Test
    fun apply_ignoresIndexesNoLongerPresent() {
        // 顺序里残留已删除的集号，忽略即可
        val order = listOf(2, 99, 0)
        assertEquals(
            listOf(2, 0, 1, 3),
            OfflineEpisodeOrder.apply(episodes, order).map { it.episodeIndex },
        )
    }

    @Test
    fun apply_keepsRelativeOrderOfMovedItem() {
        // 把最后一集拖到最前：其余项顺序不变
        val order = listOf(3, 0, 1, 2)
        assertEquals(
            order,
            OfflineEpisodeOrder.apply(episodes, order).map { it.episodeIndex },
        )
    }
}
