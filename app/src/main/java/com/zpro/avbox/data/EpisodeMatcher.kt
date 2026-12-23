package com.zpro.avbox.data

import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.util.AppLog
import java.util.ArrayList
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

object EpisodeMatcher {

    private fun isEmpty(text: String?): Boolean {
        return text == null || text.length == 0
    }

    // ---- 集号解析 ----
    //
    // ⚠️ 这几条正则必须预编译：`extractEpisodeNumber` 在选集列表里是 O(集数) 调用
    // （切线路时的 `sameEpisodeIndex` 逐集打分、详情页 `episodeNumbers`、选集高亮），
    // 原先每次调用都现场 `Regex(...)`/`Pattern.compile`：几百集时一次切换要编译上千次正则，
    // 主线程直接被拖住。下面的结果缓存再把重复解析省掉。
    private val BracketNoise = Regex("\\[.*?\\]|\\(.*?\\)")
    private val YearNoise = Regex("\\b(19|20)\\d{2}\\b")
    private val QualityNoise = Regex("2160p|1080p|720p|480p|4k|h26[45]|x26[45]|mp4")
    private val SeasonRangeNoise = Regex("第\\s*\\d{1,3}\\s*[-~至]\\s*\\d{1,3}\\s*季")
    private val SeasonCnNoise = Regex("第\\s*\\d{1,3}\\s*季")
    private val SeasonEnNoise = Regex("season\\s*\\d{1,3}")
    private val SeasonShortNoise = Regex("s\\d{1,2}(?=e\\d)")
    private val MarkedEpisode = Regex("(?:第\\s*(\\d{1,4})\\s*[集话話期回]|ep\\s*(\\d{1,4})|e(\\d{1,4})\\b)")
    private val FallbackEpisode = Pattern.compile("(?i)(?:ep|\\u7b2c|e|[\\-\\.\\s])\\s?(\\d{1,4})")
    private val NonDigit = Regex("\\D+")

    /** 集名 → 集号（纯函数，同一批名字会被反复问；上限满了整体清空，不做精细淘汰）。 */
    private val numberCache: MutableMap<String, Int> = ConcurrentHashMap()
    private const val NumberCacheLimit = 2048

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
        if (currentSeries == null || currentSeries.name.isNullOrEmpty()) {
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
        if (currentName.isNullOrEmpty() || targetName.isNullOrEmpty()) {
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

    @JvmStatic
    fun extractEpisodeNumber(name: String?): Int {
        if (isEmpty(name)) {
            return -1
        }
        val raw = name ?: return -1
        numberCache[raw]?.let { return it }
        val number = parseEpisodeNumber(raw)
        // 上限到了整体清空：缓存只是省重复解析，不是正确性依赖。
        if (numberCache.size >= NumberCacheLimit) numberCache.clear()
        numberCache[raw] = number
        return number
    }

    private fun parseEpisodeNumber(raw: String): Int {
        try {
            // 先复用净化规则剔掉所有「带数字但不是集号」的标签（FPS / HDR10 / 位深 / 声道 /
            // 码率 / 日期 / 体积 / 重复下载标记 `(1)` / 带后缀清晰度 / 季号 / 编码 / 来源 …）。
            // 不这么做时 `...WEB-DL.60fps.H.265.DDP2.0(1).mp4` 会把 `60fps` 的 60 当成第 60 集。
            var text = EpisodeNameCleaner.stripEpisodeNoiseForMatch(raw)
            text = text.replace(BracketNoise, "")
            text = text.replace(YearNoise, "")
            text = text.lowercase(Locale.ROOT).replace(QualityNoise, "")
            // 「第 N 季」是季号不是集号：剧名里常见（如「斗破苍穹第1-4季 斗破第2季 第09集」），
            // 若直接取第一个数字会得到季号 2，导致选集高亮与播放位置错位。先把季号整体抹掉。
            text = text.replace(SeasonRangeNoise, " ")
            text = text.replace(SeasonCnNoise, " ")
            text = text.replace(SeasonEnNoise, " ")
            text = text.replace(SeasonShortNoise, " ")
            // 明确的集标记优先：`第12集/话/期/回`、`EP12`、`E12`
            val marked = MarkedEpisode.find(text)
            if (marked != null) {
                val group = marked.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
                if (!group.isNullOrEmpty()) return Integer.parseInt(group)
            }
            val matcher = FallbackEpisode.matcher(text)
            if (matcher.find()) {
                return Integer.parseInt(matcher.group(1))
            }
            // 兜底只取**第一段**数字：此前是 `text.replace(NonDigit, "")` 把剩余数字全拼起来，
            // 例如 `02` 和 `【G-广州13行】` 的 `13` 拼成 `213`（真机集号取成 213）。
            val firstDigits = text.split(NonDigit).firstOrNull { it.isNotEmpty() }
            if (!firstDigits.isNullOrEmpty()) {
                return Integer.parseInt(firstDigits)
            }
        } catch (ignored: Exception) {
            AppLog.d("EpisodeMatcher", "episode number extract failed, name=$raw")
        }
        return -1
    }
}
