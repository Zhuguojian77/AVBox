package com.github.avbox.osc.data

/**
 * 一部剧（[OfflineGroup]）的聚合下载状态。
 *
 * 判定顺序（[OfflineGroup.from]）：只要组内有真正在跑的集就是 [DOWNLOADING]，
 * 否则有排队中的集是 [WAITING]，两者都没有（已完成 / 已暂停 / 失败）则 [NONE]。
 */
enum class OfflineGroupState { DOWNLOADING, WAITING, NONE }

/**
 * 缓存卡片的数据模型：按 [OfflineEpisode.groupKey] 聚合出的一部剧。
 */
data class OfflineGroup(
    val groupKey: String,
    val sourceKey: String,
    val vodId: String,
    val vodName: String,
    val vodPic: String,
    val flag: String,
    val episodeCount: Int,
    val doneCount: Int,
    val totalBytes: Long,
    val updateTime: Long,
    /** 有集数处于 等待/解析/下载 中（卡片可显示活动态） */
    val active: Boolean,
    /** 有集数处于 失败 态（卡片可显示告警态） */
    val failed: Boolean,
    /** 剧集级聚合状态：卡片状态文案与右侧图标只读它 */
    val state: OfflineGroupState = OfflineGroupState.NONE,
    /**
     * 排序时间：本剧最近一次**真正开始下载**的时间，仅用于列表排序。
     *
     * 不能用 [updateTime] —— 它是"任意字段变动"的时间，下载途中每 3s 的进度落库都会刷新它，
     * 于是多部剧同时下载时卡片会随进度跳动而互相插队。
     */
    val sortTime: Long = updateTime,
) {

    val progressFraction: Float
        get() = if (episodeCount <= 0) 0f else doneCount.toFloat() / episodeCount

    companion object {

        @JvmStatic
        fun groupKeyOf(sourceKey: String?, vodId: String?, flag: String?): String =
            OfflineEpisode.groupKeyOf(sourceKey, vodId, flag)

        @JvmStatic
        fun from(episodes: List<OfflineEpisode>): OfflineGroup? {
            if (episodes.isEmpty()) return null
            val first = episodes.first()
            var done = 0
            var bytes = 0L
            var updated = 0L
            var active = false
            var failed = false
            var downloading = false
            var waiting = false
            var sortTime = 0L
            for (episode in episodes) {
                if (episode.status == OfflineEpisode.STATUS_DONE) done++
                // 排序键只认「本组最近一次入队时间」：`createTime` 只在入队/恢复时写，
                // 下载途中的进度落库（每 3s 刷 updateTime）不会动它 ⇒ 卡片顺序完全稳定。
                if (episode.createTime > sortTime) sortTime = episode.createTime
                when (episode.status) {
                    OfflineEpisode.STATUS_DOWNLOADING,
                    OfflineEpisode.STATUS_RESOLVING,
                    -> {
                        active = true
                        downloading = true
                    }

                    OfflineEpisode.STATUS_WAITING -> {
                        active = true
                        waiting = true
                    }
                }
                if (episode.status == OfflineEpisode.STATUS_FAILED) failed = true
                bytes += if (episode.status == OfflineEpisode.STATUS_DONE) {
                    episode.totalBytes
                } else {
                    episode.downloadedBytes
                }
                if (episode.updateTime > updated) updated = episode.updateTime
            }
            // 下载中优先：只要组内还有在跑的集，就不该因为同时存在排队集而显示「等待中」
            val state = when {
                downloading -> OfflineGroupState.DOWNLOADING
                waiting -> OfflineGroupState.WAITING
                else -> OfflineGroupState.NONE
            }
            return OfflineGroup(
                groupKey = first.groupKey(),
                sourceKey = first.sourceKey.orEmpty(),
                vodId = first.vodId.orEmpty(),
                vodName = first.vodName.orEmpty(),
                vodPic = first.vodPic.orEmpty(),
                flag = first.flag.orEmpty(),
                episodeCount = episodes.size,
                doneCount = done,
                totalBytes = bytes,
                updateTime = updated,
                active = active,
                failed = failed,
                state = state,
                sortTime = if (sortTime > 0) sortTime else updated,
            )
        }

        /**
         * 列表排序：**在下载的永远在最前**；多个下载中的剧按「后开始的排前面」；
         * 其余（全完成/全暂停）按最近变动时间倒序。
         *
         * 不按「谁刚有进度变动」排 —— 那会让卡片随下载进度来回跳。
         */
        @JvmStatic
        fun groupAll(all: List<OfflineEpisode>): List<OfflineGroup> =
            all.groupBy { it.groupKey() }
                .values
                .mapNotNull { from(it) }
                .sortedWith(
                    compareBy<OfflineGroup> { stateRank(it.state) }
                        .thenByDescending { it.sortTime },
                )

        private fun stateRank(state: OfflineGroupState): Int = when (state) {
            OfflineGroupState.DOWNLOADING -> 0
            OfflineGroupState.WAITING -> 1
            OfflineGroupState.NONE -> 2
        }
    }
}
