package com.zpro.avbox.ui

/**
 * 「换源」面板的候选筛选规则（纯逻辑，便于单测）。
 *
 * 面板要与**搜索结果页**的口径一致：那里列出的是「这个源能搜到这部片」。
 * 但详情页还多一层要求 —— 点进去必须**真有片源**（源站下架、线路被清空的条目
 * 搜得到但播不了），否则用户点一个源进去看到空页面。
 *
 * 因此候选分三种状态：
 * - 探测中：先不显示（避免点进去落空，探测失败时再消失也不会闪）
 * - 确认有片源：显示
 * - 确认没片源：不显示
 *
 * ⚠️ **当前源也要列出来**（只靠高亮区分），绝不能从列表里排除。
 *
 * 曾经排除当前源，结果切换源时面板高度会跳：
 * 切换瞬间 `vm.sourceKey` 已经变成新源，但 `vodUi.info.sourceKey` 要等详情返回才更新，
 * 于是「排除谁」这个判断在两个时机给出不同答案 —— 刚切走的那条先从列表消失，
 * 详情回来后又被补回来，用户看到的就是「一条先隐藏、又立刻显示」的高度跳动。
 * 列表内容与「谁是当前源」解耦后，切换时条目数和高度都恒定。
 */
internal object SourceChipFilter {

    /** 候选源的片源探测状态。 */
    enum class Probe { Probing, HasContent, NoContent }

    data class Candidate(
        val key: String,
        val id: String,
    )

    /**
     * 计算最终要显示的源。
     *
     * @param probeOf 查询某个候选（`源key|片id`）的探测状态；查不到视为探测中
     */
    fun visibleChips(
        candidates: List<Candidate>,
        probeOf: (String) -> Probe?,
        displayNameOf: (String) -> String,
    ): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(candidates.size)
        val seen = HashSet<String>()
        for (c in candidates) {
            if (c.key.isEmpty()) continue
            if (probeOf(c.key + "|" + c.id) != Probe.HasContent) continue
            if (!seen.add(c.key)) continue
            out.add(c.key to displayNameOf(c.key))
        }
        return out
    }
}
