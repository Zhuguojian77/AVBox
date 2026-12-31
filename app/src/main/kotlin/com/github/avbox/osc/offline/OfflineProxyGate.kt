package com.github.avbox.osc.offline

import com.github.avbox.osc.util.LocalProxyGate

/**
 * 离线下载对 [LocalProxyGate] 的薄包装。
 *
 * 真正的互斥逻辑在 `util` 层，因为 `sourcedata`（播放链路）也要用同一把闸门，
 * 而 `offline` 与 `sourcedata` 之间不允许互相依赖（见 AGENTS.md 依赖清单）。
 *
 * 使用方式：离线任务在「解析 + 下载」整个窗口内持有[hold]，
 * 单次 HTTP 请求用 [LocalProxyGate.withRequest] 与播放侧交错。
 */
object OfflineProxyGate {

    /** 任务级独占；返回 false 表示有别的任务（含播放）占着，调用方应退出本轮补槽。 */
    fun tryAcquire(episodeId: Int = 0): Boolean =
        LocalProxyGate.acquire(if (episodeId > 0) "offline:$episodeId" else "offline")

    /** 释放独占（幂等）。 */
    fun release() = LocalProxyGate.release()

    fun releaseTagged(episodeId: Int): Boolean =
        LocalProxyGate.releaseTagged("offline:$episodeId")

    /** 当前是否被占用。 */
    fun isBusy(): Boolean = LocalProxyGate.isBusy()

    /** 占用时长（毫秒），用于巡检卡死。 */
    fun busyMillis(now: Long = System.currentTimeMillis()): Long = LocalProxyGate.busyMillis(now)

    /** 当前占用者说明，仅日志用。 */
    fun currentHolder(): String = LocalProxyGate.currentTag()
}
