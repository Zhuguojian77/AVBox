package com.zpro.avbox.player.state

/** 播放入口：决定首次起播要不要提示。 */
enum class PlaybackEntryKind {
    /** 在线入口（详情页点播放） */
    Online,

    /** 缓存入口（缓存集数页 / 缓存卡片） */
    Cache,

    /** 历史入口（记录页点历史卡片） */
    History,
}

/**
 * 「正在播放缓存 / 正在在线播放」的提示策略。
 *
 * 需求 4 / 5 / 6 / 7：
 * - 在线入口：首次**仅当真的播了缓存**才提示，否则不提示；
 * - 缓存入口：首次天然是缓存，**不提示**；
 * - 历史入口：首次**必然提示一次**路径；
 * - 后续切集：只在路径变化时提示，连续同路径只提示一次。
 */
internal object PlaybackPathPrompt {

    /**
     * 算出这次要不要提示。
     *
     * @param current 当前这集的实际路径
     * @param lastEvaluated 上一次**评估过**的路径（null = 本次播放还没评估过）。
     *        注意不是「提示过的路径」——首次被入口规则静默时也要记下，否则下一次同路径
     *        会被当成「路径变化」而误提示。
     * @param firstPlay 是不是本次播放的第一集
     * @param entry 入口类型
     * @return 需要提示的路径；null = 不提示
     */
    fun next(
        current: PlaybackPath,
        lastEvaluated: PlaybackPath?,
        firstPlay: Boolean,
        entry: PlaybackEntryKind,
    ): PlaybackPath? {
        if (firstPlay) {
            return when (entry) {
                // 缓存入口：用户本来就是点缓存播放，再提示一遍是噪音。
                PlaybackEntryKind.Cache -> null
                // 历史入口：需求明确要求必然提示一次路径。
                PlaybackEntryKind.History -> current
                // 在线入口：只有实际走了缓存才值得提示（"我明明点的是在线"）。
                PlaybackEntryKind.Online -> current.takeIf { it == PlaybackPath.Local }
            }
        }
        // 后续切集：只有路径真的变了才提示，连续同路径不重复。
        return current.takeIf { it != lastEvaluated }
    }
}
