package com.github.avbox.osc.util

import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.util.AppLog
import java.util.ArrayList
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

object EpisodeMatcher {

    private fun isBlankOrNull(text: String?): Boolean {
        return text.isNullOrBlank()
    }

    @JvmStatic
    fun lineFlagsInDisplayOrder(vod: VodInfo?): List<String> {
        val lineFlags = ArrayList<String>()
        if (vod == null) {
            return lineFlags
        }
        val seriesMap = vod.seriesMap ?: return lineFlags
        val seriesFlags = vod.seriesFlags
        if (seriesFlags != null) {
            for (flag in seriesFlags) {
                val name = flag.name
                if (!name.isNullOrEmpty() && seriesMap.containsKey(name) && !lineFlags.contains(name)) {
                    lineFlags.add(name)
                }
            }
        }
        for (flag in seriesMap.keys) {
            if (!flag.isNullOrEmpty() && !lineFlags.contains(flag)) {
                lineFlags.add(flag)
            }
        }
        return lineFlags
    }

    @JvmStatic
    fun lineFlagIndex(lineFlags: List<String>?, currentFlag: String?): Int {
        if (lineFlags == null || currentFlag.isNullOrEmpty()) {
            return -1
        }
        for (i in lineFlags.indices) {
            if (currentFlag == lineFlags[i]) {
                return i
            }
        }
        return -1
    }

    @JvmStatic
    fun sameEpisodeIndex(currentSeries: VodInfo.VodSeries?, targetList: List<VodInfo.VodSeries>?, fallbackIndex: Int): Int {
        if (targetList == null || targetList.isEmpty()) {
            return 0
        }
        if (targetList.size == 1) {
            return 0
        }
        if (currentSeries == null || currentSeries.name.isNullOrBlank()) {
            return Math.max(0, Math.min(fallbackIndex, targetList.size - 1))
        }
        val currentEpisode = extractEpisodeNumber(currentSeries.name)
        var matchedIndex = -1
        var bestScore = 0
        for (i in targetList.indices) {
            val score = episodeMatchScore(currentSeries.name, currentEpisode, targetList[i].name)
            if (score > bestScore) {
                bestScore = score
                matchedIndex = i
            }
        }
        if (matchedIndex >= 0) {
            return matchedIndex
        }
        return Math.max(0, Math.min(fallbackIndex, targetList.size - 1))
    }

    @JvmStatic
    fun episodeMatchScore(currentName: String?, currentEpisode: Int, targetName: String?): Int {
        if (currentName.isNullOrBlank() || targetName.isNullOrBlank()) {
            return 0
        }
        if (targetName.equals(currentName, ignoreCase = true)) {
            return 100
        }
        if (currentEpisode >= 0 && extractEpisodeNumber(targetName) == currentEpisode) {
            return 80
        }
        val currentLower = currentName.lowercase(Locale.ROOT)
        val targetLower = targetName.lowercase(Locale.ROOT)
        if (currentEpisode < 0 && currentName.length >= 2 && targetLower.contains(currentLower)) {
            return 70
        }
        if (currentEpisode < 0 && targetName.length >= 2 && currentLower.contains(targetLower)) {
            return 60
        }
        return 0
    }

    private val numberCache: MutableMap<String, Int> = ConcurrentHashMap()
    private const val NumberCacheLimit = 2048

    @JvmStatic
    fun extractEpisodeNumber(name: String?): Int {
        if (isBlankOrNull(name)) {
            return -1
        }
        val raw = name ?: return -1
        numberCache[raw]?.let { return it }
        val number = parseEpisodeNumber(raw)
        if (numberCache.size >= NumberCacheLimit) numberCache.clear()
        numberCache[raw] = number
        return number
    }

    private fun parseEpisodeNumber(raw: String): Int {
        try {
            val cleaned = EpisodeNameCleaner.stripEpisodeNoiseForMatch(raw)
            parseEpisodeNumberFromCleaned(cleaned)?.let { return it }
        } catch (ignored: Exception) {
            AppLog.d("EpisodeMatcher", "episode number extract failed, name=$raw")
        }
        try {
            // 整段被发布组括号包住的集标（如 `【第10集】`）会被净化剥空，回退原文再解析。
            val stripped = parseEpisodeNumberLegacy(raw.replace(BRACKET_GROUP, ""))
            if (stripped >= 0) return stripped
            return parseEpisodeNumberLegacy(raw)
        } catch (ignored: Exception) {
            AppLog.d("EpisodeMatcher", "episode number extract failed, name=$raw")
        }
        return -1
    }

    private fun parseEpisodeNumberFromCleaned(cleaned: String): Int? {
        var text = cleaned.replace(BRACKET_GROUP, "")
        text = text.replace(YEAR_TOKEN, "")
        text = text.lowercase(Locale.ROOT).replace(QUALITY_TOKEN, "")
        text = text.replace(SEASON_RANGE_TOKEN, " ")
        text = text.replace(SEASON_CN_TOKEN, " ")
        text = text.replace(SEASON_EN_TOKEN, " ")
        text = text.replace(SEASON_SHORT_TOKEN, " ")
        val marked = MARKED_EPISODE.find(text)
        if (marked != null) {
            val group = marked.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            if (!group.isNullOrEmpty()) return group.toIntOrNull()
        }
        val matcher = FALLBACK_EPISODE.matcher(text)
        if (matcher.find()) {
            return matcher.group(1)?.toIntOrNull()
        }
        val firstDigits = text.split(NON_DIGIT).firstOrNull { it.isNotEmpty() }
        return firstDigits?.toIntOrNull()
    }

    private fun parseEpisodeNumberLegacy(text: String): Int {
        var cleaned = text.replace(YEAR_TOKEN, "")
        cleaned = cleaned.lowercase(Locale.ROOT).replace(QUALITY_TOKEN, "")
        cleaned = cleaned.replace(SIZE_TOKEN, "")
        val matcher = EPISODE_TOKEN.matcher(cleaned)
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1))
        }
        val number = DIGIT_RUN.find(cleaned)?.value
        if (!isBlankOrNull(number)) {
            return Integer.parseInt(number)
        }
        return -1
    }

    private val BRACKET_GROUP = Regex("\\[[^\\]]*\\]|\\([^)]*\\)|【[^】]*】|（[^）]*）")

    private val YEAR_TOKEN = Regex("\\b(19|20)\\d{2}\\b")

    private val QUALITY_TOKEN = Regex("2160p|1080p|720p|480p|4k|h26[45]|x26[45]|mp4")

    private val SIZE_TOKEN = Regex("\\d+(?:\\.\\d+)?\\s*(?:gb|mb|kb)")

    private val SEASON_RANGE_TOKEN = Regex("第\\s*\\d{1,3}\\s*[-~至]\\s*\\d{1,3}\\s*季") // i18n: keep(季范围标记)
    private val SEASON_CN_TOKEN = Regex("第\\s*(?:\\d{1,3}|[一二三四五六七八九十]{1,3})\\s*季") // i18n: keep(季标记)
    private val SEASON_EN_TOKEN = Regex("season\\s*\\d{1,3}")
    private val SEASON_SHORT_TOKEN = Regex("s\\d{1,2}(?=e\\d)")
    private val MARKED_EPISODE = Regex("(?:第\\s*(\\d{1,4})\\s*[集话話期回]|ep\\s*(\\d{1,4})|e(\\d{1,4})\\b)") // i18n: keep(集标记)
    private val FALLBACK_EPISODE = Pattern.compile("(?i)(?:^|ep|\\u7b2c|e|[-.\\s])\\s?(\\d{1,4})")
    private val NON_DIGIT = Regex("\\D+")

    private val EPISODE_TOKEN = Pattern.compile("(?i)(?:^|ep|\\u7b2c|e|[-.\\s])\\s?(\\d{1,4})")

    private val DIGIT_RUN = Regex("\\d+")
}
