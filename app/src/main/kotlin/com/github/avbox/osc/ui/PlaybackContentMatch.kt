package com.github.avbox.osc.ui

import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.util.EpisodeMatcher

/**
 * 播放器内容与详情全量列表之间的对齐规则（纯逻辑，便于单测）。
 *
 * `VodInfo.VodSeries` 是普通 class（没有按值比较），所以两份内容相同的
 * `seriesMap` 用 `==` 比较永远是 false —— 不能靠它判断「播放器里已经是源站全量」。
 */
internal object PlaybackContentMatch {

    fun sameSeriesMap(
        a: Map<String?, List<VodInfo.VodSeries>>?,
        b: Map<String?, List<VodInfo.VodSeries>>?,
    ): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        if (a.keys != b.keys) return false
        for ((flag, listA) in a) {
            val listB = b[flag] ?: return false
            if (listA.size != listB.size) return false
            for (i in listA.indices) {
                val sa = listA[i]
                val sb = listB[i]
                if (sa.name != sb.name || sa.url != sb.url) return false
            }
        }
        return true
    }

    /**
     * 把「播放器当前这一集」映射到详情全量列表里的 `(线路, 下标)`。
     *
     * 优先级：
     * 1. 缓存入口的压缩下标 → 源站集号映射（[cacheSourceIndexes]）；
     * 2. 原始集名精确相等（同一部剧可能同时存在 `E01` 与 `S01E01` 两条同名集号的条目）；
     * 3. 原始播放地址相等；
     * 4. 集号唯一匹配，或同下标也恰好是同一集号（不因重复集号跳到别的条目）；
     * 5. 保底下标。
     */
    fun resolveTarget(
        playing: VodInfo,
        info: VodInfo,
        cacheSourceIndexes: List<Int>?,
    ): Pair<String?, Int>? {
        val infoMap = info.seriesMap ?: return null
        val flag = playing.playFlag?.takeIf { infoMap.containsKey(it) } ?: info.playFlag ?: return null
        val list = infoMap[flag] ?: return null
        if (list.isEmpty()) return null
        val playingList = playing.seriesMap?.get(playing.playFlag)
        val currentIndex = playing.playIndex.coerceAtLeast(0)
        val currentSeries = playingList?.getOrNull(currentIndex)
        if (cacheSourceIndexes != null) {
            val mapped = cacheSourceIndexes.getOrNull(currentIndex)
            if (mapped != null && mapped in list.indices) return flag to mapped
        }
        val currentName = currentSeries?.name
        if (!currentName.isNullOrEmpty()) {
            val exact = list.indexOfFirst { it.name == currentName }
            if (exact >= 0) return flag to exact
        }
        val currentUrl = currentSeries?.url
        if (!currentUrl.isNullOrEmpty()) {
            val byUrl = list.indexOfFirst { it.url == currentUrl }
            if (byUrl >= 0) return flag to byUrl
        }
        val number = currentName?.let { EpisodeMatcher.extractEpisodeNumber(it) } ?: -1
        if (number > 0) {
            val matches = list.indices.filter { EpisodeMatcher.extractEpisodeNumber(list[it].name) == number }
            if (matches.size == 1) return flag to matches.first()
            if (currentIndex in matches) return flag to currentIndex
            if (matches.isNotEmpty()) return flag to matches.first()
        }
        return flag to currentIndex.coerceIn(0, list.size - 1)
    }
}
