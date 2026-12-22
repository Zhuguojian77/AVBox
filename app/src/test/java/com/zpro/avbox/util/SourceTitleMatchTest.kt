package com.zpro.avbox.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情页「换源」的片名匹配口径。
 *
 * 曾经用的是 `video.name?.trim() == searchTitle` 全等，各站点命名差异
 * （`【国剧】云初令.全集【虞书欣】`、`云初令(2026)`、`云初令 第01集`）会让这些源
 * 被整条丢掉，表现为「搜索页能搜到好几个源，详情页换源只剩当前一条」。
 */
class SourceTitleMatchTest {

    private fun same(a: String?, b: String?) = SourceTitleMatch.isSameTitle(a, b)

    @Test
    fun exactNameMatches() {
        assertTrue(same("云初令", "云初令"))
    }

    @Test
    fun bracketedDecorationMatches() {
        // 真机日志里出现过的形态
        assertTrue(same("【国剧】云初令.全集【虞书欣】", "云初令"))
        assertTrue(same("云初令(2026)", "云初令"))
        assertTrue(same("云初令（2026）", "云初令"))
    }

    @Test
    fun episodeSuffixIsIgnored() {
        assertTrue(same("云初令 第01集", "云初令"))
        assertTrue(same("云初令更新至24集", "云初令"))
    }

    @Test
    fun statusSuffixIsIgnored() {
        assertTrue(same("云初令全集", "云初令"))
        assertTrue(same("云初令完结", "云初令"))
    }

    @Test
    fun whitespaceAndPunctuationAreIgnored() {
        assertTrue(same(" 云初令 ", "云初令"))
        assertTrue(same("云 初 令", "云初令"))
        assertTrue(same("云初令！", "云初令"))
    }

    @Test
    fun differentYearIsRejected() {
        // 同名不同年份通常是不同作品（翻拍），不能混为一谈
        assertFalse(same("云初令2026", "云初令2019"))
    }

    @Test
    fun missingYearOnOneSideStillMatches() {
        // 大量源不写年份，缺年份时按同名处理
        assertTrue(same("云初令", "云初令2026"))
    }

    @Test
    fun differentTitlesAreRejected() {
        assertFalse(same("云初令", "心诉"))
        assertFalse(same("斗破苍穹年番", "斗破苍穹"))
    }

    @Test
    fun blankTitleNeverMatches() {
        assertFalse(same("", "云初令"))
        assertFalse(same(null, "云初令"))
        assertFalse(same("云初令", ""))
    }
}
