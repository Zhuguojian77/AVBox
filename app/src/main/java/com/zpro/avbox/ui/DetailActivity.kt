package com.zpro.avbox.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Looper
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.setContent
import com.zpro.avbox.ui.theme.enableTransparentEdgeToEdge
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.zpro.avbox.R
import com.zpro.avbox.ui.base.BaseActivity
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.ui.components.SheetHostScaffold
import com.zpro.avbox.player.PageHost
import com.zpro.avbox.player.PlaybackController
import com.zpro.avbox.player.PlaybackService
import com.zpro.avbox.player.engine.MediaSources
import com.zpro.avbox.player.core.PlayState
import com.zpro.avbox.player.state.EpisodeSheetState
import com.zpro.avbox.ui.player.PlayContainer
import com.zpro.avbox.ui.settings.UiSettingsState
import com.zpro.avbox.ui.theme.AVBoxTheme
import com.zpro.avbox.ui.theme.AppThemeState
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.PermissionHelper
import com.zpro.avbox.util.SpiderStorageNotice
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch

private const val SYSBAR_APPEARANCE_REASSERT_DELAY_MS = 400L

class DetailActivity : BaseActivity(), PageHost {

    private val vm: DetailViewModel by lazy {
        ViewModelProvider(this)[DetailViewModel::class.java]
    }

    var playContainer: PlayContainer? by mutableStateOf<PlayContainer?>(null)
        private set
    private var appliedFullscreen = false
    private var pendingEpisodeSync = false
    private var videoSizeWatchArmed = false

    /** 本页已声明过路径提示的内容键（`sourceKey|vodId|flag`）：换片 / 换线路时重置一次。 */
    private var pathPromptContentKey: String? = null

    private val localSubtitlePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) playContainer?.onLocalSubtitlePicked(uri)
    }

    override fun launchLocalSubtitlePicker() {
        try {
            SpiderStorageNotice.suppress()
            localSubtitlePicker.launch(arrayOf("*/*"))
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.toast_file_picker_unavailable), Toast.LENGTH_SHORT).show()
        }
    }

    override fun shouldRefreshAutoSize(): Boolean = true

    override fun hideSysBar() {
        if (vm.fullScreen.value) super.hideSysBar()
    }

    override fun keepStatusBarHidden(): Boolean = vm.fullScreen.value

    private var statusBarIconsLight = false

    fun setStatusBarIconsLight(light: Boolean) {
        if (statusBarIconsLight == light) return
        statusBarIconsLight = light
        applyStatusBarAppearance()
    }

    private fun applyStatusBarAppearance() {
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = statusBarIconsLight
            isAppearanceLightNavigationBars = !AppThemeState.isDark(systemDark)
        }
    }

    override fun init() {
        enableTransparentEdgeToEdge()
        applyStatusBarAppearance()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val container = playContainer
                if (vm.enteringFullscreen.value) {
                    vm.cancelEntrySlide()
                    container?.stopForExitFullscreen()
                    return
                }
                if (vm.exitingFullscreen.value) return
                if (vm.fullScreen.value) {
                    if (container != null && container.onBackPressed()) return
                    if (DetailPlaybackPolicy.plan(DetailPlaybackEntry.ExitFullscreen).stopPlayback) {
                        container?.stopForExitFullscreen()
                    }
                    vm.onFullScreenToggleRequested(false, playbackFacts())
                    container?.hideTipOnUiThread()
                } else {
                    if (vm.backToPreviousTarget()) {
                        pendingEpisodeSync = false
                        return
                    }
                    container?.setPlayTitle(false)
                    container?.setExitingPreview(true)
                    finish()
                }
            }
        })
        vm.initFromIntent(intent)
        // 净化开关变化后重刷小窗标题（顶栏剧名要跟着换，否则得退出重进）。
        lifecycleScope.launch {
            vm.cleanEpoch.collect { playContainer?.refreshPlayTitle() }
        }
        findViewById<androidx.compose.ui.platform.ComposeView>(R.id.compose_view).setContent {
            AVBoxTheme(manageStatusBarIcons = false) {
                SheetHostScaffold {
                    DetailScreen(activity = this, vm = vm)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingEpisodeSync = false
        vm.onFullScreenToggleRequested(false, playbackFacts())
        vm.dismissEpisodeSheet()
        playContainer?.cancelCastWait()
        playContainer?.endCastPrepare()
        playContainer?.uiState()?.clearOverlays()
        playContainer?.hideTipOnUiThread()
        vm.pushTargetFromIntent(intent)
    }

    fun ensurePlayContainer(): PlayContainer {
        if (playContainer == null) {
            playContainer = PlayContainer(this).also {
                it.pageHostRef = this
                // 详情页只有小屏预览形态：紧凑底栏 + 禁用手势亮度/音量
                it.setPreviewMode(true)
                it.qualitySelectedListener = PlayContainer.OnQualitySelectedListener { position -> vm.onQualitySelectionAccepted(position) }
            }
        }
        return requireNotNull(playContainer) { "play container not created" }
    }

    fun preheatWebView() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread { preheatWebView() }
            return
        }
        if (!webViewPreheated.compareAndSet(false, true)) return
        val startedAt = System.nanoTime()
        try {
            WebView(this).destroy()
            AppLog.i("echo-webview-prewarm: " + (System.nanoTime() - startedAt) / 1_000_000L + "ms")
        } catch (th: Throwable) {
            AppLog.e("DetailActivity", th)
        }
    }

    fun playbackFacts(): DetailPlaybackFacts = DetailPlaybackFacts(
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
    )

    private fun releasePlayContainer() {
        playContainer?.hostDestroy()
        playContainer = null
    }

    override fun context(): Context = this

    override fun isPageAlive(): Boolean = !isFinishing && !isDestroyed

    override fun runOnUi(action: Runnable) {
        if (isPageAlive()) runOnUiThread(action)
    }

    override fun toast(text: CharSequence) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    override fun requestNotificationPermission() {
        PermissionHelper.requestNotificationIfNeeded(this)
    }

    override fun onPlaybackLinesExhausted(): Boolean = startDetailFallbackAfterLinesExhausted()

    override fun showEpisodeSheet() {
        // 直接在容器上打开：以前只调 `vm.showEpisodeSheet()` 置状态，靠命令通道转发，
        // 而命令在「容器刚建 / 切集途中」可能被丢弃 —— 这就是「偶发点了没反应」。
        //
        // ⚠️ 先无条件关掉投屏面板：投屏面板内部的 `PlayerDialog` 也是一层 `AVBoxBottomSheet`，
        // 会和选集面板争用浮层位置。
        playContainer?.uiState()?.dismissCastSheet()
        val container = playContainer
        if (container != null) {
            container.showEpisodeSheetFromHost()
            // ⚠️ 小窗形态下面板由详情页在**页面树**里渲染：容器树只有小窗那么大，
            // 面板会被画在方块内（视觉上等于「没弹窗」）。那条路径的开关是 `vm.episodeSheet`，
            // 所以这里必须同时把 VM 标记打开，否则页面树里不会画任何东西。
            if (container.uiState().previewMode) {
                vm.showEpisodeSheet()
            }
        } else if (vm.vodInfo != null) {
            // 容器还没建（未起播）：走 VM 状态，由详情页兜底渲染。
            vm.showEpisodeSheet()
        } else {
            AppLog.i("echo-open-episodes ignored: no container and vodInfo==null")
        }
    }

    override fun episodeSheetState(): EpisodeSheetState? {
        val sheet = vm.buildEpisodeSheetState() ?: return null
        // ⚠️ 切「全部 / 缓存」只改 VM 数据的话，重建出来的列表只落在 VM 的 flow 上；
        // 小窗面板的数据是**打开时快照**进 `PlayerUiState` 的，不重新拉一次就一直是旧列表
        // —— 真机表现为「切了没反应，取消再弹一次才对」。
        // 与 `PlaybackActivity.episodeSheetState()` 走同一个入口（`selectCacheMode`）。
        return EpisodeSheetState(
            playlist = sheet.playlist,
            title = sheet.title,
            canSwitchToCache = sheet.canSwitchToCache,
            qualityOptions = sheet.qualityOptions,
            qualitySelected = sheet.qualitySelected,
            onSelectQuality = sheet.onSelectQuality,
            onSelectCacheMode = { toCache ->
                vm.selectCacheMode(toCache)
                playContainer?.refreshEpisodeSheet()
            },
            loading = sheet.loading,
            loadFailed = sheet.loadFailed,
            onRetryLoad = { vm.loadOnlinePlaylist(vm.vodId, vm.sourceKey) },
            opaque = sheet.opaque,
            onSelect = sheet.onSelect,
        )
    }
    fun playCurrent() {
        val container = ensurePlayContainer()
        container.cancelCastWait()
        container.endCastPrepare()
        container.clearCastAbort()
        val session = vm.preparePlaySession()
        if (session == null) {
            container.clearSourceSwitchTip()
            return
        }
        // 起播前声明入口类型：历史入口（小屏形态）首次必须提示一次播放路径。
        // 传内容键让它幂等 —— 小窗切集也会走到这里，重复设置不能把「首次」状态重置。
        //
        // ⚠️ 换了影片 / 换了线路（= 本页的一次全新播放）之前先重置路径提示状态：
        // 控制器是进程级单例，上一次播放（可能是别的入口 / 别的页面）留下的
        // 「当前是离线播放」标记必须清掉，否则三条入口路线会互相污染 ——
        // 真机表现就是「缓存入口播过一次缓存后，从在线入口播缓存再也不提示」。
        // 页内同一部片的切集不重置，仍走「路径变化才提示」的既有逻辑。
        val contentKey = vm.vodInfo?.let { it.sourceKey + "|" + it.id + "|" + it.playFlag }
        if (contentKey != pathPromptContentKey) {
            pathPromptContentKey = contentKey
            container.scheduler.resetPlaybackPathPrompt()
        }
        container.scheduler.setPlaybackEntry(vm.playbackEntryKind(), contentKey)
        // 起播前注入选集顺序：小屏里的「下一集 / 自动连播」要靠它决定方向
        // （倒序、缓存自定义顺序都体现在这份列表里）。
        container.scheduler.updateEpisodePlaylist(vm.playlist.value)
        container.setData(session)
    }

    /**
     * 进统一播放页。
     *
     * 先把引擎交接出去（`handOverToNextPage`），播放页接管同一个内核实例 ——
     * 这样不会重起解码器、不会重新解析地址，返回时还能接着播。
     */
    fun openPlaybackPage(cacheEntry: Boolean = false) {
        val info = vm.snapshotForPlayback()
        if (info == null) {
            // 详情还没就绪（加载中 / 空结果）：沿用原来的全屏门禁提示，别静默无反应。
            Toast.makeText(this, vm.playbackRefusalReason(), Toast.LENGTH_SHORT).show()
            return
        }
        val container = playContainer
        // 只有小屏形态（历史入口）才需要在返回后接着播；
        // 在线入口点播放是「离开详情页」，回来就该是干净的海报页。
        if (!vm.smallPlayerEnabled.value) {
            container?.setPlayTitle(false)
        }
        container?.setExitingPreview(true)
        container?.handOverToNextPage()
        PlaybackActivity.start(
            this,
            info,
            vm.firstsourceKey.ifEmpty { info.sourceKey.orEmpty() },
            // 入口类型决定首次路径提示：历史入口必须提示一次（需求 6），
            // 从历史入口进来时本页是「小屏形态」，据此传 HISTORY。
            when {
                cacheEntry -> PlaybackActivity.ENTRY_CACHE
                vm.smallPlayerEnabled.value -> PlaybackActivity.ENTRY_HISTORY
                else -> PlaybackActivity.ENTRY_ONLINE
            },
            cacheEntry,
            // 本页已起播（小窗在播）：这是同一段播放的交接，播放页不该再提示一次路径。
            handover = container != null && vm.playingVod.value != null,
        )
    }

    fun ensurePlaying(): PlayContainer {
        val container = ensurePlayContainer()
        if (!engineOwnsDetailContent()) {
            playCurrent()
        } else {
            container.ensurePlaybackActive()
        }
        return container
    }

    /**
     * 引擎里已经装着内容、但装的是别的影片时（典型场景：在影片 A 的音乐页返回首页，
     * 再打开全新影片 B），不能直接复用，否则音乐页拿到的是 A 的海报与内容。
     */
    private fun engineOwnsDetailContent(): Boolean {
        val playing = PlaybackService.peek()?.controller()?.vod() ?: return false
        val info = vm.vodInfo ?: return false
        return contentMatches(playing, info)
    }

    private fun contentMatches(playing: VodInfo, info: VodInfo): Boolean {
        if (playing.id != info.id) return false
        // 首页复用同一播放器实例时 controller 的 sourceKey 可能取自上次会话，
        // 因此只在本页确实用过该源时才要求源一致，避免把同一影片误判成新内容。
        val expectedSource = vm.firstsourceKey
        return expectedSource.isEmpty()
            || playing.sourceKey == expectedSource
            || vm.sourceKey == expectedSource
    }

    fun openCast() {
        val container = ensurePlayContainer()
        container.cancelCastWait()
        container.beginCastPrepare()
        val session = vm.preparePlaySession()
        if (session == null) {
            container.endCastPrepare()
            Toast.makeText(this, getString(R.string.toast_no_cast_url), Toast.LENGTH_SHORT).show()
            return
        }
        container.setData(session)
        container.beginCastWait()
    }

    fun musicPlaybackDetected(): Boolean {
        if (!UiSettingsState.config.musicAutoOpenPage) return false
        val container = playContainer ?: return false
        val engine = PlaybackService.peek() ?: return false
        if (engine.isReleased() || engine.attachedPage() !== container) return false
        val state = engine.player().playState
        val accepted = state == PlayState.PREPARING ||
            state == PlayState.PREPARED ||
            state == PlayState.BUFFERING ||
            state == PlayState.BUFFERED ||
            state == PlayState.PLAYING
        return accepted && isAudioContent()
    }

    fun isAudioContent(): Boolean {
        val controller = PlaybackService.peek()?.controller() ?: return false
        val url = controller.webPlayUrl() ?: return false
        return PlaybackController.looksLikeAudioUrl(url) || controller.isAudioOnlyContent()
    }

    fun openMusicPlayer() {
        if (vm.vodInfo == null) {
            Toast.makeText(this, getString(R.string.detail_content_not_ready), Toast.LENGTH_SHORT).show()
            return
        }
        if (isIsoPlayback()) {
            Toast.makeText(this, getString(R.string.player_iso_music_unsupported), Toast.LENGTH_SHORT).show()
            return
        }
        // 先按纯音频启动，避免详情页这一帧就把视频解码器建起来（交接后无法回收）。
        prepareAudioOnlyForMusicPage()
        ensurePlaying()
        if (!handOffToMusicPlayer()) {
            Toast.makeText(this, getString(R.string.detail_no_playable_content), Toast.LENGTH_SHORT).show()
        }
    }

    private fun isIsoPlayback(): Boolean {
        val controller = PlaybackService.peek()?.controller() ?: return false
        if (!engineOwnsDetailContent()) return false
        return MediaSources.isoHeaders(controller.webHeaderMap()) || controller.isIsoEscalated()
    }

    private fun prepareAudioOnlyForMusicPage() {
        PlaybackService.peek()?.controller()?.setMusicAudioOnly(true)
    }

    private fun restoreVideoAfterMusicPage() {
        PlaybackService.peek()?.controller()?.setMusicAudioOnly(false)
    }

    fun handOffToMusicPlayer(): Boolean {
        val container = playContainer ?: run {
            restoreVideoAfterMusicPage()
            return false
        }
        val playing = PlaybackService.peek()?.controller()?.vod()
        if (playing == null) {
            restoreVideoAfterMusicPage()
            return false
        }
        // 引擎里若还装着别的影片，先切到本页内容，避免音乐页显示上一部影片。
        val info = vm.vodInfo
        if (info != null && !contentMatches(playing, info)) {
            AppLog.i("echo-music handoff switch content: " + playing.id + " -> " + info.id)
            restoreVideoAfterMusicPage()
            playCurrent()
        }
        prepareAudioOnlyForMusicPage()
        val keepDetailPage = !isAudioContent()
        container.setExitingPreview(true)
        container.handOverToNextPage()
        MusicPlayerActivity.start(this, vm.firstsourceKey)
        if (keepDetailPage) pendingEpisodeSync = true else finish()
        return true
    }

    private fun syncEpisodeAfterMusicPage() {
        if (!pendingEpisodeSync) return
        pendingEpisodeSync = false
        vm.syncEpisodeAfterMusicReturn()
    }

    fun applyFullscreen(full: Boolean) {
        if (appliedFullscreen == full) return
        appliedFullscreen = full
        requestedOrientation = orientationPolicyValue()
        if (full) {
            armVideoSizeWatch()
            hideSysBar()
        } else {
            videoSizeWatchArmed = false
            playContainer?.videoSizeReadyListener = null
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.show(WindowInsetsCompat.Type.navigationBars())
            applyHideStatusBarPref()
            applyStatusBarAppearance()
            window.decorView.postDelayed({
                if (!isFinishing && !isDestroyed) applyStatusBarAppearance()
            }, SYSBAR_APPEARANCE_REASSERT_DELAY_MS)
        }
        syncFullBoxSideEffects()
    }

    private fun armVideoSizeWatch() {
        val container = playContainer ?: return
        if (container.hasVideoSize()) {
            applyVideoOrientation(container.isPortraitVideo())
            return
        }
        if (videoSizeWatchArmed) return
        videoSizeWatchArmed = true
        container.videoSizeReadyListener = { portraitVideo -> onVideoSizeReady(portraitVideo) }
    }

    private fun onVideoSizeReady(portraitVideo: Boolean) {
        if (!videoSizeWatchArmed) return
        videoSizeWatchArmed = false
        playContainer?.videoSizeReadyListener = null
        applyVideoOrientation(portraitVideo)
    }

    private fun applyVideoOrientation(portraitVideo: Boolean) {
        if (!vm.fullScreen.value || portraitVideo) return
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        settleRotationAfterExit()
    }

    fun settleRotationAfterExit() {
        if (!vm.rotating.value) return
        vm.settleRotation()
        syncFullBoxSideEffects()
    }

    fun setPlayerTouchBlocked(blocked: Boolean) {
        playContainer?.touchBlocked = blocked
    }

    fun isFullBox(): Boolean {
        val landNow = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return DetailFullScreenFrame.playerFullScreen(vm.rotating.value, vm.fullScreen.value, landNow)
    }

    private fun syncFullBoxSideEffects() {
        // 详情页不再有「全屏态」：播放器永远以预览形态嵌在页面顶部的小屏区里，
        // 全屏播放交给 PlaybackActivity。这里恒置 previewMode，紧凑底栏（播放/时间/进度）才生效。
        playContainer?.setPreviewMode(true)
    }

    fun startDetailFallbackAfterLinesExhausted(): Boolean = vm.startFallbackAfterLinesExhausted()

    override fun onResume() {
        super.onResume()
        applyStatusBarAppearance()
        // 从小屏进播放页再返回：只有「历史入口」那种页内小屏场景才把内核收回接着播。
        // 在线入口点播放是离开详情页，回来后不应再抓住引擎（否则会留下一个黑着的小窗）。
        playContainer?.let { c ->
            if (c.isHandedOver() && vm.smallPlayerEnabled.value) {
                c.reclaimHandover()
            }
        }
        // ⚠️ 必须在 `hostResume()` **之前**取：它会立刻把 `lifecyclePaused` 清成 false，
        // 之后再读就永远是「该续播」了（2026-12-12 踩过）。
        val resumeWanted = playContainer?.shouldResumeOnReturn() == true
        playContainer?.hostResume()
        syncEpisodeAfterMusicPage()
        val container = playContainer ?: return
        // 只有小屏形态才需要「回来继续播」；在线入口点播放后返回，详情页是干净的海报页。
        if (!vm.smallPlayerEnabled.value) return
        // 小屏形态：从播放页返回后是否续播，取决于**用户离开时是否在播**。
        // 早先判 `isPlaybackActive()`，而它把 `PREPARED`（= 暂停中）也算活动 ⇒
        // 「进全屏 → 暂停 → 返回」会让小窗自己又播起来（2026-12-12 用户反馈）。
        val resumable = resumeWanted && vm.playingVod.value != null
        vm.applyPlaybackEntry(DetailPlaybackEntry.MusicReturn, resumable = resumable)
    }

    override fun onPause() {
        playContainer?.hostPause()
        super.onPause()
    }

    override fun onDestroy() {
        playContainer?.cancelCastWait()
        releasePlayContainer()
        vm.destroyEngine()
        super.onDestroy()
    }

    companion object {
        private val webViewPreheated = AtomicBoolean(false)
    }
}
