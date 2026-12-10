package com.zpro.avbox.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 历史入口续播时的「集名 → 集号」折算。
 *
 * 背景（真机日志 `entry=cache autoPlay=true` 后立刻 `autoplay index=0`）：
 * 历史记录里的 `playFlag` 可能属于**另一条线路**（典型是当初在缓存条目上播的），
 * 那条线路在当前详情里不存在，`playIndex` 直接套用就会落到第 0 集。
 *
 * 同时历史记录的 `seriesMap` / `seriesFlags` 是被序列化排除的，能拿到的只有 `playNote`，
 * 且源站集名形如 `[825.87MB] 斗破第3季 斗破第3季 第12集_4K.mp4` ——
 * 精确字符串相等永远命中不了，必须按集号匹配。
 */
class HistoryResumeMatchTest {

    private val sourceNames = listOf(
        "[825.87MB] 斗破第3季 斗破第3季 第12集_4K.mp4",
        "[443.18MB] 斗破第3季 斗破第3季 第13集_4K.mp4",
        "[330.70MB] 斗破第3季 斗破第3季 第14集_4K.mp4",
    )

    /** 与 DetailViewModel.resolveHistoryResume 内的 matchIndex 同口径。 */
    private fun matchIndex(list: List<String>, note: String?): Int {
        val episodeName = note?.takeIf { it.isNotEmpty() } ?: return -1
        val target = EpisodeMatcher.extractEpisodeNumber(episodeName)
        if (target > 0) {
            val byNumber = list.indexOfFirst {
                EpisodeMatcher.extractEpisodeNumber(it) == target
            }
            if (byNumber >= 0) return byNumber
        }
        val exact = list.indexOfFirst { it == episodeName }
        if (exact >= 0) return exact
        val key = episodeName.trim()
        if (key.isEmpty()) return -1
        return list.indexOfFirst { name -> name.contains(key) || key.contains(name) }
    }

    @Test
    fun shortNote_matchesFullSourceNameByEpisodeNumber() {
        // 历史里存的是短集名（或干脆只是「第13集」），源站是带体积前缀的完整集名。
        assertEquals(1, matchIndex(sourceNames, "第13集"))
        assertEquals(1, matchIndex(sourceNames, "斗破第3季 第13集"))
    }

    @Test
    fun fullSourceName_matchesItself() {
        assertEquals(2, matchIndex(sourceNames, sourceNames[2]))
    }

    @Test
    fun unknownEpisode_returnsMiss() {
        // 没命中时必须返回 -1，让调用方保留原值，而不是错误地落到第 0 集。
        assertEquals(-1, matchIndex(sourceNames, "第99集"))
    }

    @Test
    fun blankNote_isMiss() {
        assertEquals(-1, matchIndex(sourceNames, ""))
        assertEquals(-1, matchIndex(sourceNames, null))
    }

    @Test
    fun episodeNumberIgnoresSeasonAndResolution() {
        // 季号 / 分辨率 / 体积前缀都不能干扰集号提取。
        assertEquals(12, EpisodeMatcher.extractEpisodeNumber(sourceNames[0]))
        assertEquals(14, EpisodeMatcher.extractEpisodeNumber("[330.70MB] 斗破第3季 斗破第3季 第14集_1080P.mp4"))
    }
}
