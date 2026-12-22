package com.zpro.avbox.player

import android.os.Looper
import android.text.TextUtils
import com.zpro.avbox.R
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.base.App
import com.zpro.avbox.bean.EpisodePlaylist
import com.zpro.avbox.bean.ParseBean
import com.zpro.avbox.bean.SourceBean
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.WatchProgressStore
import com.zpro.avbox.player.core.SlowOpenSignal
import com.zpro.avbox.player.core.VideoCodecInfo
import com.zpro.avbox.offline.OfflinePlayback
import com.zpro.avbox.server.CastFileServer
import com.zpro.avbox.server.ControlManager
import com.zpro.avbox.sourcedata.SourceHelper
import com.zpro.avbox.sourcedata.SourceViewModel
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.LanguageManager
import com.zpro.avbox.util.PlaybackSpeed
import com.zpro.avbox.util.PlaybackTimeMarks
import com.zpro.avbox.player.state.NearEndRules
import com.zpro.avbox.player.state.PlaybackEntryKind
import com.zpro.avbox.player.state.PlaybackPath
import com.zpro.avbox.player.state.PlaybackPathPrompt
import com.zpro.avbox.player.core.PlayState
import com.zpro.avbox.player.engine.SourcePolicy
import com.zpro.avbox.player.engine.iso.IsoSessionSignal
import com.zpro.avbox.player.usecase.M3u8PurifyUseCase
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.HashMap
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PlaybackController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var vod: VodInfo? = null

    @Volatile
    private var playerCfg: JSONObject? = null
    private var sourceKey: String = ""
    private var sourceBean: SourceBean? = null

    data class PlaybackSelection(val flag: String?, val index: Int)

    private val _selection = MutableStateFlow(PlaybackSelection(null, 0))

    val selection: StateFlow<PlaybackSelection> = _selection.asStateFlow()

    private val _quality = MutableStateFlow<JSONObject?>(null)

    val quality: StateFlow<JSONObject?> = _quality.asStateFlow()

    private val _persistedPlayerCfg = MutableStateFlow<String?>(null)

    val persistedPlayerCfg: StateFlow<String?> = _persistedPlayerCfg.asStateFlow()

    /**
     * 当前选集列表的**展示顺序**（全部剧集 / 仅缓存）。
     *
     * `vod.playIndex` 始终是源站集号，这里只表达「列表怎么排」与「上一集/下一集是谁」。
     * 从缓存入口进来时由外部注入缓存视图（含用户拖拽的自定义顺序），按「全部剧集」播放时为 null。
     */
    private val _episodePlaylist = MutableStateFlow<EpisodePlaylist?>(null)

    val episodePlaylist: StateFlow<EpisodePlaylist?> = _episodePlaylist.asStateFlow()

    private var playbackEntry: PlaybackEntryKind = PlaybackEntryKind.Online

    /**
     * 上一次**评估过**的路径（不一定提示过）：连续同路径只提示一次，只有路径切换才再提示。
     *
     * ⚠️ 首次被入口规则静默时也必须记下当时路径（缓存入口 → 缓存），否则第二次同路径
     * 会被当成「路径变化」而误提示。
     */
    private var lastEvaluatedPath: PlaybackPath? = null

    /** 本次播放的第一集还没评估过（入口策略只作用于第一集）。 */
    private var firstPlayPending = false

    /** 上一次设置入口时的内容键（`sourceKey|vodId|flag`），用于让 [setPlaybackEntry] 幂等。 */
    private var entryContentKey: String? = null

    private val progress: PlaybackProgressTracker = PlaybackProgressTracker(object : PlaybackProgressTracker.Host {
        override fun playerCfg(): JSONObject? = this@PlaybackController.playerCfg

        override fun vod(): VodInfo? = this@PlaybackController.vod

        override fun currentSession(): PlaybackSession? = this@PlaybackController.currentSession

        override fun attemptState(): PlaybackAttemptState = st

        override fun updateAttemptState(block: (PlaybackAttemptState) -> PlaybackAttemptState) {
            this@PlaybackController.updateAttemptState(block)
        }
    })

    private var subtitleCacheKey: String? = null
    private var playSubtitle: String? = null
    private var playLyric: String? = null
    private var lyricCacheKey: String? = null

    private var qualityResult: JSONObject? = null

    private var m3u8ProxyUrl: String? = null
    private var m3u8SourceUrl: String? = null

    fun startSession(session: PlaybackSession) {
        cancelInFlight()
        timeouts.cancelPendingCompletionDrop()
        resolver.resetGen()
        val previousSession = currentSession
        val contentChanged = previousSession == null ||
            !TextUtils.equals(previousSession.playbackKey(), session.playbackKey())
        if (contentChanged) {
            music.clearArtworks()
        }
        // 纯音频确认必须绑定当前内容：否则「先播纯音频、再播带视频轨的内容」时这个标记会残留，
        // 使视频内容被 isConfirmedAudioOnly() 误判为音频并自动跳进音乐页。
        music.onNewContent()
        currentSession = session
        if (contentChanged) {
            progress.clearStartedPlaybackKey()
        }
        if (st.castAborted) AppLog.i("echo-cast abort clear: new playback session")
        st = st.beginSession()
        clearM3u8ProxyUrl()
        vod = session.vod()
        _selection.value = PlaybackSelection(vod?.playFlag, vod?.playIndex ?: 0)
        qualityResult = null
        _quality.value = null
        sourceKey = session.sourceKey()
        sourceBean = ApiConfig.get().getSource(sourceKey)
        ApiConfig.get().setCurrentPlaySourceKey(sourceKey)
        initPlayerCfg()
        _persistedPlayerCfg.value = vod?.playerCfg
    }

    fun initPlayerCfg() {
        config.initPlayerCfg()
    }

    fun updateSelection(flag: String?, index: Int) {
        val current = vod ?: return
        val updated = current.copy(
            playFlag = flag,
            playIndex = index,
            playNote = current.seriesMap?.get(flag)?.getOrNull(index)?.name ?: "",
        )
        vod = updated
        currentSession?.adoptVod(updated)
        view?.onSessionVodUpdated(updated)
        _selection.value = PlaybackSelection(flag, index)
        syncPlaylistSelection()
    }

    /**
     * 换掉控制器持有的内容（剧集列表），**不打断**当前正在播放的流。
     *
     * 用途：缓存入口起播时播放器的 `seriesMap` 只有已缓存集，切到「全部剧集」后
     * 需要换成源站全量列表，否则在全集里点选集会因下标越界而「点了没反应」。
     *
     * ⚠️ 只改内容与选集，不触碰内核：地址已经在播，不需要重新解析。
     */
    fun adoptContent(info: VodInfo) {
        val previous = vod ?: return
        vod = info
        currentSession?.adoptVod(info)
        view?.onSessionVodUpdated(info)
        _selection.value = PlaybackSelection(info.playFlag, info.playIndex)
        syncPlaylistSelection()
        AppLog.i(
            "echo-p2 adoptContent: " + info.playFlag + "/" + info.playIndex +
                " (was " + previous.playFlag + "/" + previous.playIndex + ")",
        )
    }

    /**
     * 更新选集面板的展示顺序（全部剧集 / 仅缓存）。
     *
     * 只影响面板排序与「上一集/下一集」的目标，不改 `seriesMap`、也不改 `playIndex` ——
     * 同一集的源站集号在两种视图下必须一致，否则续播点/字幕/弹幕缓存键会分裂。
     */
    fun updateEpisodePlaylist(playlist: EpisodePlaylist?) {
        _episodePlaylist.value = playlist
    }

    /**
     * 播放入口：决定**首次**起播是否需要提示路径（在线 / 缓存 / 历史）。
     *
     * ⚠️ 只在「真正进入一次播放」时调用，不要在每次 [com.zpro.avbox.player.PlaybackStarter.play]
     * 前都调 —— 小窗切集也会走起播链路，**重复调用会把 `firstPlayPending` 又置回 true**，
     * 于是每次切集都被当成「首次起播」，后续的「路径变化才提示」规则完全失效。
     * 这里按「内容是否变化」幂等：同一部片同一线路重复设置不重置状态。
     *
     * ⚠️ 跨页面的一次性重置由 [resetPlaybackPathPrompt] 负责（每个播放页容器创建时调用），
     * 不能靠这里的幂等 —— 同一个内容键从不同入口进来时 `sameContent` 为 true，
     * 会把上一次入口的判定结果（`lastEvaluatedPath` / `firstPlayPending`）带到这一次，
     * 真机表现就是「缓存入口播过一次缓存，之后任何入口播缓存都不提示」。
     */
    fun setPlaybackEntry(entry: PlaybackEntryKind, contentKey: String? = null) {
        val sameContent = contentKey != null && contentKey == entryContentKey
        // 入口变了也要重置：同一个内容键从不同入口进来（先缓存入口、后在线入口）
        // 必须重新判一次，否则会把上一次入口的结论当成这一次的。
        val sameEntry = entry == playbackEntry
        playbackEntry = entry
        if (sameContent && sameEntry) return
        entryContentKey = contentKey
        lastEvaluatedPath = null
        firstPlayPending = true
    }

    /**
     * 重置路径提示状态 —— 每次**进入一个播放页**（容器创建）时调用一次。
     *
     * 三条入口路线（在线 / 缓存 / 历史）的首次判断必须彼此独立：退出页面重进播放，
     * 上一次的「当前是离线播放」标记不能留到这一次。
     */
    fun resetPlaybackPathPrompt() {
        playbackEntry = PlaybackEntryKind.Online
        lastEvaluatedPath = null
        firstPlayPending = false
        entryContentKey = null
    }

    /**
     * 按当前这一集的实际路径决定要不要给「正在播放缓存 / 在线播放」提示。
     *
     * 判据必须与 [com.zpro.avbox.player.PlaybackStarter.play] 完全一致 ——
     * 那里是**先按集名查、再按集号兜底**（倒序时下标不可信）。
     * 以前这里只按下标查，于是「明明播的是缓存」也会被判成在线，
     * 提示自然不会出现。
     */
    fun notifyPlaybackPathIfNeeded() {
        val current = vod() ?: return
        val bridge = view ?: return
        val vs = current.seriesMap?.get(current.playFlag)?.getOrNull(current.playIndex)
        val local = OfflinePlayback.isLocalPath(vs?.url)
            || OfflinePlayback.cachedFileForName(
                sourceKey(),
                current.id,
                current.playFlag,
                vs?.name,
            ) != null
            || OfflinePlayback.cachedFileFor(
                sourceKey(),
                current.id,
                current.playFlag,
                current.playIndex,
            ) != null
        val path = if (local) PlaybackPath.Local else PlaybackPath.Online
        val first = firstPlayPending
        // ⚠️ 首次即使被入口规则静默也要「消费」掉并记下当时的路径：
        // 否则 `firstPlayPending` 永远为 true（入口规则持续生效），或 `lastEvaluatedPath`
        // 一直为 null（下一次同路径被误判成「路径变化」而重复提示）。
        val target = PlaybackPathPrompt.next(path, lastEvaluatedPath, first, playbackEntry)
        lastEvaluatedPath = path
        firstPlayPending = false
        if (target == null) return
        AppLog.i(
            "echo-path-hint path=" + path + " first=" + first +
                " entry=" + playbackEntry + " name=" + vs?.name,
        )
        bridge.showPathHint(target)
    }

    private fun syncPlaylistSelection() {
        val current = _episodePlaylist.value ?: return
        val index = vod?.playIndex ?: return
        if (current.currentNumber != index) _episodePlaylist.value = current.copy(currentNumber = index)
    }

    private fun publishPersistedPlayerCfg(cfg: String) {
        val updated = vod?.copy(playerCfg = cfg)
        if (updated != null) {
            vod = updated
            currentSession?.adoptVod(updated)
        }
        _persistedPlayerCfg.value = cfg
    }

    fun updatePlayerCfg(
        mutate: (JSONObject) -> Unit,
        suppressAutoSwitch: Boolean = false,
        suppressDecodeFallback: Boolean = false,
    ) {
        commitPlayerCfg(mutate, true, suppressAutoSwitch, suppressDecodeFallback)
    }

    fun commitPlayerCfg(
        mutate: (JSONObject) -> Unit,
        persist: Boolean,
        suppressAutoSwitch: Boolean = false,
        suppressDecodeFallback: Boolean = false,
    ): Boolean {
        if (suppressAutoSwitch) config.setAllowSwitchPlayer(false)
        if (suppressDecodeFallback) config.setAllowDecodeFallback(false)
        val current = playerCfg ?: return false
        val next = try {
            JSONObject(current.toString())
        } catch (th: Throwable) {
            AppLog.e("PlaybackController", th)
            return false
        }
        try {
            mutate(next)
        } catch (th: Throwable) {
            AppLog.e("PlaybackController", th)
            return false
        }
        playerCfg = next
        // 片头/片尾、倍速按「剧集」跨端共享：在线与离线播放写同一份，重进任一端都能回显
        PlaybackTimeMarks.writeIfChanged(sourceKey, vod?.id, next.optInt("st", 0), next.optInt("et", 0))
        // 倍速只在用户真正改动时落共享表：否则起播时套用的「默认倍速」会被当成这部剧的
        // 单独设置存下来，之后改全局默认就对它失效了。
        if (next.optDouble("sp", 1.0) != current.optDouble("sp", 1.0)) {
            PlaybackSpeed.writeIfChanged(sourceKey, vod?.id, next.optDouble("sp", 1.0).toFloat())
        }
        val bridge = view
        if (bridge != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                bridge.applyPlayerConfig(next)
            } else {
                bridge.runOnUi {
                    val latest = playerCfg
                    if (latest != null) bridge.applyPlayerConfig(latest)
                }
            }
        }
        if (persist) {
            val persisted = (config.playerCfgForPersist() ?: next).toString()
            scope.launch { publishPersistedPlayerCfg(persisted) }
        }
        return true
    }

    suspend fun getSavedProgress(url: String?): Long {
        return progress.getSavedProgress(url)
    }

    fun inheritProgressFrom(key: String?, position: Long) {
        progress.inheritProgressFrom(key, position)
    }

    fun inheritProgressIfNeeded() {
        progress.inheritProgressIfNeeded()
    }

    fun migrateProgressOnLineSwitch() {
        val started = progress.startedProgressKey()
        val key = progressKey()
        val userPicked = st.userPickedLine
        val live = view?.currentPosition() ?: 0L
        if (live > 0 || started.isNullOrEmpty()) {
            migrateProgressOnLineSwitchNow(userPicked, started, key, if (live > 0) live else 0L)
            return
        }
        scope.launch {
            migrateProgressOnLineSwitchNow(userPicked, started, key, getSavedProgress(started))
        }
    }

    private fun migrateProgressOnLineSwitchNow(userPicked: Boolean, started: String?, key: String?, position: Long) {
        if (!ProgressSampling.lineSwitchMigrate(userPicked, started, key, position)) return
        val duration = view?.duration() ?: 0L
        WatchProgressStore.save(progressOwner(), key, position, duration)
        AppLog.i("echo-switchLine migrate pos=" + position + " dur=" + duration + " key=" + key)
    }

    fun progressOwner(): String? = progress.progressOwner()

    fun currentSeries(flag: String?, index: Int): VodInfo.VodSeries? {
        val currentVod = vod ?: return null
        val seriesMap = currentVod.seriesMap ?: return null
        if (flag == null) return null
        val currentList = seriesMap[flag] ?: return null
        if (currentList.isEmpty()) return null
        val safeIndex = Math.max(0, Math.min(index, currentList.size - 1))
        return currentList[safeIndex]
    }

    fun isStalePlayResult(info: JSONObject): Boolean {
        val currentVod = vod
        if (currentVod == null || currentVod.seriesMap == null || TextUtils.isEmpty(progress.progressKey())) return false
        val resultKey = info.optString("proKey", "")
        if (!TextUtils.isEmpty(resultKey) && progress.progressKey() != resultKey) return true
        val resultFlag = info.optString("flag", "")
        if (!TextUtils.isEmpty(resultFlag) && resultFlag != currentVod.playFlag) return true
        val sourceUrl = info.optString("key", "")
        if (!TextUtils.isEmpty(sourceUrl)) {
            val vs = currentSeries(currentVod.playFlag, currentVod.playIndex)
            return vs != null && sourceUrl != vs.url
        }
        return false
    }

    fun publishQuality(info: JSONObject?) {
        try {
            val src = info ?: throw JSONException("invalid quality urls")
            val urls = JSONArray(src.optString("url"))
            if (urls.length() < 4 || urls.length() % 2 != 0) throw JSONException("invalid quality urls")
            qualityResult = JSONObject(src.toString())
            _quality.value = qualityResult
        } catch (th: Throwable) {
            qualityResult = null
            _quality.value = null
        }
    }

    fun quality(): JSONObject? = qualityResult

    fun getCastUrl(url: String?): String? {
        if (url == null || url.isEmpty()) return url
        if (isM3u8ProxyUrl(url) && !TextUtils.isEmpty(m3u8SourceUrl)) return m3u8SourceUrl
        // 本地文件（缓存视频/本地视频）：投屏设备只能吃 HTTP，且普遍要 Range 才能 seek/起播。
        // 登记成 token 后由 RemoteServer 的 /cast/<token> 按 Range 返回，地址换成局域网 IP。
        val localFile = localFileOf(url)
        if (localFile != null) {
            val token = CastFileServer.register(localFile)
            if (token != null) {
                val remote = CastFileServer.urlFor(token)
                if (remote.isNotEmpty()) {
                    AppLog.i("echo-cast: local -> " + remote)
                    return remote
                }
            }
            return null
        }
        val local = ControlManager.get().getAddress(true)
        val server = ControlManager.get().getAddress(false)
        if (!TextUtils.isEmpty(local) && !TextUtils.isEmpty(server) && url.startsWith(local)) {
            return server + url.substring(local.length)
        }
        return url
    }

    /** 把 `file://` / 本地路径还原成 [File]；不是本地路径返回 null。 */
    private fun localFileOf(url: String): java.io.File? {
        if (!OfflinePlayback.isLocalPath(url)) return null
        return try {
            val raw = if (url.startsWith("file://")) {
                val decoded = java.net.URI(url)
                decoded.path ?: url.removePrefix("file://")
            } else {
                url
            }
            val file = java.io.File(raw)
            if (file.exists() && file.isFile) file else null
        } catch (th: Throwable) {
            null
        }
    }

    fun isM3u8ProxyUrl(url: String?): Boolean {
        return !TextUtils.isEmpty(m3u8ProxyUrl) && url == m3u8ProxyUrl
    }

    fun onM3u8ProxyResolved(proxyUrl: String?, sourceUrl: String?) {
        m3u8ProxyUrl = proxyUrl
        m3u8SourceUrl = sourceUrl
    }

    fun m3u8SourceUrl(): String? = m3u8SourceUrl

    fun clearM3u8ProxyUrl() {
        m3u8ProxyUrl = null
        m3u8SourceUrl = null
    }

    fun vod(): VodInfo? = vod

    fun playerCfg(): JSONObject? = playerCfg

    fun sourceBean(): SourceBean? = sourceBean

    fun sourceKey(): String = sourceKey

    fun progressKey(): String? = progress.progressKey()

    fun setProgressKey(progressKey: String?) {
        progress.setProgressKey(progressKey)
    }

    fun subtitleCacheKey(): String? = subtitleCacheKey

    fun setSubtitleCacheKey(subtitleCacheKey: String?) {
        this.subtitleCacheKey = subtitleCacheKey
    }

    fun playSubtitle(): String? = playSubtitle

    fun setPlaySubtitle(playSubtitle: String?) {
        this.playSubtitle = playSubtitle
    }

    fun playLyric(): String? = playLyric

    fun setPlayLyric(playLyric: String?) {
        this.playLyric = playLyric
    }

    fun lyricCacheKey(): String? = lyricCacheKey

    fun setLyricCacheKey(lyricCacheKey: String?) {
        this.lyricCacheKey = lyricCacheKey
    }

    @Volatile
    private var view: PlaybackViewBridge? = null

    fun attachViewBridge(bridge: PlaybackViewBridge) {
        this.view = bridge
    }

    private val timeouts: PlaybackTimeouts = PlaybackTimeouts(object : PlaybackTimeouts.Callback {
        override fun onResolvePlayUrlTimeout() {
            handleResolvePlayUrlTimeout()
        }

        override fun onSwitchLinePlayTimeout() {
            handleSwitchLinePlayTimeout()
        }

        override fun onPendingCompletionDrop() {
            music.handlePendingCompletionDrop()
        }
    })

    private val config: PlaybackConfigDelegate = PlaybackConfigDelegate(object : PlaybackConfigDelegate.Host {
        override fun vod(): VodInfo? = this@PlaybackController.vod

        override fun sourceBean(): SourceBean? = this@PlaybackController.sourceBean

        override fun playerCfg(): JSONObject? = this@PlaybackController.playerCfg

        override fun sourceKey(): String = this@PlaybackController.sourceKey

        override fun setPlayerCfg(cfg: JSONObject) {
            this@PlaybackController.playerCfg = cfg
        }

        override fun commitPlayerCfg(mutate: (JSONObject) -> Unit, persist: Boolean): Boolean {
            return this@PlaybackController.commitPlayerCfg(mutate, persist)
        }

        override fun attemptState(): PlaybackAttemptState = st

        override fun updateAttemptState(block: (PlaybackAttemptState) -> PlaybackAttemptState) {
            this@PlaybackController.updateAttemptState(block)
        }
    })

    private val retry: PlaybackRetryDelegate = PlaybackRetryDelegate(object : PlaybackRetryDelegate.Host {
        override fun attemptState(): PlaybackAttemptState = st

        override fun updateAttemptState(block: (PlaybackAttemptState) -> PlaybackAttemptState) {
            this@PlaybackController.updateAttemptState(block)
        }

        override fun view(): PlaybackViewBridge? = this@PlaybackController.view

        override fun playerCfg(): JSONObject? = this@PlaybackController.playerCfg

        override fun commitPlayerCfg(mutate: (JSONObject) -> Unit, persist: Boolean): Boolean {
            return this@PlaybackController.commitPlayerCfg(mutate, persist)
        }

        override fun vod(): VodInfo? = this@PlaybackController.vod

        override fun updateSelection(flag: String?, index: Int) = this@PlaybackController.updateSelection(flag, index)

        override fun sourceBean(): SourceBean? = this@PlaybackController.sourceBean()

        override fun currentSeries(flag: String?, index: Int): VodInfo.VodSeries? =
            this@PlaybackController.currentSeries(flag, index)

        override fun progressKey(): String? = this@PlaybackController.progressKey()

        override suspend fun getSavedProgress(url: String): Long = this@PlaybackController.getSavedProgress(url)

        override fun inheritProgressFrom(key: String?, position: Long) {
            this@PlaybackController.inheritProgressFrom(key, position)
        }

        override fun videoCodecInfo(): VideoCodecInfo =
            this@PlaybackController.view?.videoCodecInfo() ?: VideoCodecInfo()

        override fun webPlayUrl(): String? = this@PlaybackController.webPlayUrl()

        override fun webHeaderMap(): HashMap<String, String>? = this@PlaybackController.webHeaderMap

        override fun resolverHasFoundUrls(): Boolean = resolver.hasFoundUrls()

        override fun resolverConsumeFoundUrl() {
            resolver.consumeFoundUrl()
        }

        override fun play(reset: Boolean) {
            this@PlaybackController.play(reset)
        }

        override fun playUrl(url: String, headers: HashMap<String, String>?) {
            this@PlaybackController.playUrl(url, headers)
        }

        override fun stopParse() {
            this@PlaybackController.stopParse()
        }

        override fun initParseLoadFound() {
            this@PlaybackController.initParseLoadFound()
        }

        override fun cancelPlayRequest() {
            fetch.cancelPlayRequest()
        }

        override fun cancelPlayTimeout() {
            this@PlaybackController.cancelPlayTimeout()
        }

        override fun startSwitchLinePlayTimeout(isoSession: Boolean) {
            this@PlaybackController.startSwitchLinePlayTimeout(isoSession)
        }

        override fun extendSwitchLinePlayTimeout(graceMs: Long) {
            this@PlaybackController.extendSwitchLinePlayTimeout(graceMs)
        }

        override fun isPlaybackStarted(): Boolean = this@PlaybackController.isPlaybackStarted()

        override fun stopMusicSessionForFailedPlayback() {
            music.stopMusicSessionForFailedPlayback()
        }

        override fun closeCastPrepare() {
            this@PlaybackController.closeCastPrepare()
        }

        override fun isCrossContentReuseAllowed(): Boolean = this@PlaybackController.isCrossContentReuseAllowed()
    })

    private val resolver: PlayUrlResolver = PlayUrlResolver(object : PlayUrlResolver.Host {
        override fun view(): PlaybackViewBridge? = this@PlaybackController.view

        override fun sourceBean(): SourceBean? = this@PlaybackController.sourceBean()

        override fun webHeaderMap(): HashMap<String, String>? = this@PlaybackController.webHeaderMap

        override fun setWebHeaderMap(headers: HashMap<String, String>?) {
            this@PlaybackController.webHeaderMap = headers
        }

        override fun webUserAgent(): String? = this@PlaybackController.webUserAgent

        override fun setWebUserAgent(userAgent: String?) {
            this@PlaybackController.webUserAgent = userAgent
        }

        override fun playUrl(url: String, headers: HashMap<String, String>?) {
            this@PlaybackController.playUrl(url, headers)
        }

        override fun playUrl(gen: Int, url: String, headers: HashMap<String, String>?) {
            this@PlaybackController.playUrl(gen, url, headers)
        }

        override fun cancelPlayRequest() {
            fetch.cancelPlayRequest()
        }

        override fun cancelM3u8Purify() {
            M3u8PurifyUseCase.cancelActive()
        }
    })

    @Volatile
    private var st: PlaybackAttemptState = PlaybackAttemptState()

    fun attemptState(): PlaybackAttemptState = st

    fun updateAttemptState(block: (PlaybackAttemptState) -> PlaybackAttemptState) {
        st = block(st)
    }

    fun beginNewPlay() {
        st = st.beginNewPlay()
        IsoSessionSignal.reset()
        timeouts.cancelPendingCompletionDrop()
        music.onNewPlayStarted()
    }

    private fun <T> probeKernelError(fallback: T, label: String, read: (ExoPlayer) -> T): T {
        try {
            val live = view?.mediaPlayer()
            if (live is ExoPlayer) return read(live)
        } catch (ignored: Throwable) {
            AppLog.d("PlaybackController", label + " probe failed")
        }
        return fallback
    }

    fun isLastErrorExceedsDecodeCapability(): Boolean =
        probeKernelError(false, "exo decode capability") { it.lastErrorExceedsDecodeCapability() }

    fun isLastErrorTenBitFormat(): Boolean =
        probeKernelError(false, "exo bit depth") { it.lastErrorTenBitFormat() }

    fun lastErrorHttpStatus(): Int =
        probeKernelError(0, "exo http status") { it.lastErrorHttpStatus() }

    fun rememberErrorHttpStatus() {
        st = st.copy(lastHttpStatus = lastErrorHttpStatus())
    }

    fun errorHttpStatusForTip(): Int {
        val live = lastErrorHttpStatus()
        return if (live > 0) live else st.lastHttpStatus
    }

    fun beginCastPrepare() {
        st = st.copy(castPrepareOnly = true)
    }

    fun isCastPrepareOnly(): Boolean = st.castPrepareOnly

    fun closeCastPrepare() {
        st = st.abortCastSession()
        resolver.nextGen()
        AppLog.i("echo-cast abort set: drop in-flight resolve results")
    }

    fun clearCastAbort() {
        val cleared = st.clearCastAbort()
        st = cleared.state
        if (cleared.value) AppLog.i("echo-cast abort clear")
    }

    fun markStoppedForSourceSwitch() {
        st = st.stoppedForSourceSwitch()
    }

    fun beginSourceSwitch(position: Long) {
        cancelPlayTimeout()
        stopParse()
        markStoppedForSourceSwitch()
        stopMusicSessionForFailedPlayback()
        setPendingInherit(progressKey(), position)
        setWebPlayUrl(null)
        setWebHeaderMap(null)
        initParseLoadFound()
    }

    fun consumeReusePlayerOnSwitch(): Boolean {
        val consumed = st.consumeReuseIntent()
        st = consumed.state
        return consumed.value
    }

    fun setReusePlayerOnSwitch(reuse: Boolean) {
        st = st.setReuseIntent(reuse)
    }

    fun setReleasePlayerOnSwitch(release: Boolean) {
        st = st.setReleaseIntent(release)
    }

    fun clearTriedLines() {
        st = st.linesExhausted()
    }

    fun setUserPickedLine(picked: Boolean) {
        st = st.copy(userPickedLine = picked)
    }

    fun resetAutoRetryState() {
        st = st.userSelfRescue()
    }

    fun prepareUserReplay() {
        resetAutoRetryState()
        clearTriedLines()
        setPlaybackStarted(false)
    }

    fun setPlaybackStarted(started: Boolean) {
        st = st.copy(playbackStarted = started)
    }

    fun setPlayTimeoutBasePosition(position: Long) {
        st = st.copy(playTimeoutBasePosition = position)
    }

    fun playTimeoutBasePosition(): Long {
        return st.playTimeoutBasePosition
    }

    fun isStartedPlayState(state: PlayState): Boolean {
        return state == PlayState.PREPARED || state == PlayState.BUFFERED || state == PlayState.PLAYING
    }

    fun markPlaybackStarted() {
        st = st.copy(playbackStarted = true)
        SlowOpenSignal.disarm()
        WatchProgressStore.onPlayStart(progressKey())
        cancelPlayTimeout()
    }

    fun onKernelPlayStateChanged(playState: PlayState): Boolean {
        if (webPlayUrl() == null || !isStartedPlayState(playState)) return false
        markPlaybackStarted()
        return true
    }

    fun onKernelPlayError() {
        rememberErrorHttpStatus()
        if (isPlaybackStarted()) {
            cancelPlayTimeout()
            view?.hideTipOnUiThread()
            if (retryAfterStartedError()) return
            scope.launch {
                if (autoRetry()) return@launch
                stopMusicSessionForFailedPlayback()
                showTerminalError()
            }
            return
        }
        scope.launch {
            if (!autoRetry()) {
                cancelPlayTimeout()
                stopMusicSessionForFailedPlayback()
                showTerminalError()
            }
        }
    }

    private fun showTerminalError() {
        val bridge = view ?: return
        if (!bridge.isPageAlive()) return
        bridge.showTip(terminalErrorText(str(R.string.player_error_play), playbackError = true), false, true)
    }

    fun onPlaybackCompleted() {
        if (!st.skipEndPending) return
        st = st.consumeSkipEnd()
        val preProgressKey = progressKey()
        val preOwner = progressOwner()
        clearTriedLines()
        val currentVod = vod()
        val episodes = currentVod?.seriesMap?.get(currentVod.playFlag)
        if (currentVod == null || episodes == null) {
            view?.toast(str(R.string.player_last_episode))
            return
        }
        // 连播顺序跟随**当前显示的列表**：缓存视图按用户拖拽的自定义顺序，
        // 全部剧集视图按源站顺序。列表里已经到头就是到头，不回落源站顺序。
        val playlist = _episodePlaylist.value
        val target = if (playlist != null) {
            playlist.neighbourNumber(forward = true)
        } else {
            (currentVod.playIndex + 1).takeIf { it in episodes.indices }
        }
        if (target == null) {
            view?.toast(str(R.string.player_last_episode))
            return
        }
        updateSelection(currentVod.playFlag, target)
        setUserPickedLine(false)
        setReusePlayerOnSwitch(true)
        play(false)
        if (preProgressKey != null) {
            WatchProgressStore.clear(preOwner ?: "", preProgressKey, discard = true)
        }
    }

    fun playAdjacentEpisode(forward: Boolean) {
        st = st.consumeSkipEnd()
        clearTriedLines()
        val boundaryText = if (forward) R.string.player_last_episode else R.string.player_first_episode
        val currentVod = vod()
        val episodes = currentVod?.seriesMap?.get(currentVod.playFlag)
        if (currentVod == null || episodes == null) {
            view?.toast(str(boundaryText))
            return
        }
        val playlistStep = _episodePlaylist.value?.let { it.neighbourNumber(forward) }
        val sourceStep = if (forward) currentVod.playIndex + 1 else currentVod.playIndex - 1
        // 有列表就用列表的相邻项（走到头就是到头），否则回落源站顺序。
        val nextIndex = if (_episodePlaylist.value != null) playlistStep else sourceStep
        if (nextIndex == null || nextIndex < 0 || nextIndex >= episodes.size) {
            view?.toast(str(boundaryText))
            return
        }
        updateSelection(currentVod.playFlag, nextIndex)
        setUserPickedLine(false)
        setReusePlayerOnSwitch(true)
        play(false)
    }

    fun onNearEndProgress(positionMs: Long, durationMs: Long) {
        if (!st.skipEndPending) return
        val et = playerCfg?.optInt("et", 0) ?: 0
        if (!NearEndRules.shouldAdvance(positionMs, durationMs, et)) return
        onPlaybackCompleted()
    }

    fun terminalErrorText(err: String, playbackError: Boolean): String {
        val httpStatus = if (playbackError) errorHttpStatusForTip() else 0
        return when {
            isSourceStub() -> str(R.string.player_source_invalid)
            isIsoBandwidthStopped() -> str(R.string.player_iso_bandwidth_low)
            isLastErrorExceedsDecodeCapability() -> str(
                if (isLastErrorTenBitFormat()) R.string.player_decode_10bit_tip
                else R.string.player_decode_exceeds_capability,
            )
            httpStatus > 0 -> str(R.string.player_error_play_http, httpStatus)
            else -> err
        }
    }

    fun isIsoBandwidthStopped(): Boolean =
        (st.isoSession || IsoSessionSignal.escalated()) && st.isoBandwidthSwitchTried

    fun isSourceStub(): Boolean = IsoSessionSignal.stubBytes() > 0

    fun isIsoEscalated(): Boolean = IsoSessionSignal.escalated()

    fun isPlaybackStarted(): Boolean {
        if (st.playbackStarted) return true
        val bridge = view ?: return false
        return isStartedPlayState(bridge.playState()) || hasPlaybackProgress(bridge.currentPosition()) || bridge.isPlaying()
    }

    private fun hasPlaybackProgress(progress: Long): Boolean {
        return progress > Math.max(st.playTimeoutBasePosition, 0) + 1000
    }

    fun startResolvePlayUrlTimeout() {
        timeouts.startResolvePlayUrlTimeout(resolvePlayUrlTimeoutMs())
    }

    private fun resolvePlayUrlTimeoutMs(): Long {
        val bean = sourceBean() ?: return PlaybackTimeouts.RESOLVE_PLAY_URL_TIMEOUT_MS
        return Math.max(PlaybackTimeouts.RESOLVE_PLAY_URL_TIMEOUT_MS, (bean.playTimeoutSeconds() + 1L) * 1000L)
    }

    fun startSwitchLinePlayTimeout(isoSession: Boolean) {
        if (!st.allowAutoSwitchLine) {
            cancelPlayTimeout()
            return
        }
        cancelPlayTimeout()
        val timeoutMs = PlaybackTimeouts.switchLinePlayTimeoutMs(isoSession, st.localProxySession)
        AppLog.i("echo-switchLinePlay start timeout:$timeoutMs localProxy=${st.localProxySession}")
        timeouts.startSwitchLinePlayTimeout(timeoutMs)
    }

    fun extendSwitchLinePlayTimeout(graceMs: Long) {
        if (!st.allowAutoSwitchLine) {
            cancelPlayTimeout()
            return
        }
        cancelPlayTimeout()
        AppLog.i("echo-switchLinePlay extend grace:$graceMs")
        timeouts.startSwitchLinePlayTimeout(graceMs)
    }

    fun cancelSwitchLinePlayTimeout() {
        cancelPlayTimeout()
    }

    fun cancelPlayTimeout() {
        timeouts.cancelPlayTimeout()
    }

    fun cancelResolvePlayUrlTimeout() {
        timeouts.cancelResolvePlayUrlTimeout()
    }

    fun retryAfterStartedError(): Boolean {
        return retry.retryAfterStartedError()
    }

    suspend fun autoRetry(): Boolean {
        return retry.autoRetry()
    }

    suspend fun tryNextLineIfEnabled(): Boolean {
        return retry.tryNextLineIfEnabled()
    }

    suspend fun tryNextLine(): Boolean {
        return retry.tryNextLine()
    }

    fun handleResolvePlayUrlTimeout() {
        scope.launch { retry.handleResolvePlayUrlTimeout() }
    }

    fun handleResolvePlayUrlFailed(err: String) {
        scope.launch { retry.handleResolvePlayUrlFailed(err) }
    }

    fun handleSwitchLinePlayTimeout() {
        scope.launch { retry.handleSwitchLinePlayTimeout() }
    }

    private val _webPlayUrl = MutableStateFlow<String?>(null)

    val webPlayUrlFlow: StateFlow<String?> = _webPlayUrl.asStateFlow()

    private var webHeaderMap: HashMap<String, String>? = null
    private var webUserAgent: String? = null

    private val fetch: PlaybackFetch = PlaybackFetch(this)

    private var currentSession: PlaybackSession? = null

    fun currentSession(): PlaybackSession? = currentSession

    fun clearSession() {
        currentSession = null
    }

    fun startVideoPlayback(
        view: PlayerKernelView,
        url: String,
        headers: HashMap<String, String>?,
        forceExoPlayer: Boolean,
        releaseKernel: () -> Unit,
        trackMemoryKey: String,
        renderRebuildGuard: (() -> Boolean)? = null,
        startLineTimeoutIso: Boolean? = null,
    ): Boolean {
        if (renderRebuildGuard != null && view.mediaPlayer != null && renderRebuildGuard() &&
            view.needsRenderRebuild(view.factoryRenderType())
        ) {
            view.requireKernelRebuild()
            AppLog.i("echo-render-changed: rebuild kernel on next start")
        }
        if (view.isKernelErrored()) {
            view.requireKernelRebuild()
            AppLog.i("echo-kernel-error: rebuild errored kernel on start")
        }
        val rebuildKernel = view.consumeKernelRebuildRequired()
        val kernelPresent = view.mediaPlayer != null
        val reusePlayer =
            KernelReusePolicy.decide(kernelPresent, rebuildKernel, forceExoPlayer, true) == KernelDecision.REUSE
        val sameContent = reusePlayer && isSameStartedContent()
        if (!reusePlayer && kernelPresent) releaseKernel()
        if (sameContent) view.saveCurrentProgress()
        view.setProgressKey(progressKey())
        view.setTrackMemoryKey(trackMemoryKey)
        markContentStarted()
        // 真正开始播放这一集了：此时「走本地缓存还是走网络」才确定，路径提示挂在这里。
        // 不能在 setData 之后立刻判断 —— 那时地址还没解析，一律会被判成「在线」。
        notifyPlaybackPathIfNeeded()
        st = st.copy(skipEndPending = true)
        if (headers != null) {
            view.setUrl(url, headers)
        } else {
            view.setUrl(url)
        }
        if (startLineTimeoutIso != null) startSwitchLinePlayTimeout(startLineTimeoutIso)
        if (reusePlayer) {
            val base = playTimeoutBasePosition()
            view.skipPositionWhenPlay((if (sameContent) view.resumePositionForReplay(base) else base).toInt())
            view.replay(false)
        } else {
            view.start()
        }
        return reusePlayer
    }

    fun markContentStarted() {
        progress.markContentStarted()
    }

    /**
     * 接管一段**已在播放**的内容（`PlayContainer.setData` 的 takeover 分支）。
     *
     * ⚠️ 这条路径**不经过** `startVideoPlayback`，所以不会走那里的
     * `notifyPlaybackPathIfNeeded()`。历史页进小窗恰好走这里（内核里已经是这一集），
     * 于是「首次必然提示一次路径」失效 —— 提示条永远不出现。这里补一次。
     */
    fun onSessionTakenOver(userPickedLine: Boolean) {
        markContentStarted()
        setUserPickedLine(userPickedLine)
        notifyPlaybackPathIfNeeded()
    }

    fun onNewPlayArmed(userPickedLine: Boolean, reusePlayerOnSwitch: Boolean) {
        setUserPickedLine(userPickedLine)
        if (reusePlayerOnSwitch) setReusePlayerOnSwitch(true)
    }

    fun clearStartedContent() {
        progress.clearStartedContent()
    }

    fun startedPlaybackKey(): String? = progress.startedPlaybackKey()

    fun startedProgressKey(): String? = progress.startedProgressKey()

    fun isSameContentRestart(): Boolean {
        val refresh = st.consumeRefreshKeepsProgress()
        st = refresh.state
        return ProgressSampling.restartKeepsProgress(
            st.userPickedLine,
            progress.startedPlaybackKey(),
            currentSession?.playbackKey(),
            refresh.value,
        )
    }

    fun isSameStartedContent(): Boolean = progress.isSameStartedContent()

    fun initFetch() {
        fetch.init()
    }

    fun releaseFetch() {
        fetch.release()
    }

    fun viewBridge(): PlaybackViewBridge? = view

    fun setCurrentArtwork(artwork: String?) {
        music.currentArtwork = artwork
    }

    fun webPlayUrl(): String? = _webPlayUrl.value

    fun setWebPlayUrl(webPlayUrl: String?) {
        _webPlayUrl.value = webPlayUrl
    }

    fun webHeaderMap(): HashMap<String, String>? = webHeaderMap

    fun setWebHeaderMap(webHeaderMap: HashMap<String, String>?) {
        this.webHeaderMap = webHeaderMap
    }

    fun webUserAgent(): String? = webUserAgent

    fun setWebUserAgent(webUserAgent: String?) {
        this.webUserAgent = webUserAgent
    }

    fun initParse(flag: String?, useParse: Boolean, playUrl: String, url: String) {
        resolver.initParse(flag, useParse, playUrl, url)
    }

    fun requestParse(pb: ParseBean) {
        resetAutoRetryState()
        clearTriedLines()
        doParse(pb)
    }

    fun doParse(pb: ParseBean) {
        clearCastAbort()
        resolver.doParse(pb)
    }

    fun stopParse() {
        resolver.stopParse()
    }

    fun initParseLoadFound() {
        resolver.initParseLoadFound()
    }

    fun isParseResultCurrent(gen: Int): Boolean {
        return resolver.isParseResultCurrent(gen)
    }

    fun stopLoadWebView(destroy: Boolean) {
        resolver.stopLoadWebView(destroy)
    }

    fun isSwitchStopPending(): Boolean {
        return st.switchStopPending
    }

    fun setPendingInherit(key: String?, progress: Long) {
        this.progress.setPendingInherit(key, progress)
    }

    /**
     * 集名展示转换钩子（可选）。
     *
     * `player` 包不允许依赖 `data`（净化规则在 data 层），所以由宿主注入：
     * `PlayContainer` 在容器初始化/净化开关切换时设置它，把「站点集名」换成展示名。
     * 回调带同一线路的集名列表与当前下标：裸 `720` 这类歧义数字要结合上下集判断。
     * null = 原样显示。
     */
    private var titleTransform: ((String?, List<String?>?, Int) -> String?)? = null

    fun setTitleTransform(transform: ((String?, List<String?>?, Int) -> String?)?) {
        titleTransform = transform
    }

    fun publishTitle() {
        if (view == null) return
        val currentVod = vod() ?: return
        val vs = currentSeries(currentVod.playFlag, currentVod.playIndex) ?: return
        val seriesList = currentVod.seriesMap?.get(currentVod.playFlag)
        val episodeNames = seriesList?.map { it.name }
        val safeIndex = if (seriesList.isNullOrEmpty()) {
            currentVod.playIndex
        } else {
            Math.max(0, Math.min(currentVod.playIndex, seriesList.size - 1))
        }
        val displayName = titleTransform?.invoke(vs.name, episodeNames, safeIndex) ?: vs.name
        view?.setTitle(currentVod.name + " " + displayName)
    }

    private val starter: PlaybackStarter = PlaybackStarter(object : PlaybackStarter.Host {
        override fun attemptState(): PlaybackAttemptState = st

        override fun updateAttemptState(block: (PlaybackAttemptState) -> PlaybackAttemptState) {
            this@PlaybackController.updateAttemptState(block)
        }

        override fun view(): PlaybackViewBridge? = this@PlaybackController.view

        override fun vod(): VodInfo? = this@PlaybackController.vod

        override fun playerCfg(): JSONObject? = this@PlaybackController.playerCfg

        override fun sourceKey(): String = this@PlaybackController.sourceKey()

        override fun currentSeries(flag: String?, index: Int): VodInfo.VodSeries? =
            this@PlaybackController.currentSeries(flag, index)

        override fun playSubtitle(): String? = this@PlaybackController.playSubtitle()

        override fun progressKey(): String? = this@PlaybackController.progressKey()

        override fun progressOwner(): String? = this@PlaybackController.progressOwner()

        override fun startedProgressKey(): String? = progress.startedProgressKey()

        override fun isSameContentRestart(): Boolean = this@PlaybackController.isSameContentRestart()

        override fun subtitleCacheKey(): String? = this@PlaybackController.subtitleCacheKey()

        override fun setProgressKey(key: String?) {
            this@PlaybackController.setProgressKey(key)
        }

        override fun setSubtitleCacheKey(key: String?) {
            this@PlaybackController.setSubtitleCacheKey(key)
        }

        override suspend fun getSavedProgress(url: String?): Long = this@PlaybackController.getSavedProgress(url)

        override fun inheritProgressFrom(key: String?, position: Long) {
            this@PlaybackController.inheritProgressFrom(key, position)
        }

        override fun inheritProgressIfNeeded() {
            this@PlaybackController.inheritProgressIfNeeded()
        }

        override fun migrateProgressOnLineSwitch() {
            this@PlaybackController.migrateProgressOnLineSwitch()
        }

        // 网速显示由 `PlayerActionsDelegate.refreshSystemInfo` 按当前播放地址判定，
        // 这里无需转发
        override fun markLocalPlayback(local: Boolean) = Unit

        override fun clearInheritProgress() {
            progress.clearInheritProgress()
        }

        override fun handleResolvePlayUrlFailed(err: String) {
            this@PlaybackController.handleResolvePlayUrlFailed(err)
        }

        override fun publishTitle() {
            this@PlaybackController.publishTitle()
        }

        override fun beginNewPlay() {
            this@PlaybackController.beginNewPlay()
        }

        override fun consumeReusePlayerOnSwitch(): Boolean = this@PlaybackController.consumeReusePlayerOnSwitch()

        override fun stopParse() {
            this@PlaybackController.stopParse()
        }

        override fun initParseLoadFound() {
            this@PlaybackController.initParseLoadFound()
        }

        override fun setWebPlayUrl(url: String?) {
            this@PlaybackController.setWebPlayUrl(url)
        }

        override fun setWebHeaderMap(headers: HashMap<String, String>?) {
            this@PlaybackController.setWebHeaderMap(headers)
        }

        override fun startResolvePlayUrlTimeout() {
            this@PlaybackController.startResolvePlayUrlTimeout()
        }

        override fun startSwitchLinePlayTimeout(isoSession: Boolean) {
            this@PlaybackController.startSwitchLinePlayTimeout(isoSession)
        }

        override fun cancelPlayTimeout() {
            this@PlaybackController.cancelPlayTimeout()
        }

        override fun closeCastPrepare() {
            this@PlaybackController.closeCastPrepare()
        }

        override fun setPlayTimeoutBasePosition(position: Long) {
            this@PlaybackController.setPlayTimeoutBasePosition(position)
        }

        override fun invalidatePreload() {
            this@PlaybackController.invalidatePreload()
        }

        override fun syncDecodeFromGlobal() {
            config.syncDecodeFromGlobal()
        }

        override fun preloadConsumeResult(key: String?): Boolean = preload.consumeResult(key)

        override fun sourceViewModel(): SourceViewModel? = fetch.sourceViewModel()

        override fun resolverNextGen() {
            resolver.nextGen()
        }

        override fun resolverCurrentGen(): Int = resolver.currentGen()

        override fun resolverIsParseResultCurrent(gen: Int): Boolean = resolver.isParseResultCurrent(gen)

        override fun resolverCancelParseTimeout() {
            resolver.cancelParseTimeout()
        }
    })

    fun play(reset: Boolean) {
        clearCastAbort()
        starter.play(reset)
    }

    fun isCrossContentReuseAllowed(): Boolean = starter.isCrossContentReuseAllowed()

    private fun playUrl(gen: Int, url: String, headers: HashMap<String, String>?) {
        starter.playUrl(gen, url, headers)
    }

    fun playUrl(url: String, headers: HashMap<String, String>?) {
        starter.playUrl(url, headers)
    }

    fun goPlayUrl(url: String, headers: HashMap<String, String>?) {
        st = st.copy(localProxySession = SourcePolicy.isLocalProxyUrl(url))
        SlowOpenSignal.reset()
        starter.goPlayUrl(url, headers)
    }

    private val preload: PlaybackPreload = PlaybackPreload(object : PlaybackPreload.Host {
        override fun view(): PlaybackViewBridge? = this@PlaybackController.view

        override fun sourceViewModel(): SourceViewModel? = fetch.sourceViewModel()

        override fun ensureFetch() {
            initFetch()
        }

        override fun onPreloadedResult(info: JSONObject?) {
            st = st.copy(usedPreloadedResult = true)
            fetch.deliver(info)
        }
    })

    fun initPreload() {
        preload.init()
    }

    fun onPlayerStateForPreload(playState: PlayState) {
        preload.onPlayerState(playState)
    }

    fun invalidatePreload() {
        preload.invalidate()
    }

    fun destroyPreload() {
        preload.destroy()
    }

    private val music: MusicSessionDelegate = MusicSessionDelegate(object : MusicSessionDelegate.Host {
        override fun view(): PlaybackViewBridge? = this@PlaybackController.view

        override fun attemptState(): PlaybackAttemptState = st

        override fun updateAttemptState(block: (PlaybackAttemptState) -> PlaybackAttemptState) {
            this@PlaybackController.updateAttemptState(block)
        }

        override fun timeouts(): PlaybackTimeouts = this@PlaybackController.timeouts

        override fun vod(): VodInfo? = this@PlaybackController.vod

        override fun currentSeries(flag: String?, index: Int): VodInfo.VodSeries? =
            this@PlaybackController.currentSeries(flag, index)

        override fun quality(): JSONObject? = qualityResult

        override fun isStartedPlayState(state: PlayState): Boolean = this@PlaybackController.isStartedPlayState(state)

        override fun retryAfterStartedError(): Boolean = this@PlaybackController.retryAfterStartedError()

        override fun initParse(flag: String?, useParse: Boolean, playUrl: String, url: String) {
            this@PlaybackController.initParse(flag, useParse, playUrl, url)
        }

        override fun playUrl(url: String, headers: HashMap<String, String>?) {
            this@PlaybackController.playUrl(url, headers)
        }
    })

    fun beginSwitchPlayback() {
        music.beginSwitchPlayback()
    }

    fun playArtwork(): String? = music.playArtwork()

    fun currentArtwork(): String? = music.currentArtwork()

    fun playDanmu(): String? = music.playDanmu()

    fun onDanmuChecked(danmu: String?) {
        music.setPlayDanmu(danmu)
    }

    fun cancelInFlight() {
        cancelPlayTimeout()
        cancelSwitchLinePlayTimeout()
        cancelResolvePlayUrlTimeout()
        fetch.cancelPlayRequest()
        stopParse()
    }

    fun stopPlaybackForPageExit() {
        st = st.clearSessionFlags()
        music.resetAudioSession()
        timeouts.cancelPendingCompletionDrop()
        cancelInFlight()
        ApiConfig.get().setCurrentPlaySourceKey("")
        music.stopMusicSession()
    }

    fun stopMusicSessionForFailedPlayback() {
        music.stopMusicSessionForFailedPlayback()
    }

    fun stopMusicSession() {
        music.stopMusicSession()
    }

    fun onHostDestroy() {
        st = st.clearSessionFlags()
        music.resetAudioSession()
        timeouts.cancelPendingCompletionDrop()
        cancelPlayTimeout()
        cancelResolvePlayUrlTimeout()
        stopParse()
        music.stopMusicSession()
        destroyPreload()
    }

    fun isConfirmedAudioOnly(): Boolean {
        return music.isConfirmedAudioOnly()
    }

    fun isAudioOnlyContent(): Boolean {
        return music.isAudioOnlyContent()
    }

    fun setMusicAudioOnly(enabled: Boolean) {
        music.setMusicAudioOnly(enabled)
    }

    fun handlePlayStateForMusicSession(playState: PlayState): Boolean {
        return music.handlePlayStateForMusicSession(playState)
    }

    fun ensureAudioOnlyRender() {
        music.ensureAudioOnlyRender()
    }

    fun updateMusicSession() {
        music.updateMusicSession()
    }

    fun selectQuality(position: Int): Boolean {
        clearCastAbort()
        return music.selectQuality(position)
    }

    companion object {

        @JvmStatic
        fun str(resId: Int, vararg args: Any?): String {
            val app = App.getInstance()
            return if (app == null) "" else LanguageManager.localized(app).getString(resId, *args)
        }

        @JvmStatic
        fun extractHeaders(playResult: JSONObject?): HashMap<String, String>? {
            return SourceHelper.extractPlayHeaders(playResult)
        }

        @JvmStatic
        @Throws(JSONException::class)
        fun putHeaders(target: JSONObject?, headers: HashMap<String, String>?) {
            if (target == null || headers == null) return
            for (key in headers.keys) {
                target.put(key, headers[key])
            }
        }

        @JvmStatic
        fun headerValue(headers: HashMap<String, String>?, name: String?): String? {
            if (headers == null || name == null) return null
            for (key in headers.keys) {
                if (name.equals(key, ignoreCase = true)) {
                    return headers[key]
                }
            }
            return null
        }

        @JvmStatic
        fun looksLikeAudioUrl(url: String?): Boolean {
            if (url == null || url.isEmpty()) return false
            var lower = url.lowercase(Locale.getDefault())
            val query = lower.indexOf('?')
            if (query >= 0) lower = lower.substring(0, query)
            val fragment = lower.indexOf('#')
            if (fragment >= 0) lower = lower.substring(0, fragment)
            return lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".aac")
                || lower.endsWith(".flac") || lower.endsWith(".wav") || lower.endsWith(".ogg")
                || lower.endsWith(".oga") || lower.endsWith(".opus") || lower.endsWith(".wma")
        }
    }
}
