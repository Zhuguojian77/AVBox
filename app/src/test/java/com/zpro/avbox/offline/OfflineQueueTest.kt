package com.zpro.avbox.offline

import com.zpro.avbox.data.OfflineEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineQueueTest {

    private fun episode(
        id: Int,
        status: Int = OfflineEpisode.STATUS_WAITING,
        createTime: Long = 0L,
        index: Int = 0,
    ): OfflineEpisode = OfflineEpisode().also {
        it.id = id
        it.sourceKey = "src"
        it.vodId = "vid"
        it.flag = "flag"
        it.episodeIndex = index
        it.createTime = createTime
        it.status = status
    }

    @Test
    fun pickNext_prefersEntryOrder() {
        val list = listOf(
            episode(1, createTime = 300),
            episode(2, createTime = 100),
            episode(3, createTime = 200),
        )
        val next = OfflineQueue.pickNext(list, emptySet(), emptyMap(), emptyMap(), 1_000)
        assertEquals(2, next?.id)
    }

    @Test
    fun pickNext_sameCreateTimeFallsBackToEpisodeIndex() {
        val list = listOf(
            episode(1, createTime = 100, index = 5),
            episode(2, createTime = 100, index = 1),
        )
        val next = OfflineQueue.pickNext(list, emptySet(), emptyMap(), emptyMap(), 1_000)
        assertEquals(2, next?.id)
    }

    @Test
    fun pickNext_skipsActiveAndNonWaiting() {
        val list = listOf(
            episode(1, createTime = 100),
            episode(2, status = OfflineEpisode.STATUS_DOWNLOADING, createTime = 50),
            episode(3, status = OfflineEpisode.STATUS_DONE, createTime = 10),
            episode(4, createTime = 200),
        )
        val next = OfflineQueue.pickNext(list, setOf(1), emptyMap(), emptyMap(), 1_000)
        assertEquals(4, next?.id)
    }

    @Test
    fun pickNext_skipsRetryBackoffUntilDue() {
        val list = listOf(episode(1, createTime = 100), episode(2, createTime = 200))
        val retryAt = mapOf(1 to 2_000L)
        // 1 号还在退避期 → 选 2 号
        assertEquals(
            2,
            OfflineQueue.pickNext(list, emptySet(), emptyMap(), retryAt, 1_000)?.id,
        )
        // 退避到点后 1 号重新有资格（且 createTime 更早，优先）
        assertEquals(
            1,
            OfflineQueue.pickNext(list, emptySet(), emptyMap(), retryAt, 2_500)?.id,
        )
    }

    @Test
    fun pickNext_memoryQueueAtOverridesCreateTime() {
        // 2 号是「全部开始」恢复的任务：拿到新的排队序号 ⇒ 排到 1 号之后
        val list = listOf(episode(1, createTime = 100), episode(2, createTime = 50))
        val queueAt = mapOf(2 to 9_000L)
        assertEquals(
            1,
            OfflineQueue.pickNext(list, emptySet(), queueAt, emptyMap(), 10_000)?.id,
        )
    }

    @Test
    fun pickNext_returnsNullWhenNothingRunnable() {
        assertNull(
            OfflineQueue.pickNext(
                listOf(episode(1, status = OfflineEpisode.STATUS_PAUSED)),
                emptySet(),
                emptyMap(),
                emptyMap(),
                1_000,
            ),
        )
    }

    @Test
    fun queueAtOf_fallsBackToCreateTime() {
        assertEquals(77L, OfflineQueue.queueAtOf(episode(1, createTime = 77), emptyMap()))
        assertEquals(5L, OfflineQueue.queueAtOf(episode(1, createTime = 77), mapOf(1 to 5L)))
    }
}
