package com.github.avbox.osc.util

/**
 * 详情页「换源」用的**宽松**片名匹配。
 *
 * 与 [HistoryMerge.isSameTitle] 的区别：[HistoryMerge.isSameTitle] 服务于历史记录合并，
 * 要求归一化后**完全相等**（合并错行代价高，必须保守）。而换源只需要判断
 * 「这个源搜到的这部片，是不是用户正在看的那部」，宁松勿严 ——
 * 因为各站点的命名习惯差异极大：
 *
 * - `【国剧】云初令.全集【虞书欣】` → 去掉方括号内容后剩 `云初令全集`
 * - `云初令 第01集` / `云初令.更新至24集` → 带集数或更新状态后缀
 * - `云初令(2026)` → 带年份
 *
 * 若用严格相等，上面这些源明明搜到了同一部片却全部被丢弃，
 * 表现为「搜索页能搜到好几个源，详情页换源面板只剩当前一条」。
 */
object SourceTitleMatch {

    /** 括号及其内容（中英文方括号、圆括号）。 */
    private val BRACKET = Regex("[（(\\[【][^）)\\]】]*[）)\\]】]")

    /** 空白、分隔符、标点、符号：一律视为无意义。 */
    private val NOISE = Regex("[\\s\\p{Z}\\p{P}\\p{S}]")

    /** 「全集」「完结」这类状态词，出现在片名尾部不代表是不同的作品。 */
    private val STATUS_SUFFIX = Regex("(全集|完结|已完结|更新中|高清|完整版)$") // i18n: keep(片名状态词)

    /** 集数后缀：`第01集`、`第1话`、`更新至24集`、`01集` 等。 */
    private val EPISODE_SUFFIX = Regex("(更新至)?第?\\d{1,4}[集话話期回季]$") // i18n: keep(集数后缀)

    private val YEAR = Regex("(?:19|20)\\d{2}")

    private fun normalize(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var text = BRACKET.replace(raw, "")
        text = NOISE.replace(text, "")
        if (text.isEmpty()) return ""
        // 年份单独比对（见 [isSameYear]），不能留在主体名里，
        // 否则 `云初令` 与 `云初令2026` 会被当成不同片。
        text = YEAR.replace(text, "")
        if (text.isEmpty()) return ""
        // 反复剥离尾部状态词/集数后缀，可能叠加（`云初令全集第24集`）
        while (true) {
            val before = text
            text = STATUS_SUFFIX.replace(text, "")
            text = EPISODE_SUFFIX.replace(text, "")
            if (text == before || text.isEmpty()) break
        }
        return text.lowercase(java.util.Locale.ROOT)
    }

    private fun yearOf(raw: String?): String = YEAR.find(raw.orEmpty())?.value ?: ""

    /**
     * 是否是同一部片。
     *
     * 年份只在**两边都有**且**不同**时才判定为不同作品（翻拍）；缺年份的一律按同名处理，
     * 因为大量源根本不写年份。
     */
    fun isSameTitle(title: String?, otherTitle: String?): Boolean {
        val a = normalize(title)
        if (a.isEmpty()) return false
        val b = normalize(otherTitle)
        if (b.isEmpty()) return false
        if (a == b) return isSameYear(title, otherTitle)
        // 一方包含另一方（`云初令年番` vs `云初令`）不足以判同 —— 可能是续作/外传，
        // 但 `云初令全集` 这类后缀已在 normalize 里剥掉，不会走到这里。
        return false
    }

    private fun isSameYear(a: String?, b: String?): Boolean {
        val ya = yearOf(a)
        val yb = yearOf(b)
        return ya.isEmpty() || yb.isEmpty() || ya == yb
    }
}
