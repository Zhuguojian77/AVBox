package com.zpro.avbox.player

import android.text.TextUtils
import com.zpro.avbox.R
import com.zpro.avbox.base.App
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.PlaybackProgress
import com.zpro.avbox.data.WatchProgressStore
import com.zpro.avbox.player.core.SlowOpenSignal
import com.zpro.avbox.player.engine.MediaSources
import com.zpro.avbox.player.engine.SourcePolicy
import com.zpro.avbox.player.core.PlayState
import com.zpro.avbox.player.thirdparty.PlayerCatalog
import com.zpro.avbox.server.ControlManager
import com.zpro.avbox.sourcedata.SourceViewModel
import com.zpro.avbox.util.DefaultConfig
import com.zpro.avbox.util.KVKeys
import com.zpro.avbox.util.ImgUtil
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.MD5
import com.zpro.avbox.sourcedata.Thunder
import com.zpro.avbox.offline.OfflinePlayback
import org.json.JSONException
import org.json.JSONObject
import java.net.URLEncoder
import java.util.HashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PlaybackStarter(private val host: Host) {

    companion object {
        /**
         * 一集的进度键：`sourceKey + vodId + flag + 集名`。
         *
         * **刻意不含 `playIndex`** —— 用户开「倒序」时同一集的下标会变，
         * 含下标会为同一集生成两个进度键，导致「同一集从不同入口播放，进度不一致」。
         *
         * @see legacyProgressKey 升级前的口径，仅用于兼容读取旧进度。
         */
        fun episodeProgressKey(sourceKey: String?, vodId: String?, flag: String?, episodeName: String?): String =
            (sourceKey ?: "") + (vodId ?: "") + (flag ?: "") + (episodeName ?: "")

        /** 旧口径（含下标）：只读不写，避免升级后已有进度全部作废。 */
        fun legacyProgressKey(
            sourceKey: String?,
            vodId: String?,
            flag: String?,
            playIndex: Int,
            episodeName: String?,
        ): String = (sourceKey ?: "") + (vodId ?: "") + (flag ?: "") + playIndex + (episodeName ?: "")
    }

    interface Host {
        fun attemptState(): PlaybackAttemptState

        fun updateAttemptState(block: (PlaybackAttemptState) -> PlaybackAttemptState)

        fun view(): PlaybackViewBridge?

        fun vod(): VodInfo?

        fun playerCfg(): JSONObject?

        fun sourceKey(): String

        fun currentSeries(flag: String?, index: Int): VodInfo.VodSeries?

        fun playSubtitle(): String?

        fun progressKey(): String?

        fun progressOwner(): String?

        fun startedProgressKey(): String?

        fun isSameContentRestart(): Boolean

        fun subtitleCacheKey(): String?

        fun setProgressKey(key: String?)

        fun setSubtitleCacheKey(key: String?)

        suspend fun getSavedProgress(url: String?): Long

        fun inheritProgressFrom(key: String?, position: Long)

        fun inheritProgressIfNeeded()

        fun migrateProgressOnLineSwitch()

        /** 标记当前播放源是不是本地文件（缓存/本地视频）：决定是否显示网速。 */
        fun markLocalPlayback(local: Boolean)

        fun clearInheritProgress()

        fun handleResolvePlayUrlFailed(err: String)

        fun publishTitle()

        fun beginNewPlay()

        fun consumeReusePlayerOnSwitch(): Boolean

        fun stopParse()

        fun initParseLoadFound()

        fun setWebPlayUrl(url: String?)

        fun setWebHeaderMap(headers: HashMap<String, String>?)

        fun startResolvePlayUrlTimeout()

        fun startSwitchLinePlayTimeout(isoSession: Boolean)

        fun cancelPlayTimeout()

        fun closeCastPrepare()

        fun setPlayTimeoutBasePosition(position: Long)

        fun invalidatePreload()

        fun syncDecodeFromGlobal()

        fun preloadConsumeResult(key: String?): Boolean

        fun sourceViewModel(): SourceViewModel?

        fun resolverNextGen()

        fun resolverCurrentGen(): Int

        fun resolverIsParseResultCurrent(gen: Int): Boolean

        fun resolverCancelParseTimeout()
    }

    private var playUrlGeneration: Int = 0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun play(reset: Boolean) {
        val prepareOnly = host.attemptState().castPrepareOnly
        if (prepareOnly) AppLog.i("echo-cast prepare: resolve only, no playback side effects")
        host.updateAttemptState { it.copy(switchStopPending = false) }
        host.resolverNextGen()
        host.invalidatePreload()
        host.view()?.hidePreloadReadyTip()
        val vod = host.vod() ?: return
        val kernelPresent = host.view()?.mediaPlayer() != null
        val reusePlayer = if (prepareOnly) {
            false
        } else {
            val idleKernelReused = isIdleKernelReusable(kernelPresent)
            val crossContentReuseAllowed = isCrossContentReuseAllowed()
            val reuseAllowed = host.consumeReusePlayerOnSwitch() || idleKernelReused || crossContentReuseAllowed
            KernelReusePolicy.decide(kernelPresent, false, false, reuseAllowed) == KernelDecision.REUSE
        }
        if (!prepareOnly) {
            host.updateAttemptState { it.copy(switchingPlayback = true) }
            val sameContentRestart = !reset && host.isSameContentRestart()
            host.view()?.onNewPlayStarted(sameContentRestart)
            host.view()?.clearArtwork()
        }
        val vs = host.currentSeries(vod.playFlag, vod.playIndex)
        if (vs == null) {
            host.handleResolvePlayUrlFailed(PlaybackController.str(R.string.player_get_info_error))
            return
        }
        if (!prepareOnly) {
            val startedKey = host.startedProgressKey()
            val sameContentReuse = startedKey != null
                && !KernelReusePolicy.isCrossContentSwitch(startedKey, host.progressKey())
            if (sameContentReuse) {
                host.view()?.showTip("", true, false)
            } else {
                host.view()?.showTip(PlaybackController.str(R.string.player_getting_info), true, false)
            }
            host.publishTitle()
        }

        host.stopParse()
        host.beginNewPlay()
        host.syncDecodeFromGlobal()
        host.setWebPlayUrl(null)
        host.setWebHeaderMap(null)
        host.initParseLoadFound()

        if (!prepareOnly) {
            host.view()?.stopOtherPlayers()
            host.view()?.resetDanmu()
            host.view()?.clearLyric()
            if (reusePlayer) {
                savePreviousContentProgress()
                host.view()?.clearVideoFrame()
            } else if (kernelPresent) {
                host.view()?.releasePlayer()
            }
            ImgUtil.clearMemoryCache()
        }
        host.setSubtitleCacheKey(
            episodeProgressKey(vod.sourceKey, vod.id, vod.playFlag, vs.name) + "-subt"
        )
        // ⚠️ 进度键**不能**含 `playIndex`：
        // 用户开「倒序」时同一集的 `playIndex` 会变（第22集可能是 2 也可能是 22），
        // 含下标就会为同一集生成两个进度键 ⇒「同一集在不同入口的进度不一致」。
        // 集名（`vs.name`）+ 线路是唯一稳定的身份。
        host.setProgressKey(episodeProgressKey(vod.sourceKey, vod.id, vod.playFlag, vs.name))
        if (!prepareOnly) {
            PlaybackProgress.onEpisodeStart(host.vod())
        }
        host.startResolvePlayUrlTimeout()
        val inherit = host.attemptState()
        if (inherit.pendingInheritProgress > 0 && !TextUtils.isEmpty(inherit.pendingInheritKey)) {
            if (!prepareOnly) host.inheritProgressFrom(inherit.pendingInheritKey, inherit.pendingInheritProgress)
            AppLog.i("echo-switchSource inherit progress " + inherit.pendingInheritProgress + "ms from " + inherit.pendingInheritKey)
        }
        host.updateAttemptState { it.copy(pendingInheritKey = null, pendingInheritProgress = 0) }
        if (reset && !prepareOnly) {
            host.clearInheritProgress()
            WatchProgressStore.clear(host.progressOwner(), host.progressKey())
            val subtitleCacheKey = MD5.string2MD5(host.subtitleCacheKey())
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                AppGraph.cacheRepository.delete(subtitleCacheKey, 0)
            }
        } else if (!prepareOnly) {
            host.migrateProgressOnLineSwitch()
            host.inheritProgressIfNeeded()
            host.view()?.setSubtitleViewVisible(false)
        }

        val seriesUrl = requireNotNull(vs.url)
        val thunderGen = host.resolverCurrentGen()
        // 离线优先：本集已有缓存文件时直接喂本地路径，不再解析/代理/净化
        val localFile = if (OfflinePlayback.isLocalPath(seriesUrl)) {
            seriesUrl
        } else {
            // ⚠️ 先按集名查、再按下标兜底：用户开了「倒序」时 `playIndex` 是倒序后的下标，
            // 而缓存条目里的 `episodeIndex` 是源站顺序 —— 只按下标查会查不到本集，
            // 于是明明缓存过却走了在线（真机上表现为「缓存入口播放却播的是在线内容」）。
            OfflinePlayback.cachedFileForName(host.sourceKey(), vod.id, vod.playFlag, vs.name)
                ?: OfflinePlayback.cachedFileFor(
                    host.sourceKey(),
                    vod.id,
                    vod.playFlag,
                    vod.playIndex,
                )
        }
        if (!localFile.isNullOrEmpty()) {
            AppLog.i("echo-offline-play: " + localFile)
            host.view()?.showParse(false)
            host.cancelPlayTimeout()
            // 本地播放（缓存 / 本地视频）没有网络流量：网速显示恒为 0，直接标记为不显示
            host.markLocalPlayback(true)
            val localUri = OfflinePlayback.toPlayableUri(localFile)
            // 投屏面板靠 webPlayUrl 取地址：离线页没有解析流程，这里补上，
            // 否则投屏按钮点下去只会弹「没有投屏地址」
            host.setWebPlayUrl(localUri)
            playUrl(thunderGen, localUri, null)
            return
        }
        val magnetPending = Thunder.isMagnetUrl(seriesUrl)
        if (Thunder.play(seriesUrl, object : Thunder.ThunderCallback {
                override fun status(code: Int, info: String) {
                    host.view()?.showTip(info, code >= 0, code < 0)
                }

                override fun list(urlMap: MutableMap<Int, String>) {
                }

                override fun play(url: String) {
                    playUrl(thunderGen, url, null)
                }
            })
        ) {
            host.view()?.showParse(false)
            if (magnetPending && !prepareOnly) {
                host.cancelPlayTimeout()
                host.view()?.showTip(PlaybackController.str(R.string.thunder_parsing), true, false)
            }
            return
        }

        if (host.preloadConsumeResult(host.progressKey())) return
        val svm = host.sourceViewModel()
        if (svm != null) {
            svm.getPlay(host.sourceKey(), vod.playFlag, host.progressKey(), vs.url, host.subtitleCacheKey())
        }
    }

    private fun isIdleKernelReusable(kernelPresent: Boolean): Boolean {
        if (!kernelPresent) return false
        val bridge = host.view() ?: return false
        return bridge.playState() == PlayState.IDLE
    }

    fun isCrossContentReuseAllowed(): Boolean {
        val bridge = host.view() ?: return false
        if (bridge.mediaPlayer() == null) return false
        return !bridge.isKernelErrored()
    }

    private fun savePreviousContentProgress() {
        val bridge = host.view() ?: return
        if (TextUtils.isEmpty(host.progressKey())) return
        val position = bridge.currentPosition()
        if (position <= 0) return
        WatchProgressStore.save(host.progressOwner(), host.progressKey(), position, bridge.duration())
    }

    fun playUrl(gen: Int, url: String, headers: HashMap<String, String>?) {
        if (!host.resolverIsParseResultCurrent(gen)) {
            AppLog.i("echo-ignore stale parse result")
            return
        }
        playUrlGeneration = gen
        playUrl(url, headers)
    }

    fun playUrl(url: String, headers: HashMap<String, String>?) {
        host.syncDecodeFromGlobal()
        // 本地缓存文件（含降级模式的本地 index.m3u8）不走代理、不做 M3U8 净化
        if (OfflinePlayback.isLocalPath(url)) {
            host.updateAttemptState { it.copy(localProxySession = false) }
            host.markLocalPlayback(true)
            goPlayUrl(OfflinePlayback.toPlayableUri(url), null)
            return
        }
        host.markLocalPlayback(false)
        val target = attachProxySiteKey(url)
        host.updateAttemptState { it.copy(localProxySession = SourcePolicy.isLocalProxyUrl(target)) }
        SlowOpenSignal.reset()
        host.startSwitchLinePlayTimeout(MediaSources.isoHeaders(headers))
        if (!KV.get(KVKeys.M3U8_PURIFY, false)) {
            goPlayUrl(target, headers)
            return
        }
        if (target.startsWith("http://127.0.0.1") || !target.contains(".m3u8")) {
            goPlayUrl(target, headers)
            return
        }
        val vod = host.vod()
        if (vod != null && DefaultConfig.noAd(vod.playFlag)) {
            goPlayUrl(target, headers)
            return
        }
        AppLog.i("echo-playM3u8:" + target)
        host.view()?.playM3u8(target, headers, playUrlGeneration)
        host.setWebPlayUrl(target)
    }

    fun goPlayUrl(url: String, headers: HashMap<String, String>?) {
        host.updateAttemptState { it.copy(isoSession = MediaSources.isoHeaders(headers)) }
        if (host.attemptState().castAborted) {
            AppLog.i("echo-cast abort: drop late play url")
            host.cancelPlayTimeout()
            return
        }
        AppLog.i("echo-goPlayUrl:" + url)
        if (TextUtils.isEmpty(url)) {
            host.handleResolvePlayUrlFailed(PlaybackController.str(R.string.player_play_url_empty))
            return
        }
        val bridge = host.view()
        if (bridge == null || !bridge.isPageAlive()) return
        val generation = host.resolverCurrentGen()
        playUrlGeneration = generation
        val finalUrl = url
        scope.launch {
            val live = host.view()
            if (live == null || !live.isPageAlive()) return@launch
            if (host.attemptState().switchStopPending) {
                AppLog.i("echo-ignore goPlayUrl while source switching")
                return@launch
            }
            if (host.attemptState().castAborted) {
                AppLog.i("echo-cast abort: drop late play url")
                host.cancelPlayTimeout()
                return@launch
            }
            if (generation != host.resolverCurrentGen()) {
                AppLog.i("echo-ignore goPlayUrl of stale parse result")
                host.resolverCancelParseTimeout()
                return@launch
            }
            host.setWebPlayUrl(finalUrl)
            host.stopParse()
            if (host.attemptState().castPrepareOnly) {
                host.closeCastPrepare()
                host.cancelPlayTimeout()
                AppLog.i("echo-cast prepare: url resolved, keep playback off")
                return@launch
            }
            if (host.view() == null) return@launch
            var targetUrl = finalUrl
            try {
                val playerType = requireNotNull(host.playerCfg()).getInt("pl")
                if (playerType >= 10 && PlayerCatalog.exists(playerType)) {
                    host.view()?.releasePlayer()
                    val vod = host.vod()
                    val seriesMap = vod?.seriesMap
                    val series = if (vod == null || seriesMap == null) {
                        null
                    } else {
                        seriesMap[vod.playFlag]
                    }
                    val vs = if (vod == null || series == null || vod.playIndex < 0 || vod.playIndex >= series.size) {
                        null
                    } else {
                        series[vod.playIndex]
                    }
                    val playTitle = requireNotNull(vod).name + if (vs == null) "" else " " + vs.name
                    host.view()?.showTip(PlaybackController.str(R.string.player_call_external_play, PlayerCatalog.name(playerType)), true, false)
                    val progress = host.getSavedProgress(host.progressKey())
                    val callResult = host.view()?.playExternalPlayer(
                        playerType, targetUrl, playTitle, host.playSubtitle(), headers, progress
                    ) ?: false
                    host.view()?.showTip(
                        PlaybackController.str(
                            R.string.player_call_external_result,
                            PlayerCatalog.name(playerType),
                            if (callResult) PlaybackController.str(R.string.common_success) else PlaybackController.str(R.string.common_failed)
                        ),
                        callResult,
                        !callResult
                    )
                    return@launch
                }
            } catch (e: JSONException) {
                AppLog.e("PlaybackController", e)
            }
            host.setPlayTimeoutBasePosition(host.getSavedProgress(host.progressKey()))
            val forceExoPlayer = targetUrl.startsWith("data:application/dash+xml;base64,")
                || targetUrl.contains(".mpd") || targetUrl.contains("type=mpd")
            if (targetUrl.startsWith("data:application/dash+xml;base64,")) {
                host.view()?.applyPlayerConfigToView()
                requireNotNull(App.getInstance()) { "app instance not ready" }
                App.dashData = targetUrl.split("base64,")[1]
                targetUrl = ControlManager.get().getAddress(true) + "dash/proxy.mpd"
            } else if (targetUrl.contains(".mpd") || targetUrl.contains("type=mpd")) {
                host.view()?.applyPlayerConfigToView()
            } else {
                host.view()?.applyPlayerConfigToView()
            }
            if (PlaybackController.looksLikeAudioUrl(targetUrl)) {
                host.view()?.useTextureRenderForAudio()
            }
            if (host.attemptState().castAborted) {
                AppLog.i("echo-cast abort: drop play url at fire")
                host.cancelPlayTimeout()
                return@launch
            }
            if (generation != host.resolverCurrentGen()) {
                AppLog.i("echo-ignore play url at fire: stale generation")
                return@launch
            }
            if (host.attemptState().castPrepareOnly) {
                AppLog.i("echo-cast prepare: drop play url at fire")
                host.cancelPlayTimeout()
                return@launch
            }
            host.view()?.startVideoPlayback(targetUrl, headers, forceExoPlayer)
        }
    }

    private fun attachProxySiteKey(url: String): String {
        if (TextUtils.isEmpty(url) || TextUtils.isEmpty(host.sourceKey())) return url
        if (!url.startsWith(ControlManager.get().getAddress(true) + "proxy?")) return url
        if (url.contains("siteKey=")) return url
        return try {
            url + (if (url.contains("?")) "&" else "?") + "siteKey=" + URLEncoder.encode(host.sourceKey(), "UTF-8")
        } catch (th: Throwable) {
            url + (if (url.contains("?")) "&" else "?") + "siteKey=" + host.sourceKey()
        }
    }
}
