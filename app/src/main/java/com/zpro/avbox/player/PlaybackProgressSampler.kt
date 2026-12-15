package com.zpro.avbox.player

import android.os.Handler
import android.os.Looper
import com.zpro.avbox.data.HistoryWriter
import com.zpro.avbox.data.PlaybackProgress
import com.zpro.avbox.data.WatchProgressStore
import com.zpro.avbox.player.core.PlayState
import com.zpro.avbox.util.AppLog

class PlaybackProgressSampler(private val host: Host) {

    interface Host {
        fun playerView(): PlayerKernelView?
        fun playbackController(): PlaybackController
        fun isLive(): Boolean
    }

    private val main = Handler(Looper.getMainLooper())

    private var ticking = false

    /**
     * 每个进度键上一次看到的时长。
     *
     * 同一个进度键 = 同一集，时长必须一致；对不上就说明播放器此刻读的其实是**别的文件**
     * （真机实测：本地代理源中断后重放，`53.mp4` 的时长从 24:42 变成 22:38，
     * 那是另一集的字节）。这时写进度会把真实位置覆盖成错误内容里的位置。
     */
    private val knownDurations = HashMap<String, Long>()

    /** 每个进度键连续命中「时长对不上」的次数，用于换源后重新基线。 */
    private val mismatchStreaks = HashMap<String, Int>()

    private val tickRunnable = object : Runnable {
        override fun run() {
            ticking = false
            val view = host.playerView() ?: return
            if (!ProgressSampling.keepsTicking(view.playState, host.isLive())) return
            sample()
            scheduleTick()
        }
    }

    fun onPlayStateChanged(state: PlayState) {
        if (host.isLive()) {
            stop()
            return
        }
        when (state) {
            PlayState.PLAYING -> {
                sample()
                scheduleTick()
            }

            PlayState.BUFFERING, PlayState.BUFFERED -> scheduleTick()

            PlayState.PAUSED, PlayState.IDLE -> {
                stop()
                flush()
            }

            PlayState.COMPLETED -> {
                stop()
                markFinished()
            }

            PlayState.PREPARING, PlayState.PREPARED, PlayState.ERROR, PlayState.START_ABORT -> stop()
        }
    }

    fun onSinkSave(progressKey: String?, positionMs: Long) {
        val view = host.playerView() ?: return
        val controller = host.playbackController()
        if (ProgressSampling.switchInFlight(controller.startedProgressKey(), controller.progressKey())) {
            AppLog.i("echo-progress sink skipped: content switch in flight key=" + progressKey)
            return
        }
        if (!acceptDuration(progressKey, view.duration)) return
        WatchProgressStore.save(controller.progressOwner(), progressKey, positionMs, view.duration)
        if (positionMs <= 0) return
        val duration = view.duration
        if (duration <= 0) return
        PlaybackProgress.flush(controller.vod(), positionMs.toInt(), duration.toInt())
    }

    fun stop() {
        main.removeCallbacks(tickRunnable)
        ticking = false
    }

    fun flushNow() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { flushNow() }
            return
        }
        stop()
        flush()
    }

    private fun scheduleTick() {
        if (ticking) return
        ticking = true
        main.postDelayed(tickRunnable, SAMPLE_INTERVAL_MS)
    }

    private fun sample() {
        val view = host.playerView() ?: return
        val controller = host.playbackController()
        val ready = ProgressSampling.shouldWrite(
            view.playState,
            view.isPlaying,
            host.isLive(),
            controller.isSameStartedContent(),
        )
        if (!ready) return
        val duration = view.duration
        val position = view.currentPosition
        if (duration <= 0 || position <= 0) return
        if (!acceptDuration(controller.progressKey(), duration)) return
        WatchProgressStore.save(controller.progressOwner(), controller.progressKey(), position, duration)
        PlaybackProgress.onProgress(controller.vod(), position.toInt(), duration.toInt())
        AppLog.i("echo-progress sample: pos=" + position + " dur=" + duration + " key=" + controller.progressKey())
    }

    private fun flush() {
        val view = host.playerView() ?: return
        val controller = host.playbackController()
        if (host.isLive() || !controller.isSameStartedContent()) return
        val duration = view.duration
        val position = view.currentPosition
        if (duration <= 0 || position <= 0) return
        if (!acceptDuration(controller.progressKey(), duration)) return
        val saved = WatchProgressStore.save(controller.progressOwner(), controller.progressKey(), position, duration)
        val written = PlaybackProgress.flush(controller.vod(), position.toInt(), duration.toInt())
        if (saved) touchHistory(controller)
        AppLog.i(
            "echo-progress flush: pos=" + position + " dur=" + duration
                + " written=" + written + " history=" + saved + " key=" + controller.progressKey()
        )
    }

    /**
     * 时长与上次记录不一致 ⇒ 播放器此刻读的不是这一集，拒绝写进度。
     *
     * 只在**已经记录过**同一进度键的时长、且两次时长差超过 5% 时拒绝：
     * 容差留给不同清晰度/不同源的正常差异，而真机那次「串集」的差异是 8%
     * （24:42 → 22:38）。命中时打日志，方便下次排查是否又串了。
     *
     * 连续命中 [DURATION_MISMATCH_REBASE] 次后接受新时长重新基线 ——
     * 换到一条时长确实不同的源时不能把进度永久锁死。
     */
    private fun acceptDuration(key: String?, duration: Long): Boolean {
        if (key.isNullOrEmpty() || duration <= 0L) return true
        val known = knownDurations[key]
        if (known == null || known <= 0L) {
            knownDurations[key] = duration
            mismatchStreaks.remove(key)
            return true
        }
        if (!ProgressSampling.durationMismatch(known, duration)) {
            mismatchStreaks.remove(key)
            return true
        }
        val streak = (mismatchStreaks[key] ?: 0) + 1
        if (streak >= DURATION_MISMATCH_REBASE) {
            AppLog.i(
                "echo-progress rebase duration: key=" + key + " known=" + known + " now=" + duration
            )
            knownDurations[key] = duration
            mismatchStreaks.remove(key)
            return true
        }
        mismatchStreaks[key] = streak
        AppLog.i(
            "echo-progress rejected: duration mismatch key=" + key
                + " known=" + known + " now=" + duration + " streak=" + streak
        )
        return false
    }

    private fun markFinished() {
        val controller = host.playbackController()
        if (ProgressSampling.switchInFlight(controller.startedProgressKey(), controller.progressKey())) {
            AppLog.i("echo-progress finished skipped: content switch in flight")
            return
        }
        PlaybackProgress.markFinished(controller.vod())
        if (WatchProgressStore.canRecord(controller.progressKey())) touchHistory(controller)
        AppLog.i("echo-progress finished: key=" + controller.progressKey())
    }

    private fun touchHistory(controller: PlaybackController) {
        HistoryWriter.touch(controller.sourceKey(), controller.vod())
    }

    companion object {

        private const val SAMPLE_INTERVAL_MS = 5_000L

        /** 连续这么多次时长对不上，就接受新时长重新基线（换源后时长真的不同）。 */
        private const val DURATION_MISMATCH_REBASE = 3
    }
}

object ProgressSampling {

    fun keepsTicking(state: PlayState, live: Boolean): Boolean {
        if (live) return false
        return state == PlayState.PLAYING || state == PlayState.BUFFERING || state == PlayState.BUFFERED
    }

    fun switchInFlight(startedKey: String?, progressKey: String?): Boolean {
        if (startedKey == null || progressKey == null) return false
        return startedKey != progressKey
    }

    fun sameContentRestart(startedPlaybackKey: String?, currentPlaybackKey: String?): Boolean {
        if (startedPlaybackKey.isNullOrEmpty() || currentPlaybackKey.isNullOrEmpty()) return false
        return startedPlaybackKey == currentPlaybackKey
    }

    fun restartKeepsProgress(
        userPickedLine: Boolean,
        startedPlaybackKey: String?,
        currentPlaybackKey: String?,
        refreshKeepsProgress: Boolean = false,
    ): Boolean = refreshKeepsProgress || userPickedLine || sameContentRestart(startedPlaybackKey, currentPlaybackKey)

    fun lineSwitchMigrate(
        userPickedLine: Boolean,
        startedKey: String?,
        targetKey: String?,
        position: Long,
    ): Boolean {
        if (!userPickedLine) return false
        if (startedKey.isNullOrEmpty() || targetKey.isNullOrEmpty()) return false
        if (startedKey == targetKey) return false
        return position > 0
    }

    fun shouldWrite(state: PlayState, playing: Boolean, live: Boolean, sameContent: Boolean): Boolean {
        if (live || !playing || !sameContent) return false
        return state == PlayState.PLAYING
    }

    /**
     * 同一进度键的时长是否对不上（= 读到的不是同一集）。
     *
     * 5% 容差留给不同清晰度/不同源之间正常的时长差异；真机那次「串集」是 8%
     * （24:42 → 22:38），会被这里挡住。
     */
    fun durationMismatch(knownMs: Long, nowMs: Long): Boolean {
        if (knownMs <= 0L || nowMs <= 0L) return false
        val diff = kotlin.math.abs(nowMs - knownMs)
        return diff * 100L > knownMs * DURATION_MISMATCH_PERCENT
    }

    private const val DURATION_MISMATCH_PERCENT = 5L
}
