package com.github.avbox.osc.player.state

/**
 * 这一集实际是从哪条路径播的。
 *
 * 判据唯一真源是 `OfflinePlayback.cachedFileFor(...) != null` —— 与 `PlaybackStarter.play()`
 * 真正决定「喂本地文件还是走网络」的分支完全一致，不另造判据。
 */
enum class PlaybackPath {
    /** 本地缓存文件 */
    Local,

    /** 在线取流 */
    Online,
}
