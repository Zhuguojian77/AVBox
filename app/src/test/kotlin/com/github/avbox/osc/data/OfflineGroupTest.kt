package com.github.avbox.osc.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineGroupTest {

    private fun episode(
        index: Int,
        status: Int,
        doneBytes: Long = 0,
        downloaded: Long = 0,
        updateTime: Long = 0,
        flag: String = "线路A",
    ): OfflineEpisode = OfflineEpisode().also {
        it.id = index + 1
        it.sourceKey = "src"
        it.vodId = "vid"
        it.vodName = "剧名"
        it.vodPic = "pic"
        it.flag = flag
        it.episodeIndex = index
        it.episodeName = "第${index + 1}集"
        it.status = status
        it.totalBytes = doneBytes
        it.downloadedBytes = downloaded
        it.updateTime = updateTime
    }

    @Test
    fun groupKey_joinsSourceVodFlag() {
        assertEquals("src|vid|flag", OfflineEpisode.groupKeyOf("src", "vid", "flag"))
        assertEquals("||", OfflineEpisode.groupKeyOf(null, null, null))
    }

    @Test
    fun from_aggregatesDoneCountBytesAndState() {
        val episodes = listOf(
            episode(0, OfflineEpisode.STATUS_DONE, doneBytes = 100, updateTime = 10),
            episode(1, OfflineEpisode.STATUS_DOWNLOADING, downloaded = 40, updateTime = 20),
            episode(2, OfflineEpisode.STATUS_FAILED, updateTime = 5),
        )
        val group = OfflineGroup.from(episodes)
        assertNotNull(group)
        group!!
        assertEquals(3, group.episodeCount)
        assertEquals(1, group.doneCount)
        assertEquals(140L, group.totalBytes)
        assertEquals(20L, group.updateTime)
        assertTrue(group.active)
        assertTrue(group.failed)
        assertEquals(1f / 3f, group.progressFraction, 0.0001f)
    }

    @Test
    fun from_returnsNullForEmptyList() {
        assertNull(OfflineGroup.from(emptyList()))
    }

    @Test
    fun from_allDoneIsNotActiveOrFailed() {
        val group = OfflineGroup.from(
            listOf(
                episode(0, OfflineEpisode.STATUS_DONE, doneBytes = 10),
                episode(1, OfflineEpisode.STATUS_DONE, doneBytes = 20),
            ),
        )!!
        assertEquals(2, group.doneCount)
        assertEquals(1f, group.progressFraction, 0f)
        assertFalse(group.active)
        assertFalse(group.failed)
    }

    @Test
    fun groupAll_sortsByUpdateTimeDescAndSplitsLines() {
        val all = listOf(
            episode(0, OfflineEpisode.STATUS_DONE, updateTime = 100, flag = "A"),
            episode(0, OfflineEpisode.STATUS_DONE, updateTime = 300, flag = "B"),
            episode(1, OfflineEpisode.STATUS_DONE, updateTime = 200, flag = "A"),
        )
        val groups = OfflineGroup.groupAll(all)
        assertEquals(2, groups.size)
        assertEquals("src|vid|B", groups[0].groupKey)
        assertEquals("src|vid|A", groups[1].groupKey)
        assertEquals(2, groups[1].episodeCount)
    }
}
