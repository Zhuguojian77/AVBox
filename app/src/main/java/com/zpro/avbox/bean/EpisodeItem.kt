package com.zpro.avbox.bean

/**
 * 选集面板的一项。
 *
 * [number] 恒为**源站集号**（等于 `VodInfo.seriesMap[flag]` 的下标，也等于
 * `OfflineEpisode.episodeIndex`）。显示顺序由 [EpisodePlaylist.items] 的排列表达，
 * 不把顺序写进 `seriesMap` —— 这样同一集在「全部剧集」与「仅缓存」两种视图里
 * 拿到的 `playIndex` 始终一致，续播点 / 字幕 / 弹幕的缓存键不会分裂。
 */
data class EpisodeItem(
    val name: String?,
    val number: Int,
    /** 这一集本地已缓存（可离线播放） */
    val cached: Boolean,
)

/**
 * 播放器当前使用的选集列表。
 *
 * @property items 展示顺序（缓存视图下为用户在缓存页拖拽的自定义顺序）
 * @property currentNumber 当前播放集的源站集号，即 `vod.playIndex`
 * @property cacheMode true = 仅缓存视图；false = 全部剧集
 */
data class EpisodePlaylist(
    val items: List<EpisodeItem>,
    val currentNumber: Int,
    val cacheMode: Boolean,
) {
    /** 当前集在展示顺序里的位置；-1 = 找不到（线路切换的中间态）。 */
    fun currentPosition(): Int = items.indexOfFirst { it.number == currentNumber }

    /** 展示顺序里的相邻集号；越界返回 null。 */
    fun neighbourNumber(forward: Boolean): Int? {
        val position = currentPosition()
        if (position < 0) return null
        val next = if (forward) position + 1 else position - 1
        return items.getOrNull(next)?.number
    }
}
