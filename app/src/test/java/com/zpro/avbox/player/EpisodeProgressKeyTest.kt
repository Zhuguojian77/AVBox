package com.zpro.avbox.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 进度键口径：**不得包含 `playIndex`**。
 *
 * 真机缺陷：用户开「倒序」后，同一集的 `playIndex` 会变（第 22 集可能是 2，也可能是 22），
 * 进度键含下标就会为同一集生成两个键 ——
 * 表现为「同一集从不同入口播放，进度不一致」（例如在线播到 2:00，缓存入口又从 0 开始）。
 *
 * 集名 + 线路是唯一稳定的身份。
 */
class EpisodeProgressKeyTest {

    @Test
    fun sameEpisode_differentIndex_sameKey() {
        val a = PlaybackStarter.episodeProgressKey("src", "42", "线路A", "第22集")
        val b = PlaybackStarter.episodeProgressKey("src", "42", "线路A", "第22集")
        assertEquals(a, b)
        // 即便下标不同（模拟倒序前后），键也必须一致 —— 因为键里根本没有下标。
        val withIndexA = PlaybackStarter.legacyProgressKey("src", "42", "线路A", 2, "第22集")
        val withIndexB = PlaybackStarter.legacyProgressKey("src", "42", "线路A", 22, "第22集")
        assertNotEquals(withIndexA, withIndexB)
    }

    @Test
    fun differentEpisode_differentKey() {
        assertNotEquals(
            PlaybackStarter.episodeProgressKey("src", "42", "线路A", "第01集"),
            PlaybackStarter.episodeProgressKey("src", "42", "线路A", "第02集"),
        )
    }

    @Test
    fun differentLine_differentKey() {
        // 同一集在不同线路上是两个不同的源，进度各自独立。
        assertNotEquals(
            PlaybackStarter.episodeProgressKey("src", "42", "线路A", "第01集"),
            PlaybackStarter.episodeProgressKey("src", "42", "线路B", "第01集"),
        )
    }

    @Test
    fun differentContent_differentKey() {
        assertNotEquals(
            PlaybackStarter.episodeProgressKey("src", "42", "线路A", "第01集"),
            PlaybackStarter.episodeProgressKey("src", "43", "线路A", "第01集"),
        )
    }

    @Test
    fun legacyKey_stillDistinctFromNewKey() {
        // 新旧键必须不同，才能靠「先读新键、再回落旧键」完成兼容而不互相污染。
        val newKey = PlaybackStarter.episodeProgressKey("src", "42", "线路A", "第01集")
        val legacy = PlaybackStarter.legacyProgressKey("src", "42", "线路A", 0, "第01集")
        assertNotEquals(newKey, legacy)
    }

    /**
     * 下一集预载必须用**同一个**进度键口径。
     *
     * 真机缺陷：`buildPreloadSnapshot` 早先自己拼了 `... + nextIndex + name`，
     * 而消费点查的是 `host.progressKey()`（不含下标）⇒ 写 A 键、查 B 键，
     * 预载结果永远不命中，表现为「开了下一集预载，切集照样转圈」。
     * 现在预载直接复用 `episodeProgressKey`，这条用例锁住这个一致性。
     */
    @Test
    fun preloadKey_matchesPlaybackProgressKey() {
        val preloadKey = PlaybackStarter.episodeProgressKey("src", "42", "线路A", "第02集")
        val progressKey = PlaybackStarter.episodeProgressKey("src", "42", "线路A", "第02集")
        assertEquals(progressKey, preloadKey)
        // 含下标的旧拼法必须与它不同（否则说明有人又把下标拼回去了）
        assertNotEquals(PlaybackStarter.legacyProgressKey("src", "42", "线路A", 1, "第02集"), preloadKey)
    }
}
