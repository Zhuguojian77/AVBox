package com.github.avbox.osc.util

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 剧集名「净化」规则（纯函数，可直接单测）。
 *
 * 净化分为两条路线，互不混用：
 * - **剧集**（识别到集号）：只保留 `SxxExx` / `Exx` + 体积，例如
 *   `S04E02[351MB]`、`E01[312MB]`，不能再出现字幕、清晰度、年份等任何字样。
 * - **非剧集**（电影/单片）：只保留归一化标签 + 体积，顺序固定为
 *   `清晰度 → HDR → FPS → 杜比 → 字幕`，例如 `4K HDR 60FPS 杜比 中英[1GB]`。
 *   每个标签只出现一次，年份不保留；完全识别不到标签时回退到剥噪声后的原名。
 *
 * 设计取舍：
 * - **只做展示与下载命名**，绝不改 `VodInfo.seriesMap`。集名是历史续播、缓存命中、
 *   字幕/弹幕缓存键的对齐依据（见 `DetailViewModel.buildFullItems` 的注释），
 *   物理改名会让这些全部错位。
 * - **季号只认明确标记**（`第4季` / `第四季` / `S04` / `Season 4`），没有季号就只输出
 *   `E01`，不凭空造 `S01`。
 * - **集号优先级**：显式集标（`S04E02`、`EP02`、`E02`、`第02集`、`第十二集`）优先；
 *   没有显式集标时，剥掉体积/清晰度/FPS/HDR/字幕/年份/编码等标签后，取**首个**独立
 *   数字 token 作为集号（名字含多个数字时按首个匹配）。
 * - `60FPS` / `HDR10` / `10bit` / `5.1声道` 等带数字的标签必须整体识别并剔除，
 *   否则会被裸数字兜底误判成第 60 / 10 / 5 集。
 * - 什么都不剩时原样返回 —— 宁可不净化，也不能把集名变成空串。
 */
object EpisodeNameCleaner {

    /** 显式季标记：`第4季`、`第 4 季`、`Season 4`、`S04`。 */
    private val SeasonPatterns = listOf(
        Regex("第\\s*(\\d{1,2})\\s*季"), // i18n: keep(剧名净化正则匹配词)
        Regex("season\\s*(\\d{1,2})", RegexOption.IGNORE_CASE),
        // 尾部边界不用 `\b`：`S04中字` 这种紧跟汉字的名字里，`4` 与 `中` 之间没有词边界。
        Regex("(?<![a-z])s(\\d{1,2})(?=\\s*e\\d|[^0-9a-zA-Z]|$)", RegexOption.IGNORE_CASE),
    )

    /** 中文数字季标记：`第四季`、`第十二季`。 */
    private val ChineseSeasonPattern = Regex("第\\s*([一二三四五六七八九十]{1,3})\\s*季") // i18n: keep(剧名净化正则匹配词)

    /** 显式集标记：`S04E02`、`Episode 2`、`EP02`、`E02`、`第02集`、`第 2 话/話/期/回`。 */
    private val EpisodePatterns = listOf(
        Regex("(?<![a-z])s\\d{1,2}\\s*[._-]?\\s*e(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        // `EP02` / `EP.02` 允许分隔符；裸 `E` 不允许 —— 否则 `The 100` 里的 "e 100"
        // 会被当成第 100 集，盖掉真正的 `第2集` 标记。
        Regex("(?<![a-z])episode[\\s._-]*(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        Regex("(?<![a-z])ep[\\s._-]*(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        Regex("(?<![a-z])e(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        Regex("第\\s*(\\d{1,4})\\s*[集话話期回]"), // i18n: keep(剧名净化正则匹配词)
        Regex("(\\d{1,4})\\s*[集话話期回]"), // i18n: keep(剧名净化正则匹配词)
    )

    /** 中文数字集标记：`第十二集`、`第二话`。 */
    private val ChineseEpisodePatterns = listOf(
        Regex("第\\s*([一二三四五六七八九十百零〇两]{1,4})\\s*[集话話期回]"), // i18n: keep(剧名净化正则匹配词)
        Regex("([一二三四五六七八九十百零〇两]{1,3})\\s*[集话話期回]"), // i18n: keep(剧名净化正则匹配词)
    )

    /** 独立的数字 token（1~3 位）⇒ 当作集数，如 `01_4K`、`此看 K 22-4K`。 */
    private val BareEpisodePattern = Regex("\\d{1,3}")

    /**
     * 圆括号里不补零的短数字：`(1)`、`（2）`、`(12)`。
     *
     * 这是 Windows「复制同名文件」产生的重复下载标记，不是集号 ——
     * `[16.9GB]Dear.You.2026.2160p.HQ.WEB-DL.60fps.H.265.DDP2.0(1).mp4` 曾因此被净化成 `E01`。
     *
     * 只收**圆括号**且不补零：`[02]` 是常见番剧集标写法，`(01)` 也更像集号而不是重复标记。
     */
    private val DuplicateCopyPattern = Regex("[(（]\\s*(?!0\\d)(\\d{1,2})\\s*[)）]")

    /** 年份（`2026`）与完整日期：只用于兜底扫描时剔除，避免被当成集号。 */
    private val YearPattern = Regex("(?<!\\d)((?:19|20)\\d{2})(?!\\d)")
    private val DatePattern = Regex(
        "(?<!\\d)(?:19|20)\\d{2}\\s*[-/.年]\\s*\\d{1,2}\\s*[-/.月]\\s*\\d{1,2}\\s*日?(?!\\d)", // i18n: keep(剧名净化正则匹配词)
    )

    /**
     * 清晰度：`1080P`、`2160P`、`4K`。归一化时 `2160p`/`4K` → `4K`，`4320p`/`8K` → `8K`。
     *
     * ⚠️ 边界必须用 ASCII 显式断言，**不能用 `\b`**：Java 的 `\b` 把汉字也算 word 字符，
     * `1080p中英字幕` 里 `p` 与 `中` 之间不算词边界 ⇒ 匹配失败。
     */
    private val ResolutionPattern = Regex(
        "(?<![0-9a-z])(\\d{3,4}[pi]|[48]k)" +
            "(?=(?:hdr|dv|dolby|atmos|sdr|uhd|web|blu|bd|remux|hevc|avc|h\\.?26|x26|10bit|fps|hq|hd|fhd)|[^A-Za-z]|$)",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 不带后缀的 4 位裸清晰度：`1080` → `1080P`、`2160` → `4K`。
     */
    private val BareResolutionPattern = Regex(
        "(?<![0-9a-z])(1080|1440|2160|4320)(?![0-9a-z集话話期回])", // i18n: keep(剧名净化正则匹配词)
        RegexOption.IGNORE_CASE,
    )

    /**
     * 3 位歧义清晰度：裸 `720`/`480`/`576` 既可能是清晰度，也可能是第 720/480/576 集。
     * 由同一线路的上下集名判断：单集列表、或相邻集也出现相同数字 ⇒ 清晰度；否则按集号。
     */
    private val AmbiguousResolutionPattern = Regex(
        "(?<![0-9a-z])(480|576|720)(?![0-9a-z集话話期回])", // i18n: keep(剧名净化正则匹配词)
        RegexOption.IGNORE_CASE,
    )

    /** 帧率：`60FPS`、`60 FPS`、`60帧`；倒装 `FPS 60` 也收。 */
    private val FpsPattern = Regex("(?<!\\d)(\\d{2,3})\\s*(?:fps|帧)", RegexOption.IGNORE_CASE) // i18n: keep(剧名净化正则匹配词)
    private val FpsPrefixPattern = Regex("(?<![a-z])fps\\s*(\\d{2,3})(?!\\d)", RegexOption.IGNORE_CASE)

    /**
     * 裸帧率数字：`4K_HDR_60内封双语` 里的 `60` 也是 60FPS。
     * 仅当数字后紧跟 `内封/外挂/高清/蓝光…` 等标签词时才收（且必须整体剔除，
     * 不能被裸集号扫描成第 60 集）；只有 `4K` 之类画面标签时仍按集号处理，
     * 避免把真正的第 60 / 120 集误判成帧率。
     */
    private val BareFpsPattern = Regex("(?<![0-9a-z])(\\d{2,3})(?![0-9a-z])")
    private val BareFpsValues = setOf(60, 120, 144, 240)
    private val FrameRateMeasurePrefix = Regex("^\\s*(?:秒|分|分钟|小时|天|年|岁|公里|千米|米|倍|%|％|集|话|話|期|回)") // i18n: keep(剧名净化正则匹配词)
    private val FrameRateTagWordPrefix = Regex("^\\s*(?:内封|外挂|高清|蓝光|未删减|无删减|完整版|重制版|修复版)") // i18n: keep(剧名净化正则匹配词)

    /** HDR：整段吃掉 `HDR10+` / `HDR10` 等，避免残留数字 `10` 被当成集号。 */
    private val HdrPattern = Regex(
        // 尾部只禁字母：`HDR60FPS` 里 `HDR` 后面紧跟数字（60），禁数字会把 HDR 整段漏掉。
        "(?:hdr\\s*10(?:\\s*\\+|\\s*plus)?|hdr\\s*vivid|hdr)(?![a-z])",
        RegexOption.IGNORE_CASE,
    )

    /** 杜比：`杜比视界`、`杜比全景声`、`杜比`、`Dolby Vision`、`Dolby Atmos`、`Atmos`、`DV`，统一归一为 `杜比`。 */
    private val DolbyPattern = Regex(
        "杜比视界|杜比全景声|杜比音效|杜比|" + // i18n: keep(剧名净化正则匹配词)
            "(?:(?<![0-9a-z])dv(?![0-9a-z])|dolby\\s*vision|dolby\\s*atmos|dolby\\s*digital|dolby|atmos)(?![a-z])",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 字幕 / 双语标记：非剧集保留并归一为 `中英` / `中字`。
     * 按长度从长到短排列，保证 `中英字幕` 不会被拆成 `中字`。
     */
    private val SubtitlePattern = Regex(
        "中英文字幕|中英双语|中英双字|中英字幕|中英文字|中文字幕|中文简体|中文繁体" + // i18n: keep(剧名净化正则匹配词)
            "|简繁中字|简体中字|繁體中字|繁体中文|简体中文|中字|简中|繁中|中文|双语|双字|中英", // i18n: keep(剧名净化正则匹配词)
    )

    /**
     * `国粤双语` 这类是音轨语言不是字幕，扫字幕前先抹掉。
     * 注意：`国英双语` 不是这里吞掉的，它按字幕处理（归一为 `中英`）。
     */
    private val AudioDualLanguagePattern = Regex("(?:国粤|国语|粤语)\\s*双语") // i18n: keep(剧名净化正则匹配词)

    /** 位深：`10bit`、`10-bit`、`10 bit`；带数字，必须整体剔除。 */
    private val BitDepthPattern = Regex(
        "(?<![0-9a-z])\\d{1,2}\\s*[-_.]?\\s*bit(?![a-z])",
        RegexOption.IGNORE_CASE,
    )

    /** 音轨声道：`5.1`、`7.1.4`、`2.0声道`、`5.1ch`；否则点号转空格后会冒出 `5`、`1` 两个数字 token。 */
    private val AudioChannelPattern = Regex(
        // 允许前后是分隔符 `.`（`DTS.5.1` / `DTS5.1.mp4`）：这是真机 `E01`/`E05` 的根因。
        // 只禁止紧邻数字（避免把 `91.5` 拆成 `1.5`），以及「点后还是数字」的小数延续。
        "(?<!\\d)\\d\\.[0-8](?:\\.[0-8])?(?:\\s*(?:声道|channels?|ch|环绕))?(?!\\d|\\.\\d)", // i18n: keep(剧名净化正则匹配词)
        RegexOption.IGNORE_CASE,
    )

    /** 码率：`320kbps`、`1.5Mbps`。 */
    private val BitratePattern = Regex(
        "(?<![0-9a-z])\\d+(?:\\.\\d+)?\\s*(?:kbps|mbps|gbps)(?![a-z])",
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
     * 清晰度（`1080p` / `4K`）**不在此列**：没有集号的一律按非剧集处理，要保留为标签。
     */
    private val NoiseTokens = listOf(
        // 这里同样不用 `\b`：紧跟汉字时 `\b` 不成立，标记会漏在名字里。
        Regex("(?<![0-9a-z])h\\s*\\.?\\s*26[45](?![0-9a-z])", RegexOption.IGNORE_CASE),
        Regex("(?<![0-9a-z])(?:hevc|avc|av1|xvid|vp9)(?![0-9a-z])", RegexOption.IGNORE_CASE),
        Regex("(?<![0-9a-z])(?:web-?dl|webrip|blu-?ray|bdrip|hdtv|hdrip|dvdrip|remux)(?![0-9a-z])", RegexOption.IGNORE_CASE),
        Regex("(?<![0-9a-z])(?:aac|ac-?3|e-?ac-?3|ddp?\\d*(?:\\.\\d)?|flac|opus|truehd|atmos|dts(?:-hd)?)(?![0-9a-z])", RegexOption.IGNORE_CASE),
        Regex("(?<![0-9a-z])hdr(?![a-z])", RegexOption.IGNORE_CASE),
        // 扩展名不能只在 `$` 处匹配：`xxx.mkv【发布组】` 里扩展名后面还跟着中文括号。
        Regex("\\.(?:mp4|mkv|avi|flv|ts|m3u8|mov|wmv|rmvb|webm|iso)(?![0-9a-z])", RegexOption.IGNORE_CASE),
    )

    /**
     * 语言 / 质量等修饰词，兜底分支里剥掉（字幕标记不在此列）。
     *
     * ⚠️ 复合词要按「长的在前、完整词条」排：只写 `高码` 会把 `高码率` 削成 `率`，
     * 名字里就会残留一个孤零零的「率」字。
     */
    private val NoiseWords = Regex(
        "(?:国语|粤语|国粤双语|英语|日语|韩语|高清|超清|蓝光|杜比视界|杜比全景声|杜比" + // i18n: keep(剧名净化正则匹配词)
            "|未删减|无删减|完整版|修复版|重制版|加长版|高码率|码率|高码|高帧率|帧率|高帧" + // i18n: keep(剧名净化正则匹配词)
            "|内封|内嵌|外挂)", // i18n: keep(剧名净化正则匹配词)
    )

    /** 兜底扫描时剥掉的季标记，避免季号/季数字被当成裸集号。 */
    private val SeasonStripPatterns = listOf(
        // `第1-4季` 这种区间必须先整段吃掉，否则剩下的 `1-4` 会被当成集号。
        Regex("第\\s*\\d{1,3}\\s*[-~至]\\s*\\d{1,3}\\s*季"), // i18n: keep(剧名净化正则匹配词)
        Regex("第\\s*\\d{1,2}\\s*季"), // i18n: keep(剧名净化正则匹配词)
        Regex("第\\s*[一二三四五六七八九十]{1,3}\\s*季"), // i18n: keep(剧名净化正则匹配词)
        Regex("(?<![a-z])season\\s*\\d{1,2}", RegexOption.IGNORE_CASE),
        Regex("(?<![a-z])s\\d{1,2}(?![0-9])", RegexOption.IGNORE_CASE),
    )

    private val MultiSpace = Regex("\\s{2,}")

    /** 括号字符 / 分隔符：`stripNoise`、`bareEpisodeOf` 每次净化都会用到，必须预编译。 */
    private val BracketChars = Regex("[\\[\\]()【】{}]")
    private val DotUnderscore = Regex("[._~]+")
    private val SpacedDash = Regex("\\s*-\\s*")

    /** `【发布组/中文名】`：整段内容都不要（纯体积 `【3.96GB】` 例外，交给 `BracketedSize`）。 */
    private val ReleaseGroupBracket = Regex("【\\s*[^】]*\\s*】")

    private fun stripReleaseGroupBrackets(text: String): String =
        ReleaseGroupBracket.replace(text) { match ->
            if (BracketedSize.matches(match.value)) match.value else " "
        }

    private class SizeHit(val raw: String, val tag: String)

    /** 名字 → 净化结果（纯函数）。选集列表几百集时，同一批名字会被反复净化。 */
    private val cleanCache: MutableMap<String, String> = ConcurrentHashMap()
    private const val CleanCacheLimit = 2048

    /**
     * 净化一个名字（无剧集列表上下文，等价于「列表只有这一集」）。
     *
     * @param name 原始名（可能带剧名、体积、清晰度、FPS、`.mp4` 后缀）
     * @return 净化后的短名；无法识别任何有效信息时返回剥过噪声的原名
     */
    fun clean(name: String?): String = clean(name, null, -1)

    /**
     * 结合同一线路的剧集列表净化一个名字。
     *
     * 裸 `720`/`480`/`576` 有歧义，按以下优先级判断：
     * 1. 显式 `720p`/`720P` 等后缀始终是清晰度（由正则直接识别，不走本判断）；
     * 2. 列表为空/单集/下标非法 ⇒ 清晰度；
     * 3. 列表总集数小于当前数字 ⇒ 不可能是集号 ⇒ 清晰度；
     * 4. 相邻集也出现同一个数字（共享 `720`/`720P` 标签）⇒ 清晰度；
     * 5. 其余 ⇒ 按集号处理。
     *
     * @param episodeNames 同一线路的源站原始集名列表（源站顺序）
     * @param index 当前名字在列表中的下标；列表为空或下标非法时按单集处理
     */
    fun clean(name: String?, episodeNames: List<String?>?, index: Int): String {
        val original = name?.trim().orEmpty()
        if (original.isEmpty()) return original
        // `【发布组/中文名】` 整段视为噪声（纯体积 `【3.96GB】` 除外）。
        val raw = stripReleaseGroupBrackets(original).trim()
        if (raw.isEmpty()) return original
        val ambiguousAsResolution = shouldTreatAmbiguousAsResolution(raw, episodeNames, index)
        val cacheKey = (if (ambiguousAsResolution) "A\u0000" else "E\u0000") + raw
        cleanCache[cacheKey]?.let { return it }
        val cleaned = cleanUncached(raw, ambiguousAsResolution)
        // 上限到了整体清空：缓存只省重复计算，不是正确性依赖。
        if (cleanCache.size >= CleanCacheLimit) cleanCache.clear()
        cleanCache[cacheKey] = cleaned
        return cleaned
    }

    private fun shouldTreatAmbiguousAsResolution(
        name: String,
        episodeNames: List<String?>?,
        index: Int,
    ): Boolean {
        val matches = AmbiguousResolutionPattern.findAll(name).toList()
        if (matches.isEmpty()) return true
        // 单集列表 / 无上下文：肯定按清晰度（如列表就一集时裸 720 就是 720P）。
        if (episodeNames == null || index !in episodeNames.indices || episodeNames.size <= 1) return true
        // 总集数小于当前数字：不可能是集号，按清晰度处理。
        val totalEpisodes = episodeNames.size
        for (match in matches) {
            val number = match.groupValues.getOrNull(1)?.toIntOrNull() ?: continue
            if (totalEpisodes < number) return true
        }
        // 上下集也出现同一个数字（含 720P）：是整组共享的清晰度标签。
        val previous = episodeNames.getOrNull(index - 1)
        val next = episodeNames.getOrNull(index + 1)
        for (match in matches) {
            val number = match.groupValues.getOrNull(1) ?: continue
            if (containsNumberToken(previous, number) || containsNumberToken(next, number)) return true
        }
        return false
    }

    /** 相邻集名里是否出现同一个数字（数字边界，`720P`/`720` 算，`1720` 不算）。 */
    private fun containsNumberToken(text: String?, number: String): Boolean {
        if (text.isNullOrEmpty() || number.isEmpty()) return false
        var from = 0
        while (true) {
            val at = text.indexOf(number, from)
            if (at < 0) return false
            val beforeDigit = at > 0 && text[at - 1].isDigit()
            val afterIndex = at + number.length
            val afterDigit = afterIndex < text.length && text[afterIndex].isDigit()
            if (!beforeDigit && !afterDigit) return true
            from = at + 1
        }
    }

    private fun cleanUncached(raw: String, ambiguousAsResolution: Boolean): String {
        val size = findSize(raw)

        // 路线一：剧集。净化后只能是 SxxExx[体积] 或 Exx[体积]，不能再有任何其他字样。
        val episode = findEpisode(raw, ambiguousAsResolution)
        if (episode != null) {
            val seasonPart = findSeason(raw)?.let { "S" + pad(it) }.orEmpty()
            return seasonPart + "E" + pad(episode) + sizePart(size)
        }

        // 路线二：非剧集。只保留归一化标签（固定顺序、每个标签只出现一次）+ 体积。
        val tags = extractTags(raw, ambiguousAsResolution)
        if (tags.isNotEmpty()) {
            return tags.joinToString(" ") + sizePart(size)
        }

        // 连标签都没有：回退到剥噪声后的可读原名；原名为空只剩体积时保留体积。
        val body = stripNoise(raw, size?.raw)
        if (body.isNotEmpty()) return body + sizePart(size)
        if (size != null) return sizePart(size)
        return raw
    }

    private fun extractTags(text: String, ambiguousAsResolution: Boolean): List<String> {
        val tags = ArrayList<String>(5)
        findBestResolution(text, ambiguousAsResolution)?.let { tags.add(it) }
        if (HdrPattern.containsMatchIn(text)) tags.add("HDR")
        findFps(text)?.let { tags.add(it) }
        if (DolbyPattern.containsMatchIn(text)) tags.add("杜比") // i18n: keep(剧名净化正则匹配词)
        findSubtitle(text)?.let { tags.add(it) }
        return tags
    }

    private fun findBestResolution(text: String, ambiguousAsResolution: Boolean): String? {
        var best: String? = null
        var bestRank = -1
        for (match in ResolutionPattern.findAll(text)) {
            val label = normalizeResolution(match.groupValues[1]) ?: continue
            val rank = resolutionRank(label)
            // 同一类标签只留一个：多个清晰度时取最高的（`1080p ... 4K` → `4K`）。
            if (rank > bestRank) {
                best = label
                bestRank = rank
            }
        }
        for (match in BareResolutionPattern.findAll(text)) {
            val label = normalizeResolution(match.groupValues[1]) ?: continue
            val rank = resolutionRank(label)
            if (rank > bestRank) {
                best = label
                bestRank = rank
            }
        }
        if (ambiguousAsResolution) {
            for (match in AmbiguousResolutionPattern.findAll(text)) {
                val label = normalizeResolution(match.groupValues[1]) ?: continue
                val rank = resolutionRank(label)
                if (rank > bestRank) {
                    best = label
                    bestRank = rank
                }
            }
        }
        return best
    }

    private fun normalizeResolution(raw: String): String? {
        val upper = raw.uppercase(Locale.ROOT)
        if (upper.isEmpty()) return null
        return when (upper) {
            "4K", "2160", "2160P", "2160I" -> "4K"
            "8K", "4320", "4320P", "4320I" -> "8K"
            "1080", "1080P", "1080I" -> "1080P"
            "1440", "1440P", "1440I" -> "1440P"
            "720", "720P", "720I" -> "720P"
            "576", "576P", "576I" -> "576P"
            "480", "480P", "480I" -> "480P"
            else -> upper
        }
    }

    private fun resolutionRank(label: String): Int = when (label) {
        "8K" -> 8
        "4K" -> 7
        "1440P", "1440I" -> 6
        "1080P", "1080I" -> 5
        "720P", "720I" -> 4
        "576P", "576I" -> 3
        "480P", "480I" -> 2
        else -> 1
    }

    private fun findFps(text: String): String? {
        var best: Int? = null
        for (match in FpsPattern.findAll(text)) {
            val value = match.groupValues.getOrNull(1)?.toIntOrNull() ?: continue
            if (best == null || value > best) best = value
        }
        for (match in FpsPrefixPattern.findAll(text)) {
            val value = match.groupValues.getOrNull(1)?.toIntOrNull() ?: continue
            if (best == null || value > best) best = value
        }
        for (match in findBareFpsMatches(text)) {
            val value = match.groupValues.getOrNull(1)?.toIntOrNull() ?: continue
            if (best == null || value > best) best = value
        }
        return best?.let { "${it}FPS" }
    }

    /**
     * 找裸帧率数字（如 `4K_HDR_60内封双语` 的 `60`）。
     *
     * 先遮住体积，避免 `[60MB]` 里的 `60` 被当帧率；只收 `BareFpsValues` 里的常见
     * 高帧率数字；必须紧跟 `内封/外挂` 等标签词；`60秒`、`60集` 这类量词/集数后缀排除。
     */
    private fun findBareFpsMatches(text: String): List<MatchResult> {
        val masked = maskPatternRanges(text, listOf(BracketedSize, BareSize))
        val matches = ArrayList<MatchResult>(1)
        for (match in BareFpsPattern.findAll(masked)) {
            val value = match.groupValues.getOrNull(1)?.toIntOrNull() ?: continue
            if (value !in BareFpsValues) continue
            val after = text.substring(match.range.last + 1)
            if (FrameRateMeasurePrefix.containsMatchIn(after)) continue
            if (!FrameRateTagWordPrefix.containsMatchIn(after)) continue
            matches.add(match)
        }
        return matches
    }

    private fun maskPatternRanges(text: String, patterns: List<Regex>): String {
        val chars = text.toCharArray()
        for (pattern in patterns) {
            for (match in pattern.findAll(text)) {
                for (index in match.range) chars[index] = ' '
            }
        }
        return String(chars)
    }

    private fun maskRanges(text: String, ranges: List<IntRange>): String {
        if (ranges.isEmpty()) return text
        val chars = text.toCharArray()
        for (range in ranges) {
            for (index in range) chars[index] = ' '
        }
        return String(chars)
    }

    private fun findSubtitle(text: String): String? {
        val prepared = AudioDualLanguagePattern.replace(text, " ")
        var found = false
        var hasChineseEnglish = false
        for (match in SubtitlePattern.findAll(prepared)) {
            found = true
            if (normalizeSubtitle(match.value) == "中英") hasChineseEnglish = true // i18n: keep(剧名净化正则匹配词)
        }
        if (!found) return null
        return if (hasChineseEnglish) "中英" else "中字" // i18n: keep(剧名净化正则匹配词)
    }

    private fun normalizeSubtitle(raw: String): String {
        return if (raw.contains("中英") || raw == "双语" || raw == "双字") "中英" else "中字" // i18n: keep(剧名净化正则匹配词)
    }

    /**
     * 兜底裸数字识别：1~3 位且必须被分隔符/空白隔开的**首个**数字 token。
     *
     * 先剥掉带数字的标签（体积、日期、年份、FPS、HDR10、清晰度、位深、声道、码率、
     * 季号）与所有噪声，再按出现顺序取首个独立数字；免得 `60FPS` 被认成 60 集、
     * `第4季 02` 被认成 4 集、`1080p60fps` 漏出 60。
     */
    private fun bareEpisodeOf(text: String, ambiguousAsResolution: Boolean): Int? {
        var rest = maskRanges(text, findBareFpsMatches(text).map { it.range })
        // 重复下载标记 `(1)` 先整段抹掉，否则里面的数字会被当集号。
        rest = DuplicateCopyPattern.replace(rest, " ")
        rest = BracketedSize.replace(rest, " ")
        rest = BareSize.replace(rest, " ")
        rest = DatePattern.replace(rest, " ")
        rest = YearPattern.replace(rest, " ")
        rest = FpsPrefixPattern.replace(rest, " ")
        rest = FpsPattern.replace(rest, " ")
        rest = HdrPattern.replace(rest, " ")
        rest = DolbyPattern.replace(rest, " ")
        rest = SubtitlePattern.replace(rest, " ")
        rest = ResolutionPattern.replace(rest, " ")
        rest = BareResolutionPattern.replace(rest, " ")
        // 只有上下文判定为清晰度时才剥掉歧义的 720/480/576；否则它留在数字 token 里按集号处理。
        if (ambiguousAsResolution) rest = AmbiguousResolutionPattern.replace(rest, " ")
        rest = BitDepthPattern.replace(rest, " ")
        rest = AudioChannelPattern.replace(rest, " ")
        rest = BitratePattern.replace(rest, " ")
        for (pattern in SeasonStripPatterns) rest = pattern.replace(rest, " ")
        rest = rest.replace(BracketChars, " ")
        rest = stripNoise(rest, null)
        if (rest.isEmpty()) return null
        val tokens = rest.split(' ')
        for (token in tokens) {
            if (BareEpisodePattern.matches(token)) return token.toIntOrNull()
        }
        return null
    }

    private fun sizePart(size: SizeHit?): String = size?.tag.orEmpty()

    /**
     * 剥掉所有「带数字但不是集号」的标签与噪声，供 [EpisodeMatcher] 复用。
     *
     * 与 [bareEpisodeOf] 的口径一致，但不剥裸清晰度数字（`720`/`1080` 这种在集号解析里
     * 仍可能是真实集号），只剥明确带后缀的 `720p`/`2160p`/`4K` 等。
     *
     * 不共用这套规则的后果（真机）：`...WEB-DL.60fps.H.265.DDP2.0(1).mp4` 里 `60fps`
     * 的 `60` 被当成第 60 集，剧照角标显示 60。
     */
    internal fun stripEpisodeNoiseForMatch(text: String): String {
        var rest = stripReleaseGroupBrackets(text)
        rest = DuplicateCopyPattern.replace(rest, " ")
        rest = BracketedSize.replace(rest, " ")
        rest = BareSize.replace(rest, " ")
        rest = DatePattern.replace(rest, " ")
        rest = YearPattern.replace(rest, " ")
        rest = FpsPrefixPattern.replace(rest, " ")
        rest = FpsPattern.replace(rest, " ")
        rest = HdrPattern.replace(rest, " ")
        rest = DolbyPattern.replace(rest, " ")
        rest = SubtitlePattern.replace(rest, " ")
        rest = ResolutionPattern.replace(rest, " ")
        rest = BitDepthPattern.replace(rest, " ")
        rest = AudioChannelPattern.replace(rest, " ")
        rest = BitratePattern.replace(rest, " ")
        for (pattern in SeasonStripPatterns) rest = pattern.replace(rest, " ")
        rest = rest.replace(BracketChars, " ")
        return stripNoise(rest, null)
    }

    private fun pad(value: Int): String = value.toString().padStart(2, '0')

    private fun findEpisode(text: String, ambiguousAsResolution: Boolean): Int? {
        findExplicitEpisode(text)?.let { return it }
        return bareEpisodeOf(text, ambiguousAsResolution)
    }

    /** 显式集标按出现位置取**首个**；同位置时优先更明确的 `SxxExx`（起始更靠前）。 */
    private fun findExplicitEpisode(text: String): Int? {
        var bestIndex = Int.MAX_VALUE
        var bestValue: Int? = null
        for (pattern in EpisodePatterns) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.getOrNull(1)?.toIntOrNull() ?: continue
            if (value < 0) continue
            if (match.range.first < bestIndex) {
                bestIndex = match.range.first
                bestValue = value
            }
        }
        for (pattern in ChineseEpisodePatterns) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.getOrNull(1)?.let(::chineseNumber) ?: continue
            if (value < 0) continue
            if (match.range.first < bestIndex) {
                bestIndex = match.range.first
                bestValue = value
            }
        }
        return bestValue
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

    /** 只做噪声清理（不要求能解析出集号），兜底分支与裸集号扫描使用。 */
    private fun stripNoise(text: String, sizeRaw: String?): String {
        var body = text
        if (sizeRaw != null) body = body.replace(sizeRaw, " ")
        // 重复下载标记 `(1)`：不剥掉会在兜底原名里留下 `(1)`。
        body = DuplicateCopyPattern.replace(body, " ")
        body = BitDepthPattern.replace(body, " ")
        body = AudioChannelPattern.replace(body, " ")
        body = BitratePattern.replace(body, " ")
        for (pattern in NoiseTokens) body = pattern.replace(body, " ")
        body = body.replace(NoiseWords, " ")
        // 点/下划线/连字符是名字里的分隔符（`Some.Show.1080p`），统一压成空格。
        body = body.replace(DotUnderscore, " ")
        body = body.replace(SpacedDash, " ")
        return body.replace(MultiSpace, " ").trim().trim('-', '_', '.', ' ').trim()
    }
}
