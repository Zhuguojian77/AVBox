package com.zpro.avbox.ui.player

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import com.zpro.avbox.R
import com.zpro.avbox.bean.CastVideo
import com.zpro.avbox.data.EpisodeNameCleaner
import com.zpro.avbox.offline.OfflineNotice
import com.zpro.avbox.player.ExoPlayer
import com.zpro.avbox.player.PlayerKernelView
import com.zpro.avbox.player.PageHost
import com.zpro.avbox.player.PlaybackController
import com.zpro.avbox.player.PlaybackEngine
import com.zpro.avbox.player.PlaybackHostApi
import com.zpro.avbox.player.PlaybackPage
import com.zpro.avbox.player.PlaybackService
import com.zpro.avbox.player.PlaybackSession
import com.zpro.avbox.player.PlaybackStarter
import com.zpro.avbox.player.PlaybackViewBridge
import com.zpro.avbox.player.PreloadCoordinator
import com.zpro.avbox.player.VideoOrientation
import com.zpro.avbox.player.controller.VideoPlayerController
import com.zpro.avbox.player.core.DecodeDecision
import com.zpro.avbox.player.engine.MediaSources
import com.zpro.avbox.player.controller.PlayerControlApi
import com.zpro.avbox.player.danmu.DanmuLoadController
import com.zpro.avbox.player.state.CastSheetState
import com.zpro.avbox.player.state.EpisodeSheetState
import com.zpro.avbox.player.state.PlaybackPath
import com.zpro.avbox.player.state.PlayerUiState
import com.zpro.avbox.player.core.PlayState
import com.zpro.avbox.util.HistoryHelper
import com.zpro.avbox.util.AppLog
import me.jessyan.autosize.AutoSize
import me.jessyan.autosize.internal.CustomAdapt
import java.util.HashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val CAST_URL_WAIT_MS = 5_000L

class PlayContainer(activity: Activity) : FrameLayout(activity), CustomAdapt, PlaybackHostApi, PlaybackPage {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var castWaitJob: Job? = null

    private val trackSelector: TrackSelectorDelegate = TrackSelectorDelegate(object : TrackSelectorDelegate.Host {
        override fun player(): PlayerKernelView? = kernelView

        override fun context(): Context = hostContext

        override fun uiState(): PlayerUiState = playerController.getUiState()
    })

    lateinit var scheduler: PlaybackController
    private lateinit var surfaceSlot: FrameLayout
    internal var engine: PlaybackEngine? = null
    var pageHostRef: PageHost? = null
    var attachedActivity: Activity? = activity

    private val hostContext: Context = activity

    private val viewBridge: PlaybackViewBridge = PlayContainerViewBridge(this)

    private val controlListener: PlayContainerControlListener = PlayContainerControlListener(this)

    private val overlays: PlayContainerOverlays = PlayContainerOverlays(this)

    private val subtitles: PlayContainerSubtitles = PlayContainerSubtitles(this)

    var qualitySelectedListener: OnQualitySelectedListener? = null

    var videoSizeReadyListener: ((Boolean) -> Unit)? = null

    var touchBlocked = false

    private var ownedPlaybackKey: String? = null
    private var handedOver: Boolean = false
    private var hostSuspended: Boolean = false

    /**
     * 本次前台恢复是否应保持「暂停」。
     *
     * `hostResume()` 会立刻把控制器的 `lifecyclePaused` 清成 false，但随后的
     * `setData()` 接管分支还要靠它决定「要不要 start」——清早了就在那边读不到了，
     * 于是暂停返回的小窗又被拉起来播（2026-12-12）。用这个字段把意图带过去。
     */
    private var pausedIntentOnResume: Boolean = false

    /**
     * 本容器最近一次离开前台时，用户是否处于「暂停」意图。
     *
     * ⚠️ 必须是**本容器私有**：`playerController.lifecyclePaused` 是与播放页共享的，
     * 对方的 hostPause/hostResume 会覆盖它，导致「小窗里暂停 → 进全屏 → 返回」时
     * 读到播放页留下的值、小窗自动播起来（2026-12-12 反复复现的根因）。
     */
    private var pausedOnLeave: Boolean = false

    /**
     * 选集面板是否由**宿主页面自己**渲染。
     *
     * 详情页小窗形态需要磨砂底（面板叠在页面内容上，`SheetHostScaffold` 能采到像素），
     * 而 `PlayerOverlay` 里的那份是给「叠在视频上」用的不透明面板。
     * 两套同时存在会互相打架（取消后重弹、偶发打不开），所以二者只能留一个。
     */
    var hostRendersEpisodeSheet: Boolean = false

    var kernelView: PlayerKernelView? = null
    lateinit var playerController: PlayerControlApi
    internal var handler: Handler? = null
    var previewExiting: Boolean = false
    var danmuLoadController: DanmuLoadController? = null
    private val videoDuration: Long = -1

    init {
        val e = PlaybackService.engine(activity)
        engine = e
        scheduler = e.controller()
        AutoSize.autoConvertDensity(activity, getSizeInDp(), isBaseOnWidth())
        LayoutInflater.from(activity).inflate(R.layout.view_play_container, this, true)
        init()
        scheduler.attachViewBridge(viewBridge)
        engine?.attach(this)
    }

    override fun viewBridge(): PlaybackViewBridge {
        return viewBridge
    }

    override fun renderSlot(): ViewGroup {
        return surfaceSlot
    }

    override fun onServiceStopped() {
        kernelView = null
        engine = null
    }

    fun isAttached(): Boolean {
        val host = pageHostRef
        if (host != null) return host.isPageAlive()
        return attachedActivity?.isFinishing == false
    }

    fun setEpisodeSheetOpen(open: Boolean) {
        playerController.getUiState().episodeSheetOpen = open
    }

    /**
     * 面板底色：`opaque = true` 表示不透明（叠在视频上，采样层拿不到视频像素）；
     * `false` 表示用磨砂（叠在页面内容上，`SheetHostScaffold` 能采到像素）。
     *
     * 详情页小窗形态（`previewMode`）叠的是海报/页面内容 → 磨砂；
     * 全屏播放页与统一播放页叠的是视频 → 不透明。
     */
    private fun episodeSheetOpaque(): Boolean = !(playerController?.getUiState()?.previewMode ?: false)

    fun showEpisodeSheetFromHost() {
        val host = pageHostRef ?: return
        val sheet = host.episodeSheetState() ?: return
        scheduler.updateEpisodePlaylist(sheet.playlist)
        playerController.getUiState().openEpisodeSheet(withOpacity(sheet))
    }

    private fun withOpacity(sheet: EpisodeSheetState): EpisodeSheetState = EpisodeSheetState(
        playlist = sheet.playlist,
        title = sheet.title,
        canSwitchToCache = sheet.canSwitchToCache,
        qualityOptions = sheet.qualityOptions,
        qualitySelected = sheet.qualitySelected,
        onSelectQuality = sheet.onSelectQuality,
        onSelectCacheMode = sheet.onSelectCacheMode,
        loading = sheet.loading,
        loadFailed = sheet.loadFailed,
        onRetryLoad = sheet.onRetryLoad,
        opaque = episodeSheetOpaque(),
        onSelect = sheet.onSelect,
    )

    fun dismissEpisodeSheet() {
        // ⚠️ **不要**在这里把 playlist 清空：连播顺序（下一集/自动连播）依赖它。
        // 面板只是「视图」，关掉视图不该丢掉播放顺序 —— 否则用户开了倒序、
        // 关一次选集面板，连播就悄悄退回源站正序。
        playerController.getUiState().dismissEpisodeSheet()
    }

    /** 选集视图切换（全部 ↔ 缓存）后刷新面板数据。 */
    fun refreshEpisodeSheet() {
        val host = pageHostRef ?: return
        val sheet = host.episodeSheetState() ?: return
        // ⚠️ 面板没开着也要注入 playlist：连播顺序是「播放状态」，不是「面板状态」。
        // 以前这里先判断面板打开与否，关着就直接 return，于是倒序/缓存顺序只在
        // 用户打开过一次选集面板后才生效。
        scheduler.updateEpisodePlaylist(sheet.playlist)
        val ui = playerController.getUiState()
        val showing = ui.episodeSheet ?: return
        // ⚠️ 内容没变就不要再推一次：一次「缓存 → 全部」在 VM 侧会连着重建好几轮
        // （切视图 + 取全量 + 兜底重建），每次推都会让整个选集栅格重新组合一遍可见芯片，
        // 几百集时叠起来就是切换那一下的卡顿。回调都是 VM/Activity 绑定的稳定闭包，
        // 数据相同就继续用面板里那份即可。
        if (sameSheetContent(showing, sheet)) return
        ui.openEpisodeSheet(withOpacity(sheet))
    }

    /** 面板「显示内容」是否一致（回调不参与比较，见 [refreshEpisodeSheet]）。 */
    private fun sameSheetContent(current: EpisodeSheetState, next: EpisodeSheetState): Boolean =
        current.playlist == next.playlist &&
            current.title == next.title &&
            current.canSwitchToCache == next.canSwitchToCache &&
            current.qualityOptions == next.qualityOptions &&
            current.qualitySelected == next.qualitySelected &&
            current.loading == next.loading &&
            current.loadFailed == next.loadFailed &&
            current.opaque == next.opaque

    /** 点播放区：只切播放器控件（标题/时间/进度条）显隐。 */
    fun toggleControls() {
        val view = playerController as? VideoPlayerController ?: return
        val ui = view.state
        if (ui.controlsVisible) view.actions.hideBottom() else view.actions.applyShowBottom()
    }

    internal fun uiState(): PlayerUiState = playerController.getUiState()

    fun interface OnQualitySelectedListener {
        fun onQualitySelected(position: Int)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        touchBlocked || super.onInterceptTouchEvent(ev)

    private fun notifyVideoSizeReady(portraitVideo: Boolean) {
        val deliver = Runnable {
            val listener = videoSizeReadyListener
            videoSizeReadyListener = null
            listener?.invoke(portraitVideo)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) deliver.run() else post(deliver)
    }

    override fun hostResume() {
        previewExiting = false
        // 判据只用**本容器**的 `pausedOnLeave`（见字段注释：共享字段会被播放页覆盖）。
        val resumeWanted = !pausedOnLeave
        pausedIntentOnResume = pausedOnLeave
        if (playerController != null) playerController.setLifecyclePaused(false)
        AppLog.i(
            "echo-p2 hostResume claimed=" + hasClaimedPlayback()
                + " owns=" + ownsEngineContent()
                + " playing=" + (kernelView?.isPlaying ?: false)
                + " lifecyclePaused=" + resumeWanted
                + " suspended=" + hostSuspended
                + " handedOver=" + handedOver,
        )
        val resumedFromBackground = hostSuspended && !handedOver
        hostSuspended = false
        // ⚠️ 已经交接给别的页面（统一播放页 / 音乐页）时**绝不能**在这里把引擎抢回来：
        // 上游 Activity 恢复前台时会先 onResume，`reattachIfOwnedByOther` 会把播放页的
        // 内核抢走 —— 表现为「进了播放页，详情页背后还挂着一个黑着的小窗」，
        // 而且播放页的画面被抢走。只有当本页自己还拥有内容时才需要重新挂载。
        if (!handedOver) reattachIfOwnedByOther()
        if (resumedFromBackground) rebuildRenderViewAfterBackground()
        engine?.consumeServiceLostKeep(ownsEngineContent())
        val view = kernelView
        if (view != null && resumeWanted) {
            if (ownsEngineContent() && !handedOver) {
                view.resume()
            }
        }
        // 暂停着返回的「停住 + 刷帧」交给 `setData` 的接管分支做：
        // 这里执行太早，随后的渲染面重建（`rebuildRenderViewAfterBackground`）会把帧冲掉，
        // 且此时内核可能已被 `attach()` 重新拉起（2026-12-12 日志实测）。
    }

    private fun rebuildRenderViewAfterBackground() {
        val view = kernelView ?: return
        if (view.mediaPlayer == null) return
        if (engine?.attachedPage() !== this) return
        if (TextUtils.isEmpty(scheduler.startedPlaybackKey())) return
        val cfg = scheduler.playerCfg() ?: return
        if (cfg.optInt("pr", 1) != 1) return
        view.rebuildRenderView(1)
        AppLog.i("echo-p2 rebuild render view after background")
    }

    private fun reattachIfOwnedByOther() {
        handedOver = false
        if (surfaceSlot == null) return
        val e = engine ?: return
        if (e.attachedPage() === this) return
        if (e.isReleased()) return
        if (e.isLiveMode()) e.exitLive()
        e.attach(this)
        val view = kernelView
        if (!ownsEngineContent() && view != null) {
            view.saveCurrentProgress()
        }
        if (view != null && playerController != null) {
            playerController.setKernelProvider(view)
            val state = view.playState
            if (view.mediaPlayer != null
                && state != PlayState.IDLE && state != PlayState.ERROR
                && ownsEngineContent()
            ) {
                rebindPlaybackOverlay()
            }
        }
        if (ownsEngineContent()) {
            syncSessionVod()
        }
        AppLog.i("echo-p4 re-attach after live/other page")
    }

    override fun hostPause() {
        hostSuspended = true
        val view = kernelView
        // ⚠️ 这里**不再**采样 `pausedOnLeave`：离开时内核状态会被播放页改写
        // （播放中返回 → hostPause 时已停；暂停返回 → 也曾被 attach 拉起），两边都不可靠。
        // 用户意图改为由播放器暂停按钮写 `PlayerUiState.userPaused`，
        // 再由 [reclaimHandover] 读取（2026-12-12）。
        val wasPlaying = view?.isPlaying == true
        AppLog.i(
            "echo-p2 hostPause playing=" + wasPlaying
                + " exiting=" + previewExiting
                + " handedOver=" + handedOver
                + " pausedOnLeave=" + pausedOnLeave,
        )
        if (playerController != null) playerController.setLifecyclePaused(wasPlaying)
        if (view != null && !scheduler.isConfirmedAudioOnly()) {
            // 交接给播放页途中（handedOver）不要 pause：播放页接管同一内核后会自行起播。
            if (!handedOver) view.pause()
        }
    }

    fun ensurePlaybackActive() {
        clearCastAbort()
        val view = kernelView ?: return
        if (view.isPlaying) return
        when (view.playState) {
            PlayState.IDLE, PlayState.COMPLETED, PlayState.ERROR -> play(true)
            PlayState.PREPARING, PlayState.START_ABORT -> Unit
            else -> view.resume()
        }
    }

    fun handOverToNextPage() {
        val e = engine ?: return
        handedOver = true
        // 交接后本页不再是播放宿主：「正在播放缓存」这类瞬态提示留在这里就再也收不掉了
        //（内核交接会把控制器的 ComposeView 摘出 View 树，计时协程随组合一起销毁）。
        if (::playerController.isInitialized) playerController.getUiState().hidePathHint()
        e.detachForHandover(this)
    }

    /**
     * 内核是否已经交接给别的页面（统一播放页 / 音乐页）。
     *
     * 交接后本页**不再是**播放的宿主：不能再把小屏渲染出来，也不能在 onResume 时
     * 把引擎抢回来（`reattachIfOwnedByOther`）。
     */
    fun isHandedOver(): Boolean = handedOver

    /**
     * 别的页面播放结束、把内核交还回来时调用。
     *
     * 这里顺带记下**用户此刻的播放意图**（内核正被播放页持有，`isPlaying` 才是准的）：
     * 用户在播放页按了暂停 ⇒ `isPlaying=false` ⇒ 返回小窗后保持暂停、只刷一帧；
     * 否则继续播。早先这个判据放在 `hostResume` 里读共享的 `lifecyclePaused`，
     * 会被播放页自己的 hostPause 覆盖，导致「暂停着返回」小窗还在播（2026-12-12 反复出现）。
     */
    fun reclaimHandover() {
        handedOver = false
        // 从**内核视图**读用户意图（播放/暂停按钮在 `BasePlayerView.togglePlay` 里维护它）：
        // 内核是详情页与播放页共享的唯一实例；`PlayerUiState` 每个容器各有一份，
        // 在播放页写、在详情页读必然读不到（2026-12-12 反复改不动的真正原因）。
        val userPaused = kernelView?.userPaused == true
        pausedOnLeave = userPaused
        AppLog.i("echo-p2 reclaimHandover userPaused=" + userPaused + " pausedOnLeave=" + pausedOnLeave)
    }

    override fun hostDestroy() {
        AppLog.i("echo-music destroy: hostDestroy enter")
        endCastPrepare()
        qualitySelectedListener = null
        videoSizeReadyListener = null
        if (!handedOver) engine?.detach(this)
        overlays.cancelPreloadToast()
        danmuLoadController?.destroy()
        danmuLoadController = null
        kernelView = null
        if (playerController != null) {
            playerController.getUiState().clearOverlays()
            playerController.stopOther()
        }
        attachedActivity = null
        AppLog.i("echo-music destroy: hostDestroy done")
    }

    override fun getSizeInDp(): Float {
        return if (attachedActivity is CustomAdapt) (attachedActivity as CustomAdapt).getSizeInDp() else 0f
    }

    override fun isBaseOnWidth(): Boolean {
        return attachedActivity !is CustomAdapt || (attachedActivity as CustomAdapt).isBaseOnWidth()
    }

    private fun init() {
        initView()
        overlays.initDanmuView()
    }

    fun applyDanmuSettings(reload: Boolean) = overlays.applyDanmuSettings(reload)

    fun checkDanmu(danmu: String?, callback: DanmuLoadController.LoadCallback?) =
        overlays.checkDanmu(danmu, callback)

    fun startDanmuIfReady() = overlays.startDanmuIfReady()

    fun resetDanmuState() = overlays.resetDanmuState()

    fun reloadDanmuForPlayback() = overlays.reloadDanmuForPlayback()

    private fun initView() {
        handler = Handler { msg ->
            when (msg.what) {
                MSG_PARSE_TIMEOUT -> {
                    scheduler.stopParse()
                    overlays.errorWithRetry(hostContext.getString(R.string.player_error_sniff), false)
                }
            }
            false
        }
        surfaceSlot = findViewById(R.id.surfaceSlot)
        val activity = attachedActivity ?: return
        val controller = VideoPlayerController(activity)
        controller.setPlayerContent { PlayerSurfaceHost(controller) }
        playerController = controller
        controller.onVideoSizeReady = { width, height ->
            if (VideoOrientation.isUsableSize(width, height)) {
                notifyVideoSizeReady(VideoOrientation.isPortrait(width, height))
            }
        }

        playerController.getLyricView().setTextSize(if (playerController.getUiState().previewMode) 16f else 24f)
        playerController.setCanChangePosition(true)
        playerController.setEnableInNormal(true)
        playerController.setGestureEnabled(true)
        kernelView = engine?.player()
        engine?.let { (playerController as? VideoPlayerController)?.bindVideoCodecFlow(it.videoCodec) }
        playerController.setListener(controlListener)
        if (kernelView != null) playerController.setKernelProvider(kernelView)
        // 集名净化钩子不在这里装：此刻 `scheduler`（lateinit）可能还没注入，
        // 放在 `setData()` 里更稳妥，而且那时才真正开始有标题要发布。
    }

    override fun showCast() {
        showCastDialog()
    }

    fun showCastDialog() {
        if (MediaSources.isoHeaders(scheduler.webHeaderMap())) {
            AppLog.i("echo-iso-cast-blocked")
            Toast.makeText(hostContext, hostContext.getString(R.string.player_iso_cast_unsupported), Toast.LENGTH_SHORT).show()
            return
        }
        val webUrl = scheduler.webPlayUrl()
        if (TextUtils.isEmpty(webUrl)) {
            Toast.makeText(hostContext, hostContext.getString(R.string.toast_no_cast_url), Toast.LENGTH_SHORT).show()
            return
        }
        if (!isAttached()) return
        val castUrl = scheduler.getCastUrl(webUrl)
        if (castUrl.isNullOrEmpty()) {
            Toast.makeText(hostContext, hostContext.getString(R.string.toast_no_cast_url), Toast.LENGTH_SHORT).show()
            return
        }
        val headers: HashMap<String, String>? = scheduler.webHeaderMap()?.let { HashMap(it) }
        val title = castTitle()
        scope.launch {
            val video = CastVideo(castUrl, title, headers, castPosition())
            val uiState = playerController.getUiState()
            uiState.openCastSheet(CastSheetState(video) {
                kernelView?.pause()
            })
        }
    }

    fun openDanmuSearchSheet() = overlays.openDanmuSearchSheet()

    fun beginCastPrepare() {
        scheduler.beginCastPrepare()
    }

    fun beginCastWait() {
        cancelCastWait()
        // 从点了投屏到拿到地址要解析（最长 CAST_URL_WAIT_MS），这段空窗期先给个 loading
        setCastPreparing(true)
        castWaitJob = scope.launch {
            val url = withTimeoutOrNull(CAST_URL_WAIT_MS) {
                scheduler.webPlayUrlFlow.first { !it.isNullOrEmpty() }
            }
            endCastPrepare()
            setCastPreparing(false)
            if (url.isNullOrEmpty()) {
                // 超时没拿到地址：别静默什么都不发生，明确告诉用户
                Toast.makeText(hostContext, hostContext.getString(R.string.toast_no_cast_url), Toast.LENGTH_SHORT).show()
                return@launch
            }
            showCast()
        }
    }

    fun setCastPreparing(value: Boolean) {
        overlays.setCastPreparing(value)
    }

    fun cancelCastWait() {
        castWaitJob?.cancel()
        castWaitJob = null
        setCastPreparing(false)
    }

    fun clearCastAbort() {
        scheduler.clearCastAbort()
    }

    fun endCastPrepare() {
        if (!scheduler.isCastPrepareOnly()) return
        scheduler.closeCastPrepare()
        scheduler.stopParse()
        scheduler.cancelPlayTimeout()
        AppLog.i("echo-cast prepare end")
    }

    internal fun syncSessionVod() {
        if (playerController == null || scheduler == null) return
        playerController.getUiState().updateSessionVod(scheduler.vod())
    }

    private fun castTitle(): String {
        val vod = scheduler.vod() ?: return "TVBox"
        val series = vod.seriesMap?.get(vod.playFlag)?.getOrNull(vod.playIndex)
        if (series != null) return vod.name + " " + series.name
        val name = vod.name
        return if (name.isNullOrEmpty()) "TVBox" else name
    }

    private suspend fun castPosition(): Long {
        val live = try {
            kernelView?.currentPosition ?: 0L
        } catch (e: Exception) {
            0L
        }
        if (live > 0) return live
        return try {
            scheduler.getSavedProgress(scheduler.progressKey())
        } catch (e: Exception) {
            0L
        }
    }

    fun setSubtitle(path: String?) = subtitles.setSubtitle(path)

    fun selectMySubtitle() = subtitles.selectMySubtitle()

    fun setSubtitleViewTextStyle(style: Int) = subtitles.setSubtitleViewTextStyle(style)

    fun selectMyInternalSubtitle() = subtitles.selectMyInternalSubtitle()

    override fun onLocalSubtitlePicked(uri: Uri) = subtitles.onLocalSubtitlePicked(uri)

    fun selectMyAudioTrack() {
        trackSelector.selectAudioTrack()
    }

    fun selectMyVideoTrack() {
        trackSelector.selectVideoTrack()
    }

    fun setTip(msg: String, loading: Boolean, err: Boolean) = overlays.setTip(msg, loading, err)

    fun hideTip() = overlays.hideTip()

    /** 「正在播放缓存 / 在线播放」的轻提示（顶部药丸，不遮画面）。 */
    fun showPathHint(path: PlaybackPath) {
        if (playerController != null) playerController.getUiState().showPathHint(path)
    }

    fun hideTipOnUiThread() = overlays.hideTipOnUiThread()

    fun showPreloadReady() = overlays.showPreloadReady()

    fun hidePreloadReady() = overlays.hidePreloadReady()

    fun errorWithRetry(err: String, finish: Boolean, playbackError: Boolean = false) =
        overlays.errorWithRetry(err, finish, playbackError)

    fun initSubtitleView() = subtitles.initSubtitleView()

    fun closeSubtitles() = subtitles.closeSubtitles()

    fun trackMemoryKey(): String = subtitles.trackMemoryKey()

    private fun rebindPlaybackOverlay() {
        subtitles.initSubtitleView()
        overlays.checkDanmu(scheduler.playDanmu())
    }

    fun clearLyricView() = subtitles.clearLyricView()

    fun releasePlayerKernel() {
        val e = engine
        val view = kernelView
        if (e != null) {
            e.releasePlayer()
        } else if (view != null) {
            view.release()
        }
    }

    fun reviveEngineIfReleased(): Boolean {
        if (engine?.isReleased() == false) return false
        val activity = attachedActivity
        if (activity == null || surfaceSlot == null) return false
        if (scheduler != null) scheduler.stopPlaybackForPageExit()
        val revived = PlaybackService.engine(activity)
        engine = revived
        (playerController as? VideoPlayerController)?.bindVideoCodecFlow(revived.videoCodec)
        scheduler = revived.controller()
        kernelView = revived.player()
        revived.attach(this)
        handedOver = false
        if (kernelView != null) {
            playerController.setKernelProvider(kernelView)
            danmuLoadController?.setVideoView(kernelView)
        }
        AppLog.i("echo-p2 revive engine after release")
        return true
    }

    override fun play(reset: Boolean) {
        reviveEngineIfReleased()
        scheduler.play(reset)
    }

    override fun selectQuality(position: Int): Boolean {
        val accepted = scheduler != null && scheduler.selectQuality(position)
        if (accepted) qualitySelectedListener?.onQualitySelected(position)
        return accepted
    }

    override fun setData(session: PlaybackSession) {
        val current = engine
        if (current == null || current.isReleased()) {
            if (!reviveEngineIfReleased()) {
                AppLog.i("echo-p5 setData skipped: engine released")
                return
            }
        }
        val engineRef = engine ?: return
        AppLog.i(
            "echo-p2 setData: key=" + session.playbackKey()
                + " sameOwned=" + (!scheduler.isCastPrepareOnly() && isSamePlaybackOwned(session))
                + " mediaPlayer=" + (kernelView?.mediaPlayer != null)
                + " state=" + kernelView?.playState,
        )
        if (!scheduler.isCastPrepareOnly() && isSamePlaybackOwned(session)) {
            AppLog.i("echo-p3 take over same playback: " + session.playbackKey())
            engineRef.setData(session)
            syncSessionVod()
            playerController.setPlayerConfig(requireNotNull(scheduler.playerCfg()) { "player cfg missing on takeover" })
            scheduler.onSessionTakenOver(session.userPickedLine())
            // 先装钩子再发布：否则这一帧发的仍是站点原名。
            installTitleTransform()
            scheduler.publishTitle()
            scheduler.clearTriedLines()
            rebindPlaybackOverlay()
            ownedPlaybackKey = session.playbackKey()
            if (playerController != null) playerController.adoptCurrentContent()
            if (alignInstanceConfigOnTakeover()) return
            val view = kernelView
            // ⚠️ 不要无条件 `start()`：从播放页「暂停着」返回小窗时走的正是这条接管分支，
            // 无条件拉起会让暂停态被覆盖，同时把刚刷出来的静帧冲掉（画面变黑）。
            //
            // ⚠️ 判据必须**只看 `pausedIntent`**，不能再看 `view.isPlaying`：
            // 回小窗时内核先被 `engine.attach()` 重新挂上，那一步已经把播放拉起来了
            // （日志实测 `setData ... state=PLAYING`），此时 `!view.isPlaying` 不成立，
            // 于是「暂停着返回」的意图完全失效、小窗继续播（2026-12-12 用户两次反馈）。
            val pausedIntent = pausedIntentOnResume
            if (view != null && pausedIntent) {
                // 用户离开时是暂停态：停住并刷出当前帧（新渲染面在暂停态不会自己出帧）。
                view.pause()
                val position = view.currentPosition
                if (position > 0) view.seekTo(position)
                // 引擎只在 PLAYING 时才解除黑幕；暂停返回时要主动清掉，否则一帧都看不到。
                view.showVideoFrame()
                AppLog.i("echo-p3 keep paused on return pos=$position")
            } else if (view != null && !view.isPlaying) {
                view.start()
            }
            return
        }
        val sameVodSwitch = !scheduler.isCastPrepareOnly() && isSameVodEpisodeSwitch(session)
        kernelView?.forgetVideoSize()
        // 起播前装好净化钩子：标题由 `publishTitle()` 在起播时自动发布，
        // 晚了第一帧显示的就是站点原名（默认开关是开着的）。
        installTitleTransform()
        engineRef.setData(session)
        syncSessionVod()
        playerController.setPlayerConfig(requireNotNull(scheduler.playerCfg()) { "player cfg missing on setData" })
        scheduler.clearTriedLines()
        ownedPlaybackKey = if (scheduler.isCastPrepareOnly()) null else session.playbackKey()
        scheduler.onNewPlayArmed(session.userPickedLine(), sameVodSwitch)
        playViaScheduler(false)
    }

    private fun isSameVodEpisodeSwitch(session: PlaybackSession): Boolean {
        val view = kernelView
        if (scheduler == null || view == null || view.mediaPlayer == null) return false
        val started = scheduler.startedPlaybackKey() ?: return false
        return started.startsWith(session.vodKey())
    }

    fun playViaScheduler(reset: Boolean) {
        reviveEngineIfReleased()
        scheduler.play(reset)
    }

    fun replayCurrentAddress() {
        clearCastAbort()
        overlays.reloadDanmuForPlayback()
        val url = scheduler.webPlayUrl()
        if (url != null && !url.isEmpty()) {
            scheduler.stopParse()
            scheduler.initParseLoadFound()
            kernelView?.saveCurrentProgress()
            if (!scheduler.isCrossContentReuseAllowed()) releasePlayerKernel()
            scheduler.goPlayUrl(url, scheduler.webHeaderMap())
        } else {
            playViaScheduler(false)
        }
    }

    private fun alignInstanceConfigOnTakeover(): Boolean {
        val view = kernelView
        if (view == null || scheduler == null) return false
        val cfg = scheduler.playerCfg() ?: return false
        view.setScreenScaleType(cfg.optInt("sc", 0))
        if (cfg.optInt("pl", 2) >= 10) return false
        // 基准必须用「配置里期望的渲染类型」，不能用渲染视图工厂：音乐页的
        // switchRenderToTexture 会把工厂改成 Texture，退出音乐页时工厂与配置不一致，
        // 会据此误判成渲染类型变更而白白重建内核。
        val renderChanged = !scheduler.isConfirmedAudioOnly()
            && view.isSurfaceRenderMismatch(cfg.optInt("pr", 1))
        val decodeChanged = !DecodeDecision.isExoDecodeApplied(cfg)
        if (!renderChanged && !decodeChanged) return false
        AppLog.i(
            if (renderChanged) "echo-render-changed: rebuild kernel on takeover"
            else "echo-exo-decode-changed: rebuild kernel on takeover",
        )
        scheduler.beginNewPlay()
        controlListener.replay(false)
        return true
    }

    fun hasClaimedPlayback(): Boolean {
        return !TextUtils.isEmpty(ownedPlaybackKey)
    }

    /**
     * 离开本页时是否应当续播。
     *
     * [isPlaybackActive] 把 `PREPARED`（= 暂停中）也算「活动」，所以「在播放页暂停后返回」
     * 也会被判成可续播、小窗自动播起来（2026-12-12 用户反馈的逻辑错误）。
     * 判据改为本容器私有的 [pausedOnLeave]（见字段注释：共享的 `lifecyclePaused`
     * 会被播放页覆盖，不可用）。
     */
    fun shouldResumeOnReturn(): Boolean = !pausedOnLeave

    fun ownsEngineContent(): Boolean {
        if (!hasClaimedPlayback()) return false
        return TextUtils.equals(ownedPlaybackKey, scheduler?.startedPlaybackKey())
    }

    fun isPlaybackActive(): Boolean {
        val view = kernelView ?: return false
        return when (view.playState) {
            PlayState.PREPARING,
            PlayState.PREPARED,            PlayState.PLAYING,
            PlayState.BUFFERING,
            PlayState.BUFFERED -> true

            else -> false
        }
    }

    private fun isSamePlaybackOwned(session: PlaybackSession): Boolean {
        val view = kernelView
        if (HistoryHelper.isIncognito() && (view == null || !view.isPlaying)) return false
        if (!TextUtils.equals(scheduler.startedPlaybackKey(), session.playbackKey())) return false
        val e = engine ?: return false
        if (e.isLiveMode()) return false
        if (view == null || view.mediaPlayer == null) return false
        val state = view.playState
        return state != PlayState.ERROR && state != PlayState.IDLE
    }

    override fun onBackPressed(): Boolean {
        return playerController.onBackPressed()
    }

    fun isPortraitVideo(): Boolean {
        return kernelView?.isPortraitVideo() == true
    }

    fun hasVideoSize(): Boolean {
        val size = kernelView?.videoSize ?: return false
        return size.size >= 2 && size[0] > 0 && size[1] > 0
    }

    override fun setExitingPreview(exitingPreview: Boolean) {
        previewExiting = exitingPreview
    }

    override fun resumeFromMediaSession() {
        val view = kernelView ?: return
        view.start()
        scheduler.updateMusicSession()
    }

    override fun pauseFromMediaSession() {
        val view = kernelView ?: return
        view.pause()
        scheduler.updateMusicSession()
    }

    override fun stopFromMediaSession() {
        kernelView?.pause()
        scheduler.stopMusicSession()
    }

    override fun seekFromMediaSession(position: Long) {
        val view = kernelView ?: return
        view.seekTo(position)
        scheduler.updateMusicSession()
    }

    override fun playNext(isProgress: Boolean) {
        reviveEngineIfReleased()
        scheduler.playAdjacentEpisode(true)
    }

    override fun playPrevious() {
        reviveEngineIfReleased()
        scheduler.playAdjacentEpisode(false)
    }

    override fun setPlayTitle(show: Boolean) {
        if (!show) {
            playerController.setTitle("")
            return
        }
        // 标题由控制器统一发布（会自动带上 `titleTransform` 的净化结果），
        // 这里不再自己拼字符串，避免两处口径不一致。
        scheduler.publishTitle()
    }

    /**
     * 给播放控制器注入「集名净化」钩子。
     *
     * `player` 包不能依赖 `data.EpisodeNameCleaner`，所以转换在 ui 层做、以函数注入。
     * 起播时（以及净化开关切换后）都要重新装一次，钩子内部始终读**当前**开关状态。
     */
    fun installTitleTransform() {
        scheduler.setTitleTransform { seriesName, episodeNames, index ->
            episodeTitle(seriesName, episodeNames, index)
        }
    }

    /** 按净化开关处理集名；关闭或无剧集名时返回原值。 */
    private fun episodeTitle(
        seriesName: String?,
        episodeNames: List<String?>?,
        index: Int,
    ): String? {
        if (seriesName.isNullOrEmpty()) return seriesName
        if (!OfflineNotice.cleanEpisodeName()) return seriesName
        return EpisodeNameCleaner.clean(seriesName, episodeNames, index)
    }

    /** 净化开关变化后立即重刷标题（详情页/播放页共用）。 */
    fun refreshPlayTitle() {
        // ⚠️ 不要加「标题为空就跳过」的守卫：小窗首次起播前标题本来就是空的，
        // 跳过会让它永远停在原名/空串上（真机表现：默认开启净化时仍显示原名，
        // 点两下开关才刷新）。
        if (playerController == null) return
        installTitleTransform()
        scheduler.publishTitle()
    }

    fun buildPreloadSnapshot(): PreloadCoordinator.Snapshot? {
        try {
            val vod = scheduler.vod()
            val seriesMap = vod?.seriesMap
            if (vod == null || seriesMap == null) return null
            val episodes = seriesMap[vod.playFlag]
            if (episodes == null || vod.playIndex < 0 || vod.playIndex + 1 >= episodes.size) return null
            val next = episodes[vod.playIndex + 1]
            if (next == null || TextUtils.isEmpty(next.url)) return null
            // ⚠️ 预载键必须与切集后 `PlaybackStarter` 设的进度键**逐字一致**：
            // 消费点用的是 `host.progressKey()`，而它已改成「不含 playIndex」的口径
            // （见 `PlaybackStarter.episodeProgressKey`）。这里早先还自己拼了一遍
            // `... + nextIndex + name`，于是预载写进 A 键、切集查 B 键，永远不命中
            // —— 真机表现就是「开了下一集预载，看完切集照样转圈加载」。
            val nextKey = PlaybackStarter.episodeProgressKey(vod.sourceKey, vod.id, vod.playFlag, next.name)
            val nextSubtKey = nextKey + "-subt"
            val cfg = scheduler.playerCfg()
            val startSkipMs = if (cfg == null) 0L else cfg.optInt("st", 0) * 1000L
            val mediaPlayer = kernelView?.mediaPlayer
            val exoKernel = mediaPlayer is ExoPlayer
            // 当前这集是否走进程内代理：是的话预载解析会把代理游标挪走，正在播的流会串内容。
            // 判据直接取起播时按解析结果写下的标记，跟重试/超时那侧同一个口径。
            val currentLocalProxy = scheduler.attemptState().localProxySession
            return PreloadCoordinator.Snapshot(
                hostContext,
                scheduler.sourceKey(),
                vod.playFlag,
                scheduler.progressKey(),
                nextKey,
                next.url,
                nextSubtKey,
                startSkipMs,
                exoKernel,
                currentLocalProxy,
            )
        } catch (th: Throwable) {
            AppLog.i("echo-preload-skip: snapshot error " + th)
            return null
        }
    }

    override fun setPreviewMode(previewMode: Boolean) {
        if (playerController != null) {
            playerController.setPreviewMode(previewMode)
            playerController.getLyricView().setTextSize(if (previewMode) 16f else 24f)
            subtitles.applySubtitleTextSize()
        }
    }

    override fun toggleControllerControls() {
        if (playerController != null) {
            playerController.toggleControlBar()
        }
    }

    override fun stopForSourceSwitch(tip: String) {
        endCastPrepare()
        val view = kernelView ?: return
        val position = view.currentPosition
        scheduler.beginSourceSwitch(position)
        view.pause()
        if (scheduler.isCrossContentReuseAllowed()) {
            view.saveCurrentProgress()
            AppLog.i("echo-switchSource keep player kernel for reuse")
        } else {
            releasePlayerKernel()
        }
        if (playerController != null) playerController.stopOther()
        overlays.resetDanmuState()
        AppLog.i("echo-switchSource stop at " + position + "ms, key=" + scheduler.progressKey())
        if (!TextUtils.isEmpty(tip)) setTip(tip, true, false)
    }

    override fun clearSourceSwitchTip() {
        if (!scheduler.isSwitchStopPending()) return
        hideTipOnUiThread()
    }

    fun stopForContentSwitch() {
        endCastPrepare()
        val view = kernelView ?: return
        if (!ownsEngineContent()) return
        scheduler.cancelInFlight()
        view.pause()
        view.saveCurrentProgress()
        view.stopPlaybackKeepPlayer()
    }

    fun stopForExitFullscreen() {
        val view = kernelView ?: return
        if (!hasClaimedPlayback()) return
        scheduler.cancelInFlight()
        if (playerController != null) playerController.setExitPaused(true)
        view.pause()
        view.saveCurrentProgress()
        view.stopPlaybackKeepPlayer()
        scheduler.stopMusicSession()
        ownedPlaybackKey = null
    }

    inner class MyWebView(context: Context) : WebView(context) {

        override fun setOverScrollMode(mode: Int) {
            super.setOverScrollMode(mode)
            if (hostContext is Activity) {
                AutoSize.autoConvertDensityOfCustomAdapt(hostContext as Activity, this@PlayContainer)
            }
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            return false
        }
    }

    companion object {

        private const val MSG_PARSE_TIMEOUT = 100
    }
}
