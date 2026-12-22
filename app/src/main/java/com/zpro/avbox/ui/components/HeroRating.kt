package com.zpro.avbox.ui.components

import java.util.Locale

/**
 * 详情页评分的来源。
 *
 * 优先级固定为 [Douban] → [Tmdb] → [Site]，见 [resolveHeroRating]。
 */
internal enum class RatingSource {
    /** TMDB `vote_average`（0~10）。 */
    Tmdb,

    /** 站点接口 `vod_douban_score` 透传的豆瓣分。 */
    Douban,

    /** 站点自带评分——从 `vod_remarks`（`note`）里解析出来的分数。 */
    Site,
}

/** 评分 + 来源。来源用于在详情页画那枚来源图标。 */
internal data class HeroRating(val text: String, val source: RatingSource)

/**
 * 按 豆瓣 → TMDB → 站点自带的优先级取详情页评分。
 *
 * 三档都取不到时返回 null（详情页不画评分行）。
 *
 * 豆瓣优先于 TMDB 的原因：豆瓣是中文片的评分主口径，TMDb 对国产剧/网络电影的
 * 覆盖与分数都明显滞后；有豆瓣分时以它为准。
 *
 * ⚠️ 站点自带这一档必须复用 [ratingBadgeText] 的解析，而不是直接把 `note` 当分数：
 * `vod_remarks` 绝大多数是「HD」「完结」「共2个盘」这类文本，全量真机日志里没有一个是
 * 分数形态。直接展示会把备注当评分，来源图标也就成了误导。
 */
internal fun resolveHeroRating(
    tmdbRating: Double?,
    doubanScore: String?,
    siteNote: String?,
): HeroRating? {
    // 1. 豆瓣：只认能解析成 0~10 的数值
    normalizeDoubanScore(doubanScore)?.let {
        return HeroRating(it, RatingSource.Douban)
    }
    // 2. TMDB：0 或负数视为「没有」
    if (tmdbRating != null && tmdbRating > 0.0) {
        return HeroRating(String.format(Locale.US, "%.1f", tmdbRating), RatingSource.Tmdb)
    }
    // 3. 站点自带：必须能从备注里解析出分数（复用卡片徽标的同一套规则）
    //
    // ⚠️ 这里要**再验一次是数字**，不能直接用 [ratingBadgeText] 的返回值：
    // 那个函数有「都不匹配就原样返回」的兜底（首页徽标要显示「HD」「完结」这类备注），
    // 对详情页的评分是错的 —— 会把备注当成分数、再配一个「评」字来源图标，比不显示更糟。
    val siteText = ratingBadgeText(siteNote)
    if (!siteText.isNullOrBlank() && siteText.toDoubleOrNull() != null) {
        return HeroRating(siteText, RatingSource.Site)
    }
    return null
}

/**
 * 规整豆瓣评分原文。
 *
 * 源站常见形态：`"8.7"`、`"8.7分"`、`"评分8.7"`、`""`、`"0"`、`"暂无"`。
 * 只保留能解析成 (0, 10] 的数字，统一保留一位小数；其余一律返回 null。
 */
internal fun normalizeDoubanScore(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    val number = extractScoreNumber(text) ?: return null
    if (number <= 0.0 || number > 10.0) return null
    return String.format(Locale.US, "%.1f", number)
}

private val SCORE_IN_TEXT = Regex("(\\d+(?:\\.\\d+)?)")

private fun extractScoreNumber(text: String): Double? {
    text.toDoubleOrNull()?.let { return it }
    // 「8.7分」/「评分8.7」：取第一段数字
    return SCORE_IN_TEXT.find(text)?.groupValues?.get(1)?.toDoubleOrNull()
}
