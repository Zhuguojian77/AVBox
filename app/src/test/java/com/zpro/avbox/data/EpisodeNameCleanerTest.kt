package com.zpro.avbox.data

import org.junit.Assert.assertEquals
import org.junit.Test

class EpisodeNameCleanerTest {

    @Test
    fun userExample_seasonEpisodeAndSize() {
        val raw = "[351MB]斗破苍穹第4季 1080p 斗破第4季 第02集.mp4"
        // 有明确季号 ⇒ S04 + E02；剧名/清晰度/重复季名全部丢掉。
        assertEquals("S04E02[351MB]", EpisodeNameCleaner.clean(raw))
    }

    @Test
    fun bareEpisode_getsEPrefixWithoutSeason() {
        // 只有集数：集号一律带 E，不凭空补 S01。
        assertEquals("E01", EpisodeNameCleaner.clean("01集"))
        assertEquals("E02", EpisodeNameCleaner.clean("第2集 4K"))
        assertEquals("E00", EpisodeNameCleaner.clean("某剧 第00集"))
    }

    @Test
    fun chineseSeasonAndEpisode_areParsed() {
        assertEquals("S04E12", EpisodeNameCleaner.clean("斗破苍穹 第四季 - 第 12 集 1080P H265.mp4"))
        assertEquals("E12", EpisodeNameCleaner.clean("某剧 第十二集 1080P"))
    }

    @Test
    fun episodeName_dropsResolution() {
        // 带集数 = 剧集：1080p / 4K 这类清晰度字样必须去掉。
        assertEquals("S02E07", EpisodeNameCleaner.clean("Some.Show.S02E07.2160p.WEB-DL.mkv"))
        assertEquals("E05", EpisodeNameCleaner.clean("某剧 第5集 4K 1080p.mp4"))
    }

    @Test
    fun movie_keepsResolutionBeforeSubtitle() {
        // 没有集号 = 电影：保留清晰度，且清晰度排在字幕前面，体积挪到末尾。
        assertEquals(
            "2026 2160P中英字幕[3.96GB]",
            EpisodeNameCleaner.clean("[3.96GB]某片.2026.中英字幕.2160p.WEB-DL.mkv"),
        )
        assertEquals(
            "2026 4K中英字幕[1.2GB]",
            EpisodeNameCleaner.clean("某片 2026 中英字幕 4K [1.2GB].mp4"),
        )
        // 年份与清晰度都以数字开头时补一个空格，避免粘成 `20261080P`。
        assertEquals("2026 1080P", EpisodeNameCleaner.clean("某片.2026.1080p.mkv"))
        // 用户反馈的原串（带 .mp4）：电影必须保留 1080p。
        assertEquals(
            "2026 1080P中英字幕[3.96GB]",
            EpisodeNameCleaner.clean("[3.96GB]2026.1080p 中英字幕"),
        )
        assertEquals(
            "2026 1080P中英字幕[3.96GB]",
            EpisodeNameCleaner.clean("[3.96GB]2026.1080p 中英字幕.mp4"),
        )
    }

    @Test
    fun movieResolution_isKeptWhenTouchingChinese() {
        // `1080p` 后面直接跟汉字（没有分隔符）时也必须匹配上：Java 的 `\b` 在这里不成立，
        // 之前会整段丢掉清晰度（真机：`2026.1080p中英字幕` → `2026中英字幕[3.96GB]`）。
        assertEquals(
            "2026 1080P中英字幕[3.96GB]",
            EpisodeNameCleaner.clean("[3.96GB]2026.1080p中英字幕.mp4"),
        )
        assertEquals(
            "2026 1080P中字[2.15GB]",
            EpisodeNameCleaner.clean("[2.15GB]2026.1080p.中字.mp4"),
        )
        assertEquals(
            "2026 4K中文字幕[1.2GB]",
            EpisodeNameCleaner.clean("[1.2GB]2026.4K中文字幕.mp4"),
        )
        // 剧集分支同样不能因为汉字紧邻就把标记留在名字里。
        assertEquals("S02E07中字", EpisodeNameCleaner.clean("Some.Show.S02E07.2160p中字.mkv"))
    }

    @Test
    fun bareNumberOnly_isEpisode() {
        // 剥完体积/清晰度/字幕/噪声后只剩一个数字 ⇒ 这就是集数。
        assertEquals("E01[2.65GB]", EpisodeNameCleaner.clean("[2.65GB]01_4K.mp4"))
        assertEquals("E01", EpisodeNameCleaner.clean("01.mp4"))
        assertEquals("E01中字[1.2GB]", EpisodeNameCleaner.clean("[1.2GB]01_中字_4K.mp4"))
        assertEquals("E12[800MB]", EpisodeNameCleaner.clean("[800MB]12.2160p.mkv"))
    }

    @Test
    fun standaloneNumberToken_isEpisode() {
        // 片名/品牌字样后面跟着一个独立数字：数字就是集号，前面的字样当噪声丢掉。
        assertEquals("E22[1.42GB]", EpisodeNameCleaner.clean("[1.42GB]此看 K 22-4K.mkv"))
        assertEquals("E05[900MB]", EpisodeNameCleaner.clean("[900MB]Some Brand K 05 - 2160p.mkv"))
        // 年份优先：整串以年份开头时仍按电影处理。
        assertEquals("2026 4K[1.2GB]", EpisodeNameCleaner.clean("[1.2GB]2026 4K.mp4"))
    }

    @Test
    fun titleStartingWithNumber_staysMovie() {
        // 片名以数字开头、但剥完噪声后不是纯数字 ⇒ 仍是电影，保留清晰度。
        assertEquals("127小时 4K[1.2GB]", EpisodeNameCleaner.clean("[1.2GB]127小时.4K.mp4"))
        assertEquals("1917 1080P[2GB]", EpisodeNameCleaner.clean("[2GB]1917.1080p.mp4"))
    }

    @Test
    fun qualityWord_isRemovedWhole() {
        // `高码率` 必须整词删掉：只删 `高码` 会在名字里留一个孤零零的 `率`。
        assertEquals("4K[4.00GB]", EpisodeNameCleaner.clean("[4.00GB]4K 高码率.mp4"))
        assertEquals("4K[4.00GB]", EpisodeNameCleaner.clean("[4.00GB]4K 高帧率.mp4"))
        assertEquals("1080p[2GB]", EpisodeNameCleaner.clean("[2GB]1080p 码率.mp4"))
    }

    @Test
    fun subtitleTagIsKept() {
        assertEquals("E01中字", EpisodeNameCleaner.clean("剧名 第1集 国语 中字 1080P"))
    }

    @Test
    fun noEpisodeNoYear_fallsBackToReadableName() {
        // 既无集号也无年份：只剥噪声，至少不能残留 `.mp4`。
        assertEquals("斗破苍穹 特别篇", EpisodeNameCleaner.clean("斗破苍穹 特别篇.mp4"))
        assertEquals("斗破苍穹 特别篇", EpisodeNameCleaner.clean("斗破苍穹 特别篇"))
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
