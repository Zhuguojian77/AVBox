package com.zpro.avbox.offline

import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.KVKeys

/** 首次下载的免责声明门禁（同意后不再提示）。 */
object OfflineNotice {

    fun accepted(): Boolean = KV.get(KVKeys.OFFLINE_NOTICE_ACCEPTED, false)

    fun accept() {
        KV.put(KVKeys.OFFLINE_NOTICE_ACCEPTED, true)
    }

    fun wifiOnly(): Boolean = KV.get(KVKeys.OFFLINE_WIFI_ONLY, KVKeys.OFFLINE_WIFI_ONLY_DEFAULT)

    fun setWifiOnly(value: Boolean) {
        KV.put(KVKeys.OFFLINE_WIFI_ONLY, value)
    }

    /**
     * 剧集名净化开关。默认开启。
     *
     * 只影响**展示与下载命名**：`VodInfo.seriesMap` 与已入库的
     * `OfflineEpisode.episodeName` 都是快照，关掉开关不会改写它们
     *（用户要求：下载时用什么名字，就永久是什么名字）。
     */
    fun cleanEpisodeName(): Boolean =
        KV.get(KVKeys.EPISODE_NAME_CLEAN, KVKeys.EPISODE_NAME_CLEAN_DEFAULT)

    fun setCleanEpisodeName(value: Boolean) {
        KV.put(KVKeys.EPISODE_NAME_CLEAN, value)
    }

    /**
     * 构造待入队的下载条目。同一集重复入队时复用已有行（重置为等待态）。
     *
     * @param episodeName 展示名（跟随净化开关，落库为 `episodeName`，也用于文件命名）
     * @param rawEpisodeName **源站原始集名**：缓存角标 / 续播对齐都以它为准，不受开关影响
     */
    fun buildEpisode(
        sourceKey: String?,
        vodId: String?,
        vodName: String?,
        vodPic: String?,
        flag: String?,
        episodeIndex: Int,
        episodeName: String?,
        rawEpisodeName: String?,
        rawUrl: String?,
        existing: OfflineEpisode?,
        now: Long = System.currentTimeMillis(),
    ): OfflineEpisode {
        val episode = existing ?: OfflineEpisode()
        episode.sourceKey = sourceKey
        episode.vodId = vodId
        episode.vodName = vodName
        episode.vodPic = vodPic
        episode.flag = flag
        episode.episodeIndex = episodeIndex
        episode.episodeName = episodeName
        episode.episodeNameRaw = rawEpisodeName
        episode.rawUrl = rawUrl
        episode.resolvedUrl = null
        episode.headersJson = null
        episode.status = OfflineEpisode.STATUS_WAITING
        episode.errMsg = null
        episode.totalBytes = 0
        episode.downloadedBytes = 0
        episode.localFilePath = null
        if (episode.createTime <= 0) episode.createTime = now
        episode.updateTime = now
        return episode
    }

    /** 删除条目时连带删除磁盘文件（放后台线程调用）。 */
    fun deleteFiles(episode: OfflineEpisode) {
        val dir = episode.localDir
        if (!dir.isNullOrEmpty()) {
            val file = java.io.File(dir)
            OfflineStorage.deleteRecursive(file)
            OfflineStorage.cleanEmptyParents(file.parentFile)
        }
    }
}
