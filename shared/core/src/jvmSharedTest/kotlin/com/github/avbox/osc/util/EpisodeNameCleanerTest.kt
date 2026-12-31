package com.github.avbox.osc.util

import org.junit.Assert.assertEquals
import org.junit.Test

class EpisodeNameCleanerTest {

    @Test
    fun episodeRoute_onlySeasonEpisodeAndSize() {
        val raw = "[351MB]斗破苍穹第4季 1080p 斗破第4季 第02集.mp4"
        assertEquals("S04E02[351MB]", EpisodeNameCleaner.clean(raw))
        // 剧集分支不能再残留字幕、清晰度、FPS、编码等任何字样。
        assertEquals("S02E07", EpisodeNameCleaner.clean("Some.Show.S02E07.2160p中字.mkv"))
        assertEquals("E01[1.2GB]", EpisodeNameCleaner.clean("[1.2GB]某剧 第1集 中英双字 4K HDR 60FPS.mp4"))
        assertEquals("S01E02", EpisodeNameCleaner.clean("某剧 S01 第02集 杜比 中字"))
    }

    @Test
    fun episodeWithoutSeason_keepsOnlyE() {
        assertEquals("E01", EpisodeNameCleaner.clean("01集"))
        assertEquals("E02", EpisodeNameCleaner.clean("第2集 4K"))
        assertEquals("E00", EpisodeNameCleaner.clean("某剧 第00集"))
        assertEquals("E03", EpisodeNameCleaner.clean("某剧 第3集"))
    }

    @Test
    fun chineseSeasonAndEpisode_areParsed() {
        assertEquals("S04E12", EpisodeNameCleaner.clean("斗破苍穹 第四季 - 第 12 集 1080P H265.mp4"))
        assertEquals("E12", EpisodeNameCleaner.clean("某剧 第十二集 1080P"))
    }

    @Test
    fun multipleNumbers_useFirstIndependentNumber() {
        // 显式集标优先，多个显式标记按出现位置取首个。
        assertEquals("E01", EpisodeNameCleaner.clean("某剧 01 02 1080p.mp4"))
        assertEquals("E02", EpisodeNameCleaner.clean("某剧 第02集 第03集"))
        // 没有显式集标时，剥离体积/清晰度/年份/FPS 等标签后取首个独立数字。
        assertEquals("E05", EpisodeNameCleaner.clean("某剧 2024 05 1080p.mp4"))
        assertEquals("E03", EpisodeNameCleaner.clean("某剧 1080p 60FPS 4K 03"))
        assertEquals("S02E05", EpisodeNameCleaner.clean("某剧 S02 05 1080p"))
        assertEquals("E22[1.42GB]", EpisodeNameCleaner.clean("[1.42GB]此看 K 22-4K.mkv"))
        assertEquals("E05[900MB]", EpisodeNameCleaner.clean("[900MB]Some Brand K 05 - 2160p.mkv"))
    }

    @Test
    fun bareNumberOnly_isEpisode() {
        assertEquals("E01[2.65GB]", EpisodeNameCleaner.clean("[2.65GB]01_4K.mp4"))
        assertEquals("E01", EpisodeNameCleaner.clean("01.mp4"))
        assertEquals("E01[1.2GB]", EpisodeNameCleaner.clean("[1.2GB]01_中字_4K.mp4"))
        assertEquals("E12[800MB]", EpisodeNameCleaner.clean("[800MB]12.2160p.mkv"))
    }

    @Test
    fun fpsAndDigitsInsideTags_areNotEpisodes() {
        // 60FPS / 60帧不能被当成第 60 集。
        assertEquals("4K 60FPS[1GB]", EpisodeNameCleaner.clean("某片 60FPS 4K [1GB].mp4"))
        assertEquals("4K HDR 60FPS", EpisodeNameCleaner.clean("某片 60 FPS HDR10 4K.mp4"))
        assertEquals("4K 60FPS", EpisodeNameCleaner.clean("某片 60帧 4K"))
        assertEquals("4K 60FPS", EpisodeNameCleaner.clean("某片 1080p60fps 2160p"))
        // HDR10 / 10bit / 5.1声道里的数字同样不能当集号。
        assertEquals("4K HDR[1GB]", EpisodeNameCleaner.clean("某片 HDR10 10bit 5.1声道 4K [1GB]"))
        assertEquals("4K 杜比", EpisodeNameCleaner.clean("某片 Dolby 5.1 4K"))
    }

    @Test
    fun movie_normalizesTagsInFixedOrderOnceEach() {
        assertEquals(
            "4K HDR 60FPS 杜比 中英[1GB]",
            EpisodeNameCleaner.clean(
                "某片 4K 4K 2160p HDR HDR10 60FPS 60FPS 杜比全景声 杜比 中英字幕 中字 [1GB].mp4",
            ),
        )
        // 固定顺序：清晰度 → HDR → FPS → 杜比 → 字幕。
        assertEquals(
            "4K HDR 60FPS 杜比 中英[1GB]",
            EpisodeNameCleaner.clean("某片 中字 中英字幕 杜比 60FPS HDR 4K [1GB]"),
        )
        assertEquals(
            "4K 杜比 中字[800MB]",
            EpisodeNameCleaner.clean("某片 杜比视界 Dolby Atmos 中文字幕 2160p [800MB]"),
        )
        assertEquals(
            "1080P 中英[3.96GB]",
            EpisodeNameCleaner.clean("[3.96GB]某片.2026.中英字幕.1080p.WEB-DL.mkv"),
        )
    }

    @Test
    fun movie_resolutionNormalizedAndHighestKept() {
        assertEquals("4K 中英[3.96GB]", EpisodeNameCleaner.clean("[3.96GB]某片.2026.中英字幕.2160p.WEB-DL.mkv"))
        assertEquals("4K 中英[1.2GB]", EpisodeNameCleaner.clean("某片 2026 中英字幕 4K [1.2GB].mp4"))
        assertEquals("1080P", EpisodeNameCleaner.clean("某片.2026.1080p.mkv"))
        assertEquals("4K[1.2GB]", EpisodeNameCleaner.clean("某片 1080p 4K [1.2GB].mp4"))
        assertEquals("1080P 中英[3.96GB]", EpisodeNameCleaner.clean("[3.96GB]2026.1080p 中英字幕"))
        assertEquals("1080P 中英[3.96GB]", EpisodeNameCleaner.clean("[3.96GB]2026.1080p 中英字幕.mp4"))
    }

    @Test
    fun movieResolution_isKeptWhenTouchingChinese() {
        // `1080p` 后面直接跟汉字（没有分隔符）时也必须匹配上。
        assertEquals(
            "1080P 中英[3.96GB]",
            EpisodeNameCleaner.clean("[3.96GB]2026.1080p中英字幕.mp4"),
        )
        assertEquals(
            "1080P 中字[2.15GB]",
            EpisodeNameCleaner.clean("[2.15GB]2026.1080p.中字.mp4"),
        )
        assertEquals(
            "4K 中字[1.2GB]",
            EpisodeNameCleaner.clean("[1.2GB]2026.4K中文字幕.mp4"),
        )
        // `4KHDR` 紧贴也要拆出两个标签。
        assertEquals("4K HDR", EpisodeNameCleaner.clean("某片 4KHDR"))
    }

    @Test
    fun userExamples_bareFpsAndBareResolution() {
        assertEquals("4K HDR 60FPS 中英[1GB]", EpisodeNameCleaner.clean("[1GB]4K_HDR_60内封双语.mkv"))
        assertEquals("1080P[1GB]", EpisodeNameCleaner.clean("[1GB]1080.mp4 【啊么】"))
    }

    @Test
    fun bareFps_requiresTagWordAndDoesNotBecomeEpisode() {
        // 只有紧跟 内封/外挂 等标签词时才把裸 60 当帧率（见上面用户用例）。
        assertEquals("4K 60FPS[1GB]", EpisodeNameCleaner.clean("[1GB]4K_60内封.mp4"))
        // 只有 4K 等画面标签时不能确定是帧率：真的第 60 / 120 集不能被误判。
        assertEquals("E60", EpisodeNameCleaner.clean("某片 4K 60"))
        assertEquals("E60[1GB]", EpisodeNameCleaner.clean("[1GB]4K_60.mp4"))
        assertEquals("E120", EpisodeNameCleaner.clean("某剧 4K 120"))
        // 单独一个 60 没有标签上下文：仍按集号处理。
        assertEquals("E60", EpisodeNameCleaner.clean("某剧 60"))
        // 量词后缀不是帧率。
        assertEquals("4K", EpisodeNameCleaner.clean("某片 4K 60秒"))
        // 体积里的 60 不能被当成帧率。
        assertEquals("某片[60MB]", EpisodeNameCleaner.clean("[60MB]某片.mkv"))
    }

    @Test
    fun bareResolution_isNormalizedWithoutSuffix() {
        assertEquals("1080P", EpisodeNameCleaner.clean("某片 1080"))
        assertEquals("1080P", EpisodeNameCleaner.clean("某片 1080.mp4"))
        assertEquals("4K", EpisodeNameCleaner.clean("某片 2160"))
        assertEquals("720P", EpisodeNameCleaner.clean("某片 720p"))
    }

    @Test
    fun bare720_usesNeighbourContext() {
        // 单集列表（默认无上下文）：裸 720 就是清晰度 720P。
        assertEquals("720P", EpisodeNameCleaner.clean("720"))
        assertEquals("720P[1GB]", EpisodeNameCleaner.clean("[1GB]720.mp4"))
        assertEquals("720P", EpisodeNameCleaner.clean("720", listOf("720"), 0))
        assertEquals("480P", EpisodeNameCleaner.clean("某剧 480"))
        // 单集列表下 720 被判成清晰度后剥掉，剩下的 05 才是集号。
        assertEquals("E05", EpisodeNameCleaner.clean("某剧 720 05"))

        // 多集列表且相邻集也出现同一个 720：是整组共享清晰度标签 ⇒ 720P。
        val shared = listOf("某剧 720 [1GB]", "某剧 720 [2GB]", "某剧 720 [3GB]")
        assertEquals("720P[2GB]", EpisodeNameCleaner.clean("某剧 720 [2GB]", shared, 1))
        assertEquals("720P", EpisodeNameCleaner.clean("720", listOf("前 720", "720"), 1))
        assertEquals("720P", EpisodeNameCleaner.clean("720", listOf("720", "后 720P"), 0))

        // 多集列表、上下集都不含 720，但总集数 12 < 720：不可能是第 720 集 ⇒ 仍按 720P。
        val shortSeries = MutableList(12) { "第${it + 1}集" }
        shortSeries[5] = "720"
        assertEquals("720P", EpisodeNameCleaner.clean("720", shortSeries, 5))
        assertEquals("E05", EpisodeNameCleaner.clean("某剧 720 05", listOf("前", "某剧 720 05", "后"), 1))

        // 总集数 >= 当前数字且相邻集都不含 720：才按集号处理。
        val longSeries = MutableList(720) { "第${it + 1}集" }
        longSeries[719] = "720"
        assertEquals("E720", EpisodeNameCleaner.clean("720", longSeries, 719))
        // 边界：总集数 480 恰好等于 480，不算「小于」，且邻居不含 480 ⇒ 按集号。
        val fourEighty = MutableList(480) { "第${it + 1}集" }
        fourEighty[0] = "480"
        assertEquals("E480", EpisodeNameCleaner.clean("480", fourEighty, 0))
        // 总集数 479 < 480 ⇒ 清晰度。
        assertEquals("480P", EpisodeNameCleaner.clean("480", fourEighty.take(479), 0))

        // 多集列表、上下集都不含 720：裸 720 按集号处理（前提是总集数够大）。
        val isolated = MutableList(1000) { "第${it + 1}集" }
        isolated[719] = "720"
        isolated[720] = "第721集"
        isolated[721] = "第722集"
        assertEquals("E720", EpisodeNameCleaner.clean("720", isolated, 719))
        assertEquals("E720[1GB]", EpisodeNameCleaner.clean("[1GB]720.mp4", isolated, 719))

        // 缓存必须区分上下文：同一名字按单集/长列表不同结论，来回切都不能串。
        assertEquals("720P", EpisodeNameCleaner.clean("720"))
        assertEquals("E720", EpisodeNameCleaner.clean("720", isolated, 719))
        assertEquals("720P", EpisodeNameCleaner.clean("720"))
    }

    @Test
    fun hdrTouchingFps_isKept() {
        assertEquals("4K HDR 60FPS", EpisodeNameCleaner.clean("4KHQHDR60FPS"))
        assertEquals("4K HDR 60FPS", EpisodeNameCleaner.clean("4K HQ HDR 60FPS"))
        assertEquals("4K HDR", EpisodeNameCleaner.clean("4KHDR"))
    }

    @Test
    fun releaseGroupName_isNotEpisode() {
        // `2160p.HQ.WEB-DL.60fps.H.265` 里没有集号：分辨率/帧率/编码/来源都是标签或噪声。
        assertEquals("4K 60FPS[16.9GB]", EpisodeNameCleaner.clean("[16.9GB]Dear.You.2026.2160p.HQ.WEB-DL.60fps.H.265."))
        assertEquals("4K 60FPS[16.9GB]", EpisodeNameCleaner.clean("[16.9GB]Dear.You.2026.2160p.HQ.WEB-DL.60fps.H.265.mkv"))
        assertEquals("4K 60FPS[16.9GB]", EpisodeNameCleaner.clean("[16.9GB]Dear.You.2026.2160p.HQ.WEB-DL.60fps.x265."))
        // 完整名字：带重复下载标记 `(1)`、`.mp4` 与中文发布组名。
        assertEquals(
            "4K 60FPS[16.9GB]",
            EpisodeNameCleaner.clean(
                "[16.9GB]Dear.You.2026.2160p.HQ.WEB-DL.60fps.H.265.DDP2.0(1).mp4【G 给-阿嬷-的-情书】",
            ),
        )
    }

    @Test
    fun duplicateCopyMarker_isNotEpisode() {
        // Windows 复制同名文件产生的 `(1)` / `（2）` 不是集号。
        assertEquals("某片", EpisodeNameCleaner.clean("某片(1).mp4"))
        assertEquals("某片", EpisodeNameCleaner.clean("某片（2）.mp4"))
        assertEquals("4K 中字", EpisodeNameCleaner.clean("某片 4K 中字(1).mp4"))
        assertEquals("某片[1GB]", EpisodeNameCleaner.clean("[1GB]某片(1).mkv"))
    }

    @Test
    fun releaseGroupNameWithAudioAndBrackets_isHandled() {
        // DTS5.1 / DTS.5.1 里的 5.1 不能被裸集号扫描成 E01/E05。
        assertEquals(
            "4K 60FPS[21.8GB]",
            EpisodeNameCleaner.clean(
                "[21.8GB]All.Wishes.Come.True.2026.2160p.HQ.WEB-DL.60fps.H.265.DTS5.1.mp4【B 8-仙】",
            ),
        )
        // DV 归一为杜比；【⑧】整段视为发布组噪声。
        assertEquals(
            "4K HDR 60FPS 杜比[24.0GB]",
            EpisodeNameCleaner.clean(
                "[24.0GB]2026.2160p.60fps.HQ.WEB-DL.H265.DV.HDR.DTS.5.1.mkv【⑧】",
            ),
        )
        // 国英双语 → 中英；.mkv 与【中文名】都不要。
        assertEquals(
            "中英[4.4GB]",
            EpisodeNameCleaner.clean("[4.4GB]国英双语.mkv【蜘蛛侠4崭新之日(2026)】"),
        )
        // `01~4K` 里的 `~` 是分隔符：01 是集号，不能被 4K 抢走。
        assertEquals(
            "E01[977.1MB]",
            EpisodeNameCleaner.clean("[977.1MB]01~4K.mp4【Z 蒸蒸丨R日上 (2026)】"),
        )
    }

    @Test
    fun movie_doesNotKeepYearOrTitleWhenTagsExist() {
        // 年份不再保留。
        assertEquals("4K[1.2GB]", EpisodeNameCleaner.clean("[1.2GB]2026 4K.mp4"))
        assertEquals("4K[1.2GB]", EpisodeNameCleaner.clean("[1.2GB]127小时.4K.mp4"))
        assertEquals("1080P[2GB]", EpisodeNameCleaner.clean("[2GB]1917.1080p.mp4"))
        // 年份/日期不能残留数字被当集号。
        assertEquals("1080P", EpisodeNameCleaner.clean("某片 2026-01-01 1080p"))
    }

    @Test
    fun qualityWord_isRemovedWhole() {
        assertEquals("4K[4.00GB]", EpisodeNameCleaner.clean("[4.00GB]4K 高码率.mp4"))
        assertEquals("4K[4.00GB]", EpisodeNameCleaner.clean("[4.00GB]4K 高帧率.mp4"))
        assertEquals("1080P[2GB]", EpisodeNameCleaner.clean("[2GB]1080p 码率.mp4"))
    }

    @Test
    fun subtitleNormalization() {
        assertEquals("1080P 中字[1.2GB]", EpisodeNameCleaner.clean("某片 中字 1080P [1.2GB].mp4"))
        assertEquals("1080P 中英[1.2GB]", EpisodeNameCleaner.clean("某片 双语 1080P [1.2GB].mp4"))
        assertEquals("1080P 中英[1.2GB]", EpisodeNameCleaner.clean("某片 中英双字 1080P [1.2GB].mp4"))
        // 国粤双语是音轨不是字幕。
        assertEquals("1080P[1.2GB]", EpisodeNameCleaner.clean("某片 国粤双语 1080P [1.2GB].mp4"))
    }

    @Test
    fun noTags_fallsBackToReadableNameOrSize() {
        assertEquals("斗破苍穹 特别篇", EpisodeNameCleaner.clean("斗破苍穹 特别篇.mp4"))
        assertEquals("斗破苍穹 特别篇", EpisodeNameCleaner.clean("斗破苍穹 特别篇"))
        assertEquals("某片[1GB]", EpisodeNameCleaner.clean("某片[1GB].mkv"))
        assertEquals("某片[1GB]", EpisodeNameCleaner.clean("[1GB]某片.mkv"))
        assertEquals("[1GB]", EpisodeNameCleaner.clean("[1GB].mkv"))
        // 整名就是年份：没有标签时仍按原名保留。
        assertEquals("1917", EpisodeNameCleaner.clean("1917.mp4"))
    }

    @Test
    fun blankInput_returnsBlank() {
        assertEquals("", EpisodeNameCleaner.clean(""))
        assertEquals("", EpisodeNameCleaner.clean(null))
    }

    @Test
    fun cleanedName_stillResolvesEpisodeNumber() {
        // 历史记录会存净化名，续播要能从里面解析出集号，否则「继续看」会落回第 1 集。
        val cleaned = EpisodeNameCleaner.clean("[351MB]斗破苍穹第4季 1080p 斗破第4季 第02集.mp4")
        assertEquals(2, EpisodeMatcher.extractEpisodeNumber(cleaned))
        assertEquals(12, EpisodeMatcher.extractEpisodeNumber("E12"))
    }
}
