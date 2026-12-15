package com.zpro.avbox.data

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 剧集名「净化」规则（纯函数，可直接单测）。
 *
 * 站点 / 网盘给的名字常常长这样：
 * ```
 * [351MB]斗破苍穹第4季 1080p 斗破第4季 第02集.mp4
 * [3.96GB]某片.2026.中英字幕.2160p.WEB-DL.mkv
 * ```
 * 净化后**只留「集号 / 年份 + 字幕 + 体积」**，其余字样（剧名、编码、片源、发布组、
 * 语言轨、`.mp4` 后缀……）全部丢掉：
 * ```
 * S04E02[351MB]          // 有明确季号：S04 + E02
 * E01[312MB]             // 只有集数（含 `01_4K.mp4` 这种「名字只剩一个数字」）：集数一律带 E
 * 2026 2160P中英字幕[3.96GB]  // 没有集号 = 电影，保留清晰度（清晰度在字幕前）
 * ```
 *
 * 设计取舍：
 * - **只做展示与下载命名**，绝不改 `VodInfo.seriesMap`。集名是历史续播、缓存命中、
 *   字幕/弹幕缓存键的对齐依据（见 `DetailViewModel.buildFullItems` 的注释），
 *   物理改名会让这些全部错位。
 * - **集数一律带 `E` 前缀**（`01集` → `E01`）；季号只认明确标记（`第4季` / `第四季` /
 *   `S04` / `Season 4`），没有季号就只输出 `E01`，不凭空造 `S01`。
 * - **有集号 = 剧集**：丢弃清晰度（`1080p` / `4K`）等噪声。
 *   **没有集号 = 电影/单片**：保留清晰度字样。
 * - 什么都不剩时原样返回 —— 宁可不净化，也不能把集名变成空串。
 */
object EpisodeNameCleaner {

    /** 显式季标记：`第4季`、`第 4 季`、`Season 4`、`S04`。 */
    private val SeasonPatterns = listOf(
        Regex("第\\s*(\\d{1,2})\\s*季"),
        Regex("season\\s*(\\d{1,2})", RegexOption.IGNORE_CASE),
        // 尾部边界不用 `\b`：`S04中字` 这种紧跟汉字的名字里，`4` 与 `中` 之间没有词边界。
        Regex("(?<![a-z])s(\\d{1,2})(?=\\s*e\\d|[^0-9a-zA-Z]|$)", RegexOption.IGNORE_CASE),
    )

    /** 中文数字季标记：`第四季`、`第十二季`。 */
    private val ChineseSeasonPattern = Regex("第\\s*([一二三四五六七八九十]{1,3})\\s*季")

    /** 显式集标记：`S04E02`、`EP02`、`E02`、`第02集`、`第 2 话/話/期/回`。 */
    private val EpisodePatterns = listOf(
        Regex("(?<![a-z])s\\d{1,2}\\s*[._-]?\\s*e(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        // `EP02` / `EP.02` 允许分隔符；裸 `E` 不允许 —— 否则 `The 100` 里的 "e 100"
        // 会被当成第 100 集，盖掉真正的 `第2集` 标记。
        Regex("(?<![a-z])ep[\\s._-]*(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        Regex("(?<![a-z])e(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        Regex("第\\s*(\\d{1,4})\\s*[集话話期回]"),
        Regex("(\\d{1,4})\\s*[集话話期回]"),
    )

    /** 中文数字集标记：`第十二集`、`第二话`。 */
    private val ChineseEpisodePatterns = listOf(
        Regex("第\\s*([一二三四五六七八九十百零〇两]{1,4})\\s*[集话話期回]"),
        Regex("([一二三四五六七八九十百零〇两]{1,3})\\s*[集话話期回]"),
    )

    /** 年份（`2026`）。没有集号的作品靠它保底：`2026 2160P中英字幕[3.96GB]`。 */
    private val YearPattern = Regex("(?<!\\d)((?:19|20)\\d{2})(?!\\d)")

    /**
     * 字幕 / 双语标记：**保留**在净化结果里。
     * 按长度从长到短排列，保证 `中英字幕` 不会被拆成 `中字`。
     */
    private val SubtitlePattern = Regex(
        "中英双字|中英字幕|中英双语|简繁中字|简体中字|中文字幕|简中|繁中|中字|双语|双字",
    )

    /**
     * 清晰度：`1080P`、`2160P`、`4K`。电影保留它，剧集丢弃。
     *
     * ⚠️ 边界必须用 ASCII 显式断言，**不能用 `\b`**：Java 的 `\b` 把汉字也算 word 字符，
     * `1080p中英字幕` 里 `p` 与 `中` 之间不算词边界 ⇒ 匹配失败 ⇒ 电影丢掉清晰度
     * （真机：`[3.96GB]2026.1080p中英字幕` → `2026中英字幕[3.96GB]`；
     * 而 `1080p.中字` 因为 `p` 后面是点，反而能匹配上，所以只有一部分名字出问题）。
     */
    private val ResolutionPattern = Regex(
        "(?<![0-9a-z])\\d{3,4}[pi](?![a-z])|(?<![0-9a-z])[48]k(?![a-z])",
        RegexOption.IGNORE_CASE,
    )

    /** 带括号的体积：`[351MB]`、`(1.2GB)`、`【3.96GB】`、`[351M]`。 */
    private val BracketedSize = Regex(
        "[\\[(【]\\s*(\\d+(?:\\.\\d+)?)\\s*([kmgt]i?b|[kmg])\\s*[\\])】]",
        RegexOption.IGNORE_CASE,
    )

    /** 不带括号、但带 `B` 单位的体积（`312MB`）：裸 `M`/`G` 不收，避免误伤清晰度数字。 */
    private val BareSize = Regex(
        "(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*([kmgt]i?b)(?![a-z0-9])",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 编码 / 来源 / 音轨 / 封装等噪声标记，兜底分支里整体抹掉。
     * 清晰度（`1080p` / `4K`）**不在此列**：没有集号的一律按电影处理，要保留。
     */
    private val NoiseTokens = listOf(
        // 这里同样不用 `\b`：紧跟汉字时 `\b` 不成立，标记会漏在名字里。
        Regex("(?<![0-9a-z])[hx]\\.?26[45](?![0-9a-z])", RegexOption.IGNORE_CASE),
        Regex("(?<![0-9a-z])(?:hevc|avc|av1|xvid)(?![0-9a-z])", RegexOption.IGNORE_CASE),
        Regex("(?<![0-9a-z])(?:web-?dl|webrip|blu-?ray|bdrip|hdtv|dvdrip|remux)(?![0-9a-z])", RegexOption.IGNORE_CASE),
        Regex("(?<![0-9a-z])(?:aac|ac-?3|e-?ac-?3|ddp?\\d(?:\\.\\d)?|flac|opus|truehd|atmos|dts(?:-hd)?)(?![0-9a-z])", RegexOption.IGNORE_CASE),
        Regex("(?<![0-9a-z])hdr(?![a-z])", RegexOption.IGNORE_CASE),
        Regex("\\.(?:mp4|mkv|avi|flv|ts|m3u8|mov|wmv|rmvb|webm|iso)$", RegexOption.IGNORE_CASE),
    )

    /**
     * 语言 / 质量等修饰词，兜底分支里剥掉（字幕标记不在此列）。
     *
     * ⚠️ 复合词要按「长的在前、完整词条」排：只写 `高码` 会把 `高码率` 削成 `率`，
     * 名字里就会残留一个孤零零的「率」字。
     */
    private val NoiseWords = Regex(
        "(?:国语|粤语|国粤双语|英语|日语|韩语|高清|超清|蓝光|杜比视界|杜比全景声|杜比" +
            "|未删减|无删减|完整版|修复版|重制版|加长版|高码率|码率|高码|高帧率|帧率|高帧" +
            "|内封|内嵌|外挂)",
    )

    private val MultiSpace = Regex("\\s{2,}")

    /** 括号字符 / 分隔符：`stripNoise`、`bareEpisodeOf` 每次净化都会用到，必须预编译。 */
    private val BracketChars = Regex("[\\[\\]()【】{}]")
    private val DotUnderscore = Regex("[._]+")
    private val SpacedDash = Regex("\\s*-\\s*")

    /** 独立的数字 token（1~3 位）⇒ 当作集数，如 `01_4K`、`此看 K 22-4K`。 */
    private val BareEpisodePattern = Regex("\\d{1,3}")

    private class SizeHit(val raw: String, val tag: String)

    /** 名字 → 净化结果（纯函数）。选集列表几百集时，同一批名字会被反复净化。 */
    private val cleanCache: MutableMap<String, String> = ConcurrentHashMap()
    private const val CleanCacheLimit = 2048

    /**
     * 净化一个名字。
     *
     * @param name 原始名（可能带剧名、体积、清晰度、`.mp4` 后缀）
     * @return 净化后的短名；无法识别任何有效信息时返回剥过噪声的原名
     */
    fun clean(name: String?): String {
        val raw = name?.trim().orEmpty()
        if (raw.isEmpty()) return raw
        cleanCache[raw]?.let { return it }
        val cleaned = cleanUncached(raw)
        // 上限到了整体清空：缓存只省重复计算，不是正确性依赖。
        if (cleanCache.size >= CleanCacheLimit) cleanCache.clear()
        cleanCache[raw] = cleaned
        return cleaned
    }

    private fun cleanUncached(raw: String): String {
        val size = findSize(raw)
        val subtitle = findBy(SubtitlePattern, raw).orEmpty()
        val episode = findEpisode(raw)
        if (episode != null) {
            // 有集数 = 剧集：集号一律带 E；只有明确季号才加 S；清晰度丢弃。
            val seasonPart = findSeason(raw)?.let { "S" + pad(it) }.orEmpty()
            return seasonPart + "E" + pad(episode) + subtitle + sizePart(size)
        }

        // 没有集号 = 电影/单片：保留年份与清晰度（`2026 2160P中英字幕[3.96GB]`）。
        val year = YearPattern.find(raw)?.groupValues?.getOrNull(1)
        if (year != null) {
            val resolution = findBy(ResolutionPattern, raw)?.uppercase(Locale.ROOT).orEmpty()
            return joinTokens(year, resolution, subtitle) + sizePart(size)
        }

        // 剥完体积/清晰度/字幕/噪声后还剩下的**独立数字 token**（`01_4K`、`此看 K 22-4K`）就是集数。
        // 必须放在年份之后：`2026` 这种整串就是数字的名字要先按年份当电影，不能变成 E2026。
        val bareEpisode = bareEpisodeOf(raw, size?.raw)
        if (bareEpisode != null) return "E" + pad(bareEpisode) + subtitle + sizePart(size)

        // 兜底：连年份都没有，只剥编码/来源/后缀等噪声，保留可读主体（含清晰度）。
        val body = stripNoise(raw, size?.raw)
        if (body.isNotEmpty()) return body + sizePart(size)
        return raw
    }

    /**
     * 找「独立数字 token」当集数：1~3 位，且必须被分隔符/空白隔开。
     *
     * 只看 token 边界，不看 `\b`：`127小时` 这种数字和汉字粘连的是片名的一部分（电影名），
     * 不能当集号。有多个候选时取**最后一个** —— 集号通常紧挨着清晰度那一侧。
     */
    private fun bareEpisodeOf(text: String, sizeRaw: String?): Int? {
        val rest = stripNoise(text, sizeRaw)
            .replace(ResolutionPattern, " ")
            .replace(SubtitlePattern, " ")
            .replace(BracketChars, " ")
            .replace(MultiSpace, " ")
            .trim()
        if (rest.isEmpty()) return null
        val tokens = rest.split(' ')
        for (i in tokens.indices.reversed()) {
            val token = tokens[i]
            if (BareEpisodePattern.matches(token)) return token.toIntOrNull()
        }
        return null
    }

    private fun sizePart(size: SizeHit?): String = size?.tag.orEmpty()

    private fun pad(value: Int): String = value.toString().padStart(2, '0')

    private fun findBy(pattern: Regex, text: String): String? = pattern.find(text)?.value

    /**
     * 电影形态拼接：相邻两段都以数字开头时补一个空格，
     * 避免 `2026` + `1080P` 粘成 `20261080P`。
     */
    private fun joinTokens(vararg tokens: String): String {
        val builder = StringBuilder()
        for (token in tokens) {
            if (token.isEmpty()) continue
            if (builder.isNotEmpty() && builder.last().isDigit() && token[0].isDigit()) builder.append(' ')
            builder.append(token)
        }
        return builder.toString()
    }

    private fun findEpisode(text: String): Int? {
        for (pattern in EpisodePatterns) {
            val value = pattern.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
            if (value >= 0) return value
        }
        for (pattern in ChineseEpisodePatterns) {
            val value = pattern.find(text)?.groupValues?.getOrNull(1)?.let(::chineseNumber) ?: continue
            if (value >= 0) return value
        }
        return null
    }

    private fun findSeason(text: String): Int? {
        for (pattern in SeasonPatterns) {
            val value = pattern.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
            if (value > 0) return value
        }
        val chinese = ChineseSeasonPattern.find(text)?.groupValues?.getOrNull(1) ?: return null
        return chineseNumber(chinese)?.takeIf { it > 0 }
    }

    /** 中文数字 → 整数：支持 `十二` / `二十` / `二十一` / `一百零二` 这类常见写法。 */
    private fun chineseNumber(text: String): Int? {
        var total = 0
        var current = 0
        for (ch in text) {
            when (ch) {
                '零', '〇' -> Unit
                '一' -> current = 1
                '二', '两' -> current = 2
                '三' -> current = 3
                '四' -> current = 4
                '五' -> current = 5
                '六' -> current = 6
                '七' -> current = 7
                '八' -> current = 8
                '九' -> current = 9
                '十' -> {
                    total += (if (current == 0) 1 else current) * 10
                    current = 0
                }
                '百' -> {
                    total += (if (current == 0) 1 else current) * 100
                    current = 0
                }
                else -> return null
            }
        }
        return (total + current).takeIf { it >= 0 }
    }

    private fun findSize(text: String): SizeHit? {
        val match = BracketedSize.find(text) ?: BareSize.find(text) ?: return null
        val value = match.groupValues.getOrNull(1).orEmpty()
        val unit = normalizeUnit(match.groupValues.getOrNull(2).orEmpty())
        if (value.isEmpty() || unit.isEmpty()) return null
        return SizeHit(match.value, "[$value$unit]")
    }

    /** `mb` / `mib` / `m` 统一成 `MB` 形态。 */
    private fun normalizeUnit(raw: String): String {
        val upper = raw.uppercase(Locale.ROOT).replace("I", "")
        if (upper.isEmpty()) return ""
        return if (upper.endsWith("B")) upper else upper + "B"
    }

    /** 只做噪声清理（不要求能解析出集号），兜底分支使用。 */
    private fun stripNoise(text: String, sizeRaw: String?): String {
        var body = text
        if (sizeRaw != null) body = body.replace(sizeRaw, " ")
        for (pattern in NoiseTokens) body = body.replace(pattern, " ")
        body = body.replace(NoiseWords, " ")
        // 点/下划线/连字符是名字里的分隔符（`Some.Show.1080p`），统一压成空格。
        body = body.replace(DotUnderscore, " ")
        body = body.replace(SpacedDash, " ")
        return body.replace(MultiSpace, " ").trim().trim('-', '_', '.', ' ').trim()
    }
}
