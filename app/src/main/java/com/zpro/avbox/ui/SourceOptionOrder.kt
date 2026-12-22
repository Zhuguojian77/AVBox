package com.zpro.avbox.ui

/**
 * 「换源」下拉面板的选项顺序。
 *
 * ## 为什么需要单独一个纯函数
 *
 * 原先面板选项是 `listOfNotNull(当前源) + 候选源`：每次切换源，
 * 新的当前源被提到队首、旧的掉回队尾 —— **整个列表重排一遍**。
 * 用户点的是第 2 项，菜单却在同一次点击里把顺序全改了，观感就是「跳一下」。
 *
 * 现在按源 key 排序：key 是源配置里的固定标识，与「谁当前选中」无关，
 * 因此切换源时顺序完全不变，当前源只影响高亮。
 */
internal object SourceOptionOrder {

    data class Chip(val key: String, val name: String)

    /**
     * 计算面板选项。
     *
     * @param chips 候选源（**已包含当前源**：面板不再排除它，否则切换时条目数会变）
     * @param currentSourceKey 当前源 key，可能是空串（尚未确定）
     * @param currentSourceName 当前源显示名，仅在 chips 里缺它时用于补位
     */
    fun options(
        chips: List<Chip>,
        currentSourceKey: String,
        currentSourceName: String?,
    ): List<String> {
        if (currentSourceKey.isEmpty()) return chips.map { it.name }
        val merged = LinkedHashMap<String, String>()
        chips.forEach { merged[it.key] = it.name }
        // 兜底：理论上当前源已在 chips 里，但详情刚回来的那一小段可能还没同步。
        // 补上它保证「面板里一定能看到自己当前用的源」，且条数不因这个时机差而抖动。
        if (!merged.containsKey(currentSourceKey) && !currentSourceName.isNullOrEmpty()) {
            merged[currentSourceKey] = currentSourceName
        }
        // 按 key 排序：与「当前是谁」无关 ⇒ 切换源时顺序恒定。
        return merged.keys.sorted().mapNotNull { merged[it] }
    }
}
