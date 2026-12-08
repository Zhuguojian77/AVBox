package com.zpro.avbox.offline

/**
 * 通知栏按剧集分组的快照（需求 1：一个剧集一条通知）。
 *
 * 由 [OfflineTaskManager.groupsSnapshot] 维护：只在结构变化或进度节流点重算，
 * 服务侧只负责把它渲染成通知。
 *
 * ## 进度口径是「当前这一集」而不是「整部剧」
 *
 * 下载已改为全局串行（同一时刻只有一集在跑，原因见 [OfflineProxyGate]），
 * 所以「整部剧已下 x/y 集」这种聚合进度在通知里没有意义：进度条永远走得很慢，
 * 而且与当前这一集的真实进度对不上。通知改为承载当前集：
 * - [activeEpisodeName] 作标题；
 * - [title]（剧名）作副标题；
 * - [episodeDownloadedBytes] / [episodeTotalBytes] 驱动进度条。
 */
data class OfflineNotifyGroup(
    val groupKey: String,
    /** 剧名（通知副标题） */
    val title: String,
    val doneCount: Int,
    val totalCount: Int,
    /** 整组聚合进度，仅列表/内部统计用，不再上通知 */
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    /** 组内有集在下载/解析 */
    val running: Boolean,
    /** 组内有集在排队 */
    val waiting: Boolean,
    /** 当前正在跑（或最近完成）的集名，通知标题用 */
    val activeEpisodeName: String,
    /** 当前这一集的已下载字节 */
    val episodeDownloadedBytes: Long = 0L,
    /** 当前这一集的声明总长；0 表示未知（进度条转圈） */
    val episodeTotalBytes: Long = 0L,
)
