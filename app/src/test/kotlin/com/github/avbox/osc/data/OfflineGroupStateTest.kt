package com.github.avbox.osc.data

import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineGroupStateTest {

    private fun episode(status: Int, index: Int = 0, createTime: Long = 0L): OfflineEpisode =
        OfflineEpisode().also {
            it.id = index + 1
            it.sourceKey = "src"
            it.vodId = "vid"
            it.vodName = "剧名"
            it.flag = "线路A"
            it.episodeIndex = index
            it.createTime = createTime
            it.status = status
        }

    private fun stateOf(vararg statuses: Int): OfflineGroupState =
        OfflineGroup.from(statuses.mapIndexed { index, status -> episode(status, index) })!!.state

    @Test
    fun downloadingWinsOverWaiting() {
        assertEquals(
            OfflineGroupState.DOWNLOADING,
            stateOf(OfflineEpisode.STATUS_WAITING, OfflineEpisode.STATUS_DOWNLOADING),
        )
    }

    @Test
    fun resolvingCountsAsDownloading() {
        assertEquals(
            OfflineGroupState.DOWNLOADING,
            stateOf(OfflineEpisode.STATUS_RESOLVING),
        )
    }

    @Test
    fun waitingWhenOnlyQueued() {
        assertEquals(
            OfflineGroupState.WAITING,
            stateOf(OfflineEpisode.STATUS_WAITING, OfflineEpisode.STATUS_DONE),
        )
    }

    @Test
    fun noneWhenDoneOrPausedOrFailed() {
        assertEquals(OfflineGroupState.NONE, stateOf(OfflineEpisode.STATUS_DONE))
        assertEquals(OfflineGroupState.NONE, stateOf(OfflineEpisode.STATUS_PAUSED))
        assertEquals(OfflineGroupState.NONE, stateOf(OfflineEpisode.STATUS_FAILED))
        assertEquals(
            OfflineGroupState.NONE,
            stateOf(OfflineEpisode.STATUS_PAUSED, OfflineEpisode.STATUS_DONE, OfflineEpisode.STATUS_FAILED),
        )
    }

    @Test
    fun groupAll_putsDownloadingFirstThenLaterStartFirst() {
        val a = episode(OfflineEpisode.STATUS_DOWNLOADING, 0, createTime = 100).also {
            it.vodId = "A"
        }
        val b = episode(OfflineEpisode.STATUS_DOWNLOADING, 0, createTime = 300).also {
            it.vodId = "B"
        }
        val c = episode(OfflineEpisode.STATUS_WAITING, 0, createTime = 900).also {
            it.vodId = "C"
        }
        val done = episode(OfflineEpisode.STATUS_DONE, 0, createTime = 950).also {
            it.vodId = "D"
        }
        val order = OfflineGroup.groupAll(listOf(a, b, c, done)).map { it.vodId }
        // 下载中在前（后开始的 B 更靠前），再等待中，最后已完成
        assertEquals(listOf("B", "A", "C", "D"), order)
    }

    @Test
    fun groupAll_progressTickDoesNotReorder() {
        val a = episode(OfflineEpisode.STATUS_DOWNLOADING, 0, createTime = 100).also {
            it.vodId = "A"
        }
        val b = episode(OfflineEpisode.STATUS_DOWNLOADING, 0, createTime = 200).also {
            it.vodId = "B"
        }
        val before = OfflineGroup.groupAll(listOf(a, b)).map { it.vodId }
        // A 的进度落库把 updateTime 推到现在（远大于 B）——不该因此把 A 提到前面
        a.updateTime = 9_999
        val after = OfflineGroup.groupAll(listOf(a, b)).map { it.vodId }
        assertEquals(before, after)
        assertEquals(listOf("B", "A"), after)
    }

    @Test
    fun activeStillTrueForWaitingAndDownloading() {
        // 老字段不能因新状态引入而改变语义（既有 UI / 测试依赖它）
        val waiting = OfflineGroup.from(listOf(episode(OfflineEpisode.STATUS_WAITING)))!!
        assertEquals(true, waiting.active)
        val paused = OfflineGroup.from(listOf(episode(OfflineEpisode.STATUS_PAUSED)))!!
        assertEquals(false, paused.active)
    }
}
