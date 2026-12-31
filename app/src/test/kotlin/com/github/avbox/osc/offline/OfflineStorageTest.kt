package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineStorageTest {

    @Test
    fun sanitize_replacesInvalidPathChars() {
        assertEquals("a_b_c", OfflineStorage.sanitize("a/b:c"))
        assertEquals("a_b", OfflineStorage.sanitize("a\\b"))
        assertEquals("x_y_z", OfflineStorage.sanitize("x*y?z"))
    }

    @Test
    fun sanitize_fallsBackToUnknownForBlank() {
        assertEquals("unknown", OfflineStorage.sanitize(null))
        assertEquals("unknown", OfflineStorage.sanitize(""))
        assertEquals("unknown", OfflineStorage.sanitize("   "))
    }

    @Test
    fun sanitize_truncatesLongNames() {
        assertEquals(50, OfflineStorage.sanitize("片".repeat(80)).length)
    }

    @Test
    fun episodeRelativePath_buildsThreeLevelsWithPaddedIndex() {
        assertEquals(
            "vid1_剧名/线路A/001_第1集",
            OfflineStorage.episodeRelativePath("vid1", "剧名", "线路A", 0, "第1集"),
        )
    }

    @Test
    fun episodeRelativePath_usesPlaceholdersForMissingParts() {
        assertEquals(
            "unknown_unknown/flag/010_unknown",
            OfflineStorage.episodeRelativePath(null, null, null, 9, null),
        )
    }

    @Test
    fun guessExt_handlesQueryAndFallback() {
        assertEquals("m3u8", OfflineStorage.guessExt("https://a/b/index.m3u8?x=1", "mp4"))
        assertEquals("mp4", OfflineStorage.guessExt("https://a/b/noext", "mp4"))
        assertEquals("mp4", OfflineStorage.guessExt("https://a/b/file.", "mp4"))
        assertEquals("mp4", OfflineStorage.guessExt(null, "mp4"))
        assertEquals("mp4", OfflineStorage.guessExt("https://a/b/x.verylongext", "mp4"))
    }

    @Test
    fun formatSizeText_matchesUnits() {
        assertEquals("0 B", OfflineStorage.formatSizeText(0))
        assertEquals("512 B", OfflineStorage.formatSizeText(512))
        assertEquals("1.0 KB", OfflineStorage.formatSizeText(1024))
        assertEquals("1.5 MB", OfflineStorage.formatSizeText((1.5 * 1024 * 1024).toLong()))
        assertEquals("1.00 GB", OfflineStorage.formatSizeText(1024L * 1024 * 1024))
    }

    @Test
    fun formatSpeedText_appendsPerSecondAndHidesZero() {
        assertEquals("", OfflineStorage.formatSpeedText(0))
        assertEquals("", OfflineStorage.formatSpeedText(-1))
        assertEquals("512 B/s", OfflineStorage.formatSpeedText(512))
        assertEquals("1.5 MB/s", OfflineStorage.formatSpeedText((1.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun cacheFileNames_areStable() {
        assertEquals("index.m3u8", OfflineStorage.LOCAL_PLAYLIST)
        assertTrue(OfflineStorage.SEGMENT_PREFIX == "seg_")
        assertTrue(OfflineStorage.PARTS_DIR_NAME.isNotEmpty())
    }

    @Test
    fun estimateSizeFromName_readsLeadingBracketHint() {
        // 真机夸父盘集名格式；这类源拿不到真实总长，进度条靠它当分母
        assertEquals(
            (701.98 * 1024 * 1024).toLong(),
            OfflineStorage.estimateSizeFromName("[701.98MB] D.陡.坡.沧.琼.念.反（2022） E180.mp3"),
        )
        assertEquals((2.74 * 1024 * 1024 * 1024).toLong(), OfflineStorage.estimateSizeFromName("[2.74GB] 八-仙 4K.mkv"))
        assertEquals((512.0 * 1024).toLong(), OfflineStorage.estimateSizeFromName("[512KB] a.mp4"))
    }

    @Test
    fun estimateSizeFromName_ignoresNonLeadingHints() {
        // 剧名/年份里的数字不能被当体积
        assertEquals(0L, OfflineStorage.estimateSizeFromName("斗破第4季1080P 第24集.mp4"))
        assertEquals(0L, OfflineStorage.estimateSizeFromName("D.陡.坡（2022）E180.mp3"))
        assertEquals(0L, OfflineStorage.estimateSizeFromName(null))
        assertEquals(0L, OfflineStorage.estimateSizeFromName(""))
        assertEquals(0L, OfflineStorage.estimateSizeFromName("[0MB] zero.mp4"))
    }
}
