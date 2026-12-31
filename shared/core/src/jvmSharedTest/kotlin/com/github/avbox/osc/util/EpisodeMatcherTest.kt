package com.github.avbox.osc.util

import com.github.avbox.osc.bean.VodInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class EpisodeMatcherTest {

    private fun series(name: String): VodInfo.VodSeries = VodInfo.VodSeries(name, "http://example/$name")

    private fun seriesList(vararg names: String): List<VodInfo.VodSeries> =
        names.map { series(it) }

    private fun vod(flagNames: List<String>, vararg mapFlags: String): VodInfo = VodInfo(
        seriesFlags = ArrayList(flagNames.map { VodInfo.VodSeriesFlag(it) }),
        seriesMap = LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>().apply {
            for (flag in mapFlags) put(flag, seriesList("第1集").toMutableList())
        },
    )

    @Test
    fun episodeNumber_fromCommonNameForms() {
        assertEquals(12, EpisodeMatcher.extractEpisodeNumber("第12集"))
        assertEquals(12, EpisodeMatcher.extractEpisodeNumber("第 12 集"))
        assertEquals(12, EpisodeMatcher.extractEpisodeNumber("EP12"))
        assertEquals(12, EpisodeMatcher.extractEpisodeNumber("E12"))
        assertEquals(12, EpisodeMatcher.extractEpisodeNumber("12"))
    }

    @Test
    fun episodeNumber_ignoresYearBracketsAndQuality() {
        assertEquals(5, EpisodeMatcher.extractEpisodeNumber("[1080P] 第5集"))
        assertEquals(8, EpisodeMatcher.extractEpisodeNumber("影片名 (2024) 第08集"))
        assertEquals(1000, EpisodeMatcher.extractEpisodeNumber("名侦探柯南 2024 第1000集"))
        assertEquals(2, EpisodeMatcher.extractEpisodeNumber("S01E02"))
        assertEquals(90, EpisodeMatcher.extractEpisodeNumber("[DZAUU]90_4K.mp4[677.96MB]"))
        assertEquals(93, EpisodeMatcher.extractEpisodeNumber("[DZAUU]93_4K.mkv"))
    }

    @Test
    fun episodeNumber_keepsLeadingNumberBeforeTrailingTags() {
        assertEquals(177, EpisodeMatcher.extractEpisodeNumber("[1.3GB]177 4K.mp4 [斗-罗-大陆！2]"))
        assertEquals(177, EpisodeMatcher.extractEpisodeNumber("177 4K.mp4 斗-罗-大陆！2"))
        assertEquals(176, EpisodeMatcher.extractEpisodeNumber("176 4K.mp4 斗-罗-大陆！2"))
        assertEquals(5, EpisodeMatcher.extractEpisodeNumber("5 1080P.mkv"))
    }

    @Test
    fun episodeNumber_keepsBracketedEpisodeMarker() {
        assertEquals(10, EpisodeMatcher.extractEpisodeNumber("【第10集】"))
        assertEquals(10, EpisodeMatcher.extractEpisodeNumber("（第10集）"))
    }

    @Test
    fun episodeNumber_withoutNumber_isMinusOne() {
        assertEquals(-1, EpisodeMatcher.extractEpisodeNumber(null))
        assertEquals(-1, EpisodeMatcher.extractEpisodeNumber(""))
        assertEquals(-1, EpisodeMatcher.extractEpisodeNumber("抢先版"))
        assertEquals(-1, EpisodeMatcher.extractEpisodeNumber("【测试】1080P"))
    }

    @Test
    fun matchScore_exactNameWins() {
        assertEquals(100, EpisodeMatcher.episodeMatchScore("第3集", 3, "第3集"))
        assertEquals(100, EpisodeMatcher.episodeMatchScore("Final", -1, "final"))
    }

    @Test
    fun matchScore_sameEpisodeNumber() {
        assertEquals(80, EpisodeMatcher.episodeMatchScore("第3集", 3, "第3话"))
        assertEquals(0, EpisodeMatcher.episodeMatchScore("第3集", 3, "第5集"))
    }

    @Test
    fun matchScore_containsNameOnlyWhenNoEpisodeNumber() {
        assertEquals(70, EpisodeMatcher.episodeMatchScore("正片", -1, "正片 上"))
        assertEquals(60, EpisodeMatcher.episodeMatchScore("正片 上", -1, "正片"))
        assertEquals(0, EpisodeMatcher.episodeMatchScore("正", -1, "正片"))
        assertEquals(0, EpisodeMatcher.episodeMatchScore("正片", -1, "正"))
    }

    @Test
    fun matchScore_emptyInputs() {
        assertEquals(0, EpisodeMatcher.episodeMatchScore(null, -1, "x"))
        assertEquals(0, EpisodeMatcher.episodeMatchScore("x", -1, null))
        assertEquals(0, EpisodeMatcher.episodeMatchScore("", 3, ""))
    }

    @Test
    fun blankNames_areTreatedAsEmpty() {
        assertEquals(-1, EpisodeMatcher.extractEpisodeNumber("   "))
        assertEquals(0, EpisodeMatcher.episodeMatchScore(" ", -1, "第1集"))
        assertEquals(2, EpisodeMatcher.sameEpisodeIndex(series("  "), seriesList("第1集", "第2集", "第3集"), 2))
    }

    @Test
    fun sameEpisodeIndex_matchesByEpisodeNumber() {
        val targets = seriesList("第1集", "第3集", "第5集")
        assertEquals(1, EpisodeMatcher.sameEpisodeIndex(series("第3集"), targets, 0))
    }

    @Test
    fun sameEpisodeIndex_tieKeepsFirstCandidate() {
        val targets = seriesList("第3话", "EP3")
        assertEquals(0, EpisodeMatcher.sameEpisodeIndex(series("第3集"), targets, 0))
    }

    @Test
    fun sameEpisodeIndex_exactNameBeatsEarlierEpisodeNumber() {
        assertEquals(1, EpisodeMatcher.sameEpisodeIndex(series("第3集"), seriesList("EP3", "第3集"), 0))
    }

    @Test
    fun sameEpisodeIndex_containsMatchWhenNoEpisodeNumber() {
        assertEquals(0, EpisodeMatcher.sameEpisodeIndex(series("正片"), seriesList("正片 上", "其他"), 1))
    }

    @Test
    fun sameEpisodeIndex_noMatch_fallsBackAndClamps() {
        val targets = seriesList("第1集", "第2集")
        assertEquals(1, EpisodeMatcher.sameEpisodeIndex(series("第99集"), targets, 5))
        assertEquals(0, EpisodeMatcher.sameEpisodeIndex(series("第99集"), targets, -3))
    }

    @Test
    fun sameEpisodeIndex_degenerateInputs() {
        val targets = seriesList("第1集", "第2集", "第3集")
        assertEquals(0, EpisodeMatcher.sameEpisodeIndex(series("第3集"), null, 0))
        assertEquals(0, EpisodeMatcher.sameEpisodeIndex(series("第3集"), seriesList(), 0))
        assertEquals(0, EpisodeMatcher.sameEpisodeIndex(series("第3集"), seriesList("第9集"), 0))
        assertEquals(1, EpisodeMatcher.sameEpisodeIndex(null, targets, 1))
        assertEquals(2, EpisodeMatcher.sameEpisodeIndex(VodInfo.VodSeries(), targets, 9))
    }

    @Test
    fun lineFlags_seriesFlagsFirstThenRemainingMapKeys() {
        val info = vod(
            listOf("线路A", "", "线路B", "线路A"),
            "线路B", "线路A", "线路C", "",
        )
        assertEquals(listOf("线路A", "线路B", "线路C"), EpisodeMatcher.lineFlagsInDisplayOrder(info))
    }

    @Test
    fun lineFlags_nullVodOrMap_isEmpty() {
        assertEquals(0, EpisodeMatcher.lineFlagsInDisplayOrder(null).size)
        assertEquals(0, EpisodeMatcher.lineFlagsInDisplayOrder(VodInfo()).size)
    }

    @Test
    fun lineFlagIndex_foundAndMissing() {
        val flags = listOf("线路A", "线路B")
        assertEquals(1, EpisodeMatcher.lineFlagIndex(flags, "线路B"))
        assertEquals(-1, EpisodeMatcher.lineFlagIndex(flags, "线路C"))
        assertEquals(-1, EpisodeMatcher.lineFlagIndex(null, "线路A"))
        assertEquals(-1, EpisodeMatcher.lineFlagIndex(flags, null))
        assertEquals(-1, EpisodeMatcher.lineFlagIndex(flags, ""))
    }

    @Test
    fun episodeNumber_seasonNumberDoesNotWin() {
        assertEquals(10, EpisodeMatcher.extractEpisodeNumber("斗破第2季 斗破第2季 第10集_4K.mp4"))
        assertEquals(9, EpisodeMatcher.extractEpisodeNumber("斗破苍穹第1-4季/斗破第2季 第09集_4K.mp4"))
        assertEquals(11, EpisodeMatcher.extractEpisodeNumber("斗破第1季 第11集_4K.mp4"))
        assertEquals(6, EpisodeMatcher.extractEpisodeNumber("斗破苍穹年番第3季 第06集"))
    }

    @Test
    fun episodeNumber_ignoresSeasonRangeAndLatinForms() {
        assertEquals(12, EpisodeMatcher.extractEpisodeNumber("斗破苍穹第1-4季 第12集_4K.mp4"))
        assertEquals(7, EpisodeMatcher.extractEpisodeNumber("Show Season 2 Episode 7"))
        assertEquals(3, EpisodeMatcher.extractEpisodeNumber("S02E03"))
    }

    @Test
    fun episodeNumber_ignoresFpsHdrAndDuplicateMarker() {
        assertEquals(
            -1,
            EpisodeMatcher.extractEpisodeNumber(
                "[16.9GB]Dear.You.2026.2160p.HQ.WEB-DL.60fps.H.265.DDP2.0(1).mp4【G 给-阿嬷-的-情书】",
            ),
        )
        assertEquals(-1, EpisodeMatcher.extractEpisodeNumber("某片 4K HDR10 60FPS 5.1声道 DDP2.0(1).mp4"))
        assertEquals(-1, EpisodeMatcher.extractEpisodeNumber("某片 2160p.HQ.WEB-DL.60fps.x265"))
        assertEquals(
            5,
            EpisodeMatcher.extractEpisodeNumber("[16.9GB]某片.2026.2160p.60fps.H.265.DDP2.0(1).mp4 第05集"),
        )
        assertEquals(12, EpisodeMatcher.extractEpisodeNumber("某片 4K HDR 60FPS 第12集"))
    }

    @Test
    fun episodeNumber_releaseGroupDigitsAreNotConcatenated() {
        assertEquals(2, EpisodeMatcher.extractEpisodeNumber("[2.2GB]02_4K.mp4【G-广州13行】"))
    }

    @Test
    fun episodeNumber_cleanerContextStillResolves() {
        assertEquals(2, EpisodeMatcher.extractEpisodeNumber(EpisodeNameCleaner.clean("斗破苍穹第4季 第02集")))
        assertEquals(4, EpisodeMatcher.extractEpisodeNumber(EpisodeNameCleaner.clean("某剧 第4季 第4集")))
        assertEquals(-1, EpisodeMatcher.extractEpisodeNumber(EpisodeNameCleaner.clean("[1GB]4K_HDR_60内封双语.mkv")))
    }
}
