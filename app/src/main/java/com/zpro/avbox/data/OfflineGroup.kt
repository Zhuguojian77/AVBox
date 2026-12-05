package com.zpro.avbox.data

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
            for (episode in episodes) {
                if (episode.status == OfflineEpisode.STATUS_DONE) done++
                if (episode.status == OfflineEpisode.STATUS_WAITING ||
                    episode.status == OfflineEpisode.STATUS_RESOLVING ||
                    episode.status == OfflineEpisode.STATUS_DOWNLOADING
                ) {
                    active = true
                }
                if (episode.status == OfflineEpisode.STATUS_FAILED) failed = true
                bytes += if (episode.status == OfflineEpisode.STATUS_DONE) {
                    episode.totalBytes
                } else {
                    episode.downloadedBytes
                }
                if (episode.updateTime > updated) updated = episode.updateTime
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
            )
        }

        @JvmStatic
        fun groupAll(all: List<OfflineEpisode>): List<OfflineGroup> =
            all.groupBy { it.groupKey() }
                .values
                .mapNotNull { from(it) }
                .sortedByDescending { it.updateTime }
    }
}
