package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineDuplicateGuardTest {

    private fun entry(
        id: Int,
        size: Long,
        index: Int = id,
        groupKey: String = "src|vid|flag",
        filePath: String? = "/offline/ep$id/source.mp4",
        finishedAt: Long = id.toLong(),
        headHash: String = "",
    ): OfflineDuplicateGuard.Entry = OfflineDuplicateGuard.Entry(
        id = id,
        groupKey = groupKey,
        episodeIndex = index,
        sizeBytes = size,
        filePath = filePath,
        finishedAt = finishedAt,
        headHash = headHash,
    )

    @Test
    fun findEarlierDuplicate_flagsLaterEpisodeWithSameSize() {
        // 真机现场：第 1、2、3 集都落到 568088242 字节，第 3 集（id=19）先完成
        val done = listOf(
            entry(id = 19, size = 568088242, index = 3, finishedAt = 100),
            entry(id = 18, size = 568088242, index = 2, finishedAt = 300),
        )
        val current = entry(id = 17, size = 568088242, index = 1, finishedAt = 200)
        assertEquals(19, OfflineDuplicateGuard.findEarlierDuplicate(current, done)?.id)
    }

    @Test
    fun findEarlierDuplicate_keepsFirstFinishedOne() {
        // 先完成的保留：后到的第二份判无效，第三份仍指向第一份
        val first = entry(id = 1, size = 500, finishedAt = 100)
        val second = entry(id = 2, size = 500, finishedAt = 200)
        assertNull(OfflineDuplicateGuard.findEarlierDuplicate(first, listOf(first, second)))
        assertEquals(1, OfflineDuplicateGuard.findEarlierDuplicate(second, listOf(first, second))?.id)
    }

    @Test
    fun findEarlierDuplicate_ignoresDifferentSizes() {
        val current = entry(id = 2, size = 500, index = 2, finishedAt = 200)
        val other = entry(id = 1, size = 501, index = 1, finishedAt = 100)
        assertNull(OfflineDuplicateGuard.findEarlierDuplicate(current, listOf(other)))
    }

    @Test
    fun findEarlierDuplicate_flagsAcrossGroups() {
        // 那条进程内代理的游标是进程级的，跨剧并发同样会串流 ⇒ 必须跨组判重复
        val current = entry(id = 2, size = 500, index = 2, finishedAt = 200)
        val other = entry(id = 1, size = 500, index = 1, groupKey = "other|vid|flag", finishedAt = 100)
        assertEquals(1, OfflineDuplicateGuard.findEarlierDuplicate(current, listOf(other))?.id)
    }

    @Test
    fun findEarlierDuplicate_ignoresSameFile() {
        // 续传把同目录旧产物认回来时，两行可能指向同一文件，这不算串流
        val current = entry(id = 2, size = 500, index = 2, filePath = "/offline/same.mp4", finishedAt = 200)
        val other = entry(id = 1, size = 500, index = 1, filePath = "/offline/same.mp4", finishedAt = 100)
        assertNull(OfflineDuplicateGuard.findEarlierDuplicate(current, listOf(other)))
    }

    @Test
    fun findEarlierDuplicate_ignoresSameEpisodeIndex() {
        // 同集重复下载（用户点重试）不是串流
        val current = entry(id = 2, size = 500, index = 1, finishedAt = 200)
        val other = entry(id = 1, size = 500, index = 1, finishedAt = 100)
        assertNull(OfflineDuplicateGuard.findEarlierDuplicate(current, listOf(other)))
    }

    @Test
    fun findEarlierDuplicate_ignoresNonPositiveSize() {
        val current = entry(id = 2, size = 0, index = 2, finishedAt = 200)
        assertNull(OfflineDuplicateGuard.findEarlierDuplicate(current, emptyList()))
    }

    @Test
    fun findEarlierDuplicate_prefersOldestWhenSeveralDuplicates() {
        val older = entry(id = 1, size = 500, index = 1, finishedAt = 50)
        val newer = entry(id = 2, size = 500, index = 2, finishedAt = 150)
        val current = entry(id = 3, size = 500, index = 3, finishedAt = 300)
        assertEquals(1, OfflineDuplicateGuard.findEarlierDuplicate(current, listOf(newer, older))?.id)
    }

    @Test
    fun findEarlierDuplicate_matchesWhenBothHeadHashesEqual() {
        val current = entry(id = 2, size = 500, index = 2, finishedAt = 200, headHash = "abc")
        val other = entry(id = 1, size = 500, index = 1, finishedAt = 100, headHash = "abc")
        assertEquals(1, OfflineDuplicateGuard.findEarlierDuplicate(current, listOf(other))?.id)
    }

    @Test
    fun findEarlierDuplicate_ignoresSameSizeButDifferentHeadHash() {
        // 同体积但首段内容不同：两部不同的片子撞了体积，不是串流
        val current = entry(id = 2, size = 500, index = 2, finishedAt = 200, headHash = "aaa")
        val other = entry(id = 1, size = 500, index = 1, finishedAt = 100, headHash = "bbb")
        assertNull(OfflineDuplicateGuard.findEarlierDuplicate(current, listOf(other)))
    }

    @Test
    fun findEarlierDuplicate_fallsBackToSizeWhenHashMissing() {
        // 一方没有指纹（文件已被删/读失败）时退化为只比体积，宁可多判一次重复
        val current = entry(id = 2, size = 500, index = 2, finishedAt = 200, headHash = "aaa")
        val other = entry(id = 1, size = 500, index = 1, finishedAt = 100, headHash = "")
        assertEquals(1, OfflineDuplicateGuard.findEarlierDuplicate(current, listOf(other))?.id)
    }
}
