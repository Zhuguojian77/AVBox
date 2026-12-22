package com.zpro.avbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeroRatingTest {

    @Test
    fun doubanWinsWhenPresent() {
        // 豆瓣优先于 TMDB：有豆瓣分时以豆瓣为准
        val r = resolveHeroRating(tmdbRating = 8.4, doubanScore = "9.1", siteNote = "8.8分")
        assertEquals("9.1", r?.text)
        assertEquals(RatingSource.Douban, r?.source)
    }

    @Test
    fun doubanBlankFallsThroughToTmdb() {
        val r = resolveHeroRating(tmdbRating = 8.4, doubanScore = "", siteNote = "8.8分")
        assertEquals("8.4", r?.text)
        assertEquals(RatingSource.Tmdb, r?.source)
    }

    @Test
    fun doubanOutOfRangeFallsThroughToTmdb() {
        // 豆瓣分超过 10 属脏数据，不能顶掉 TMDB
        val r = resolveHeroRating(tmdbRating = 7.6, doubanScore = "88", siteNote = null)
        assertEquals("7.6", r?.text)
        assertEquals(RatingSource.Tmdb, r?.source)
    }

    @Test
    fun tmdbZeroFallsThroughToSite() {
        // TMDb 命中但 vote_average 为 0（无评分）不算有效值
        val r = resolveHeroRating(tmdbRating = 0.0, doubanScore = null, siteNote = "8.8分")
        assertEquals("8.8", r?.text)
        assertEquals(RatingSource.Site, r?.source)
    }

    @Test
    fun tmdbNullFallsThroughToSite() {
        val r = resolveHeroRating(tmdbRating = null, doubanScore = null, siteNote = "7.5分")
        assertEquals("7.5", r?.text)
        assertEquals(RatingSource.Site, r?.source)
    }

    @Test
    fun doubanAloneIsUsed() {
        val r = resolveHeroRating(tmdbRating = null, doubanScore = "7.5", siteNote = null)
        assertEquals("7.5", r?.text)
        assertEquals(RatingSource.Douban, r?.source)
    }

    @Test
    fun siteNoteThatIsNotAScoreIsIgnored() {
        // 真机上 vod_remarks 绝大多数是这类文本，不能被当成评分
        assertNull(resolveHeroRating(null, null, "HD"))
        assertNull(resolveHeroRating(null, null, "完结"))
        assertNull(resolveHeroRating(null, null, "共2个盘"))
        assertNull(resolveHeroRating(null, null, "更新至24"))
        assertNull(resolveHeroRating(null, null, "4K原盘REMUX"))
    }

    @Test
    fun siteNoteScoreFormsAreParsed() {
        assertEquals("8.2", resolveHeroRating(null, null, "8.2分")?.text)
        assertEquals("9.1", resolveHeroRating(null, null, "评分9.1")?.text)
        assertEquals("7.7", resolveHeroRating(null, null, "7.7")?.text)
    }

    @Test
    fun nothingAvailableReturnsNull() {
        assertNull(resolveHeroRating(null, null, null))
        assertNull(resolveHeroRating(0.0, "  ", "HD"))
    }

    @Test
    fun doubanScoreFormsAreNormalized() {
        assertEquals("8.7", normalizeDoubanScore("8.7"))
        assertEquals("8.7", normalizeDoubanScore("8.7分"))
        assertEquals("8.7", normalizeDoubanScore("评分8.7"))
        assertEquals("8.0", normalizeDoubanScore("8"))
        assertNull(normalizeDoubanScore(""))
        assertNull(normalizeDoubanScore(null))
        assertNull(normalizeDoubanScore("暂无"))
        assertNull(normalizeDoubanScore("0"))
        assertNull(normalizeDoubanScore("10.1"))
    }
}
