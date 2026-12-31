package com.zpro.avbox.player

import android.text.TextUtils
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.WatchProgressStore
import com.zpro.avbox.util.HistoryHelper
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.MD5
import org.json.JSONObject

class PlaybackProgressTracker(private val host: Host) {

    interface Host {
        fun playerCfg(): JSONObject?

        fun vod(): VodInfo?

        fun currentSession(): PlaybackSession?

        fun attemptState(): PlaybackAttemptState

        fun updateAttemptState(block: (PlaybackAttemptState) -> PlaybackAttemptState)
    }

    private var progressKey: String? = null

    private var progressOwner: String? = null

    private var inheritProgressKey: String? = null
    private var inheritProgress: Long = 0

    private var startedPlaybackKey: String? = null

    private var startedProgressKey: String? = null

    /**
     * 旧口径进度键（含 `playIndex`）。
     *
     * 新键刻意去掉下标（倒序下同一集下标会变，否则进度会分裂成两份）。
     * 升级后的第一次播放要用它把老进度读回来，之后只写新键。
     */
    private var legacyProgressKey: String? = null

    suspend fun getSavedProgress(url: String?): Long {
        val skip = (host.playerCfg()?.optInt("st", 0) ?: 0) * 1000L
        if (HistoryHelper.isIncognito()) return skip
        val direct = readSavedProgress(url)
        if (direct > 0L) return Math.max(direct, skip)
        // 新键没数据时回落到旧键：避免升级后所有续播点归零。
        val legacy = legacyProgressKey
        if (!legacy.isNullOrEmpty() && legacy != url) {
            val old = readSavedProgress(legacy)
            if (old > 0L) {
                AppLog.i("echo-progress legacy hit pos=" + old)
                return Math.max(old, skip)
            }
        }
        return skip
    }

    private suspend fun readSavedProgress(key: String?): Long {
        if (key.isNullOrEmpty()) return 0L
        WatchProgressStore.memoryProgress(key)?.let { return it }
        val theCache = WatchProgressStore.submitAndAwait {
            AppGraph.cacheRepository.get(MD5.string2MD5(key))
        } ?: return 0L
        val parsed = when (theCache) {
            is Long -> theCache
            is String -> try {
                theCache.toLong()
            } catch (e: NumberFormatException) {
                AppLog.i("echo-String value is not a valid long.")
                0L
            }
            else -> {
                AppLog.i("echo-Value cannot be converted to long.")
                0L
            }
        }
        if (parsed > 0L) WatchProgressStore.rememberRead(key, parsed)
        return parsed
    }

    /** 由 `PlaybackStarter` 在设置新进度键时一并传入旧口径键。 */
    fun setLegacyProgressKey(key: String?) {
        legacyProgressKey = key
    }

    fun inheritProgressFrom(key: String?, position: Long) {
        inheritProgressKey = key
        inheritProgress = position
    }

    fun inheritProgressIfNeeded() {
        try {
            WatchProgressStore.inherit(progressOwner, inheritProgressKey, progressKey, inheritProgress)
        } finally {
            inheritProgressKey = null
            inheritProgress = 0
        }
    }

    fun clearInheritProgress() {
        inheritProgressKey = null
        inheritProgress = 0
    }

    fun progressOwner(): String? = progressOwner

    fun progressKey(): String? = progressKey

    fun setProgressKey(progressKey: String?) {
        this.progressKey = progressKey
        this.progressOwner = WatchProgressStore.ownerOf(host.vod())
        // 旧口径键（含下标）就地推导：升级后第一次播放靠它把老进度读回来。
        this.legacyProgressKey = host.vod()?.let { vod ->
            val name = host.currentSession()?.vod()?.seriesMap?.get(vod.playFlag)
                ?.getOrNull(vod.playIndex)?.name
                ?: host.currentSession()?.vod()?.playNote
            PlaybackStarter.legacyProgressKey(vod.sourceKey, vod.id, vod.playFlag, vod.playIndex, name)
        }
    }

    fun markContentStarted() {
        startedPlaybackKey = host.currentSession()?.playbackKey()
        startedProgressKey = progressKey
    }

    fun clearStartedContent() {
        startedPlaybackKey = null
        startedProgressKey = null
    }

    fun clearStartedPlaybackKey() {
        startedPlaybackKey = null
    }

    fun startedPlaybackKey(): String? = startedPlaybackKey

    fun startedProgressKey(): String? = startedProgressKey

    fun isSameStartedContent(): Boolean {
        return startedProgressKey != null && TextUtils.equals(startedProgressKey, progressKey)
    }

    fun setPendingInherit(key: String?, progress: Long) {
        host.updateAttemptState { it.copy(pendingInheritKey = key, pendingInheritProgress = progress) }
    }
}
