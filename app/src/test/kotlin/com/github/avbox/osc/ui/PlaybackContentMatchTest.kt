package com.github.avbox.osc.ui

import com.github.avbox.osc.bean.VodInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackContentMatchTest {

    private fun series(name: String, url: String) = VodInfo.VodSeries(name, url)

    private fun vod(flag: String, list: List<VodInfo.VodSeries>, index: Int = 0): VodInfo {
        val map = LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>()
        map[flag] = list.toMutableList()
        return VodInfo(
            id = "1",
            name = "紫色大丽花",
            playFlag = flag,
            playIndex = index,
            seriesMap = map,
        )
    }

    @Test
    fun sameSeriesMap_comparesByValueAcrossInstances() {
        val a = vod("line", listOf(series("E01", "http://a/1"), series("E02", "http://a/2")))
        val b = vod("line", listOf(series("E01", "http://a/1"), series("E02", "http://a/2")))
        assertTrue(PlaybackContentMatch.sameSeriesMap(a.seriesMap, b.seriesMap))
        assertFalse(PlaybackContentMatch.sameSeriesMap(a.seriesMap, null))
        assertNull(null)
    }

    @Test
    fun sameSeriesMap_falseWhenNamesOrUrlsDiffer() {
        val a = vod("line", listOf(series("E01", "http://a/1")))
        val b = vod("line", listOf(series("S01E01", "http://a/1")))
        val c = vod("line", listOf(series("E01", "http://a/2")))
        assertFalse(PlaybackContentMatch.sameSeriesMap(a.seriesMap, b.seriesMap))
        assertFalse(PlaybackContentMatch.sameSeriesMap(a.seriesMap, c.seriesMap))
    }

    @Test
    fun resolveTarget_prefersExactNameWhenEpisodeNumberDuplicated() {
        // 源站混用 E01 与 S01E01 两条都解析为第 1 集的条目：
        // 播放器在 E01（下标 1），不能被按集号映射回下标 0 的 S01E01。
        val playing = vod("line", listOf(series("S01E01", "http://a/s1"), series("E01", "http://a/e1")), index = 1)
        val info = vod("line", listOf(series("S01E01", "http://a/s1"), series("E01", "http://a/e1")))
        assertEquals("line" to 1, PlaybackContentMatch.resolveTarget(playing, info, null))
    }

    @Test
    fun resolveTarget_usesCacheSourceIndexMapping() {
        // 缓存入口压缩列表（只有第 1、3 集）→ 源站全量：按缓存记录的源站集号对齐。
        val playing = vod(
            "line",
            listOf(series("E01", "file:///cache/1"), series("E03", "file:///cache/3")),
            index = 1,
        )
        val info = vod(
            "line",
            listOf(series("S01E01", "http://a/1"), series("S01E02", "http://a/2"), series("S01E03", "http://a/3")),
        )
        assertEquals("line" to 2, PlaybackContentMatch.resolveTarget(playing, info, listOf(0, 2)))
    }

    @Test
    fun resolveTarget_keepsSameIndexWhenDuplicateNumberAndNameDiffers() {
        // 缓存集名是净化名、全量集名是原始名：无法精确匹配时，同下标恰为同一集号则保持下标。
        val playing = vod("line", listOf(series("E01", "file:///1"), series("E02", "file:///2")), index = 1)
        val info = vod("line", listOf(series("S01E01", "http://a/1"), series("S01E02", "http://a/2")))
        assertEquals("line" to 1, PlaybackContentMatch.resolveTarget(playing, info, null))
    }

    @Test
    fun resolveTarget_fallsBackToUniqueEpisodeNumber() {
        val playing = vod("line", listOf(series("E03", "file:///3")), index = 0)
        val info = vod(
            "line",
            listOf(series("S01E01", "http://a/1"), series("S01E02", "http://a/2"), series("S01E03", "http://a/3")),
        )
        assertEquals("line" to 2, PlaybackContentMatch.resolveTarget(playing, info, null))
    }
}
