package com.zpro.avbox.offline

/**
 * 通知栏按剧集分组的快照（需求 1：一个剧集一条通知）。
 *
 * 由 [OfflineTaskManager.groupsSnapshot] 维护：只在结构变化或进度节流点重算，
 * 服务侧只负责把它渲染成通知。
 */
data class OfflineNotifyGroup(
    val groupKey: String,
    val title: String,
    val doneCount: Int,
    val totalCount: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    /** 组内有集在下载/解析 */
    val running: Boolean,
    /** 组内有集在排队 */
    val waiting: Boolean,
    /** 当前正在跑（或最近完成）的集名，通知副标题用 */
    val activeEpisodeName: String,
)
