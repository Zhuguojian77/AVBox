package com.zpro.avbox.offline

import com.zpro.avbox.data.OfflineEpisode

/**
 * 全局下载队列的**纯函数**部分（不碰数据库、不碰调度线程，可直接单测）。
 *
 * 队列语义（需求 10）：
 * - 队列按「入队序号」升序（[queueAtOf]），同序号时按集号升序；
 * - 「全部开始 / 网络恢复」恢复的任务会被重新打上**当时的**序号 ⇒ 自然排到现有等待项之后，
 *   不会插到正在排队/下载的任务前面；
 * - 已在跑（[activeIds]）与处在失败退避期（[retryAt] 未到）的条目跳过。
 */
object OfflineQueue {

    /**
     * 取该集的排队序号：内存序号优先，没有则退回 `createTime`（进程重启后只有库里的值可用）。
     */
    fun queueAtOf(episode: OfflineEpisode, queueAt: Map<Int, Long>): Long =
        queueAt[episode.id] ?: episode.createTime

    /**
     * 从候选里挑下一个该跑的任务。
     *
     * @param candidates 库里的全部条目（任意状态，本函数自己筛 `STATUS_WAITING`）
     * @param activeIds  已占用槽位的 episodeId（内存态，避免「刚 claim 还没落库」被重复取走）
     * @param queueAt    内存排队序号
     * @param retryAt    失败退避截止时间（episodeId -> 时间戳）
     * @param now        当前时间
     */
    fun pickNext(
        candidates: List<OfflineEpisode>,
        activeIds: Set<Int>,
        queueAt: Map<Int, Long>,
        retryAt: Map<Int, Long>,
        now: Long,
    ): OfflineEpisode? {
        var best: OfflineEpisode? = null
        var bestOrder = Long.MAX_VALUE
        var bestIndex = Int.MAX_VALUE
        for (episode in candidates) {
            if (episode.status != OfflineEpisode.STATUS_WAITING) continue
            if (episode.id in activeIds) continue
            val until = retryAt[episode.id]
            if (until != null && until > now) continue
            val order = queueAtOf(episode, queueAt)
            val index = episode.episodeIndex
            val better = order < bestOrder || (order == bestOrder && index < bestIndex)
            if (best == null || better) {
                best = episode
                bestOrder = order
                bestIndex = index
            }
        }
        return best
    }
}
