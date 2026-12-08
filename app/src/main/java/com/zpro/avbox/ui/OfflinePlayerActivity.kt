package com.zpro.avbox.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.lifecycleScope
import com.zpro.avbox.R
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.EpisodeTotals
import com.zpro.avbox.data.HistoryWriter
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.offline.OfflinePlayback
import com.zpro.avbox.player.PageHost
import com.zpro.avbox.player.PlaybackSession
import com.zpro.avbox.ui.base.BaseActivity
import com.zpro.avbox.ui.player.PlayContainer
import com.zpro.avbox.ui.theme.AVBoxTheme
import com.zpro.avbox.ui.theme.enableTransparentEdgeToEdge
import com.zpro.avbox.ui.player.CastSheet
import com.zpro.avbox.util.PermissionHelper
import com.zpro.avbox.util.SpiderStorageNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 离线播放页：把一组已完成缓存集构造成 [VodInfo] 喂给现有 [PlayContainer]。
 *
 * 复用同一套播放内核/手势/选集/进度，因此离线与在线观看进度天然互通
 * （`progressKey` 由原始 sourceKey/vodId/flag/index 组成，与在线一致）。
 */
class OfflinePlayerActivity : BaseActivity(), PageHost {

    companion object {
        private const val EXTRA_GROUP_KEY = "groupKey"

        private const val EXTRA_EPISODE_INDEX = "episodeIndex"

        fun start(context: Context, groupKey: String, episodeIndex: Int) {
            context.startActivity(
                Intent(context, OfflinePlayerActivity::class.java)
                    .putExtra(EXTRA_GROUP_KEY, groupKey)
                    .putExtra(EXTRA_EPISODE_INDEX, episodeIndex),
            )
        }
    }

    private var playContainer: PlayContainer? = null

    /** 当前播放的 vod 快照：播放参数变化时用它把 playerCfg 写回离线历史 */
    private var currentVod: VodInfo? = null

    private var startJob: Job? = null

    private var playerCfgJob: Job? = null

    /** 订阅播放器当前集，用来让选集面板高亮与离线历史跟随切集 */
    private var selectionJob: Job? = null

    private var pendingGroupKey: String = ""

    /**
     * 当前选中的集（`OfflineEpisode.episodeIndex`，即源站集号，不是列表下标）。
     *
     * 用 Compose 状态而不是普通字段：它同时是选集面板的高亮依据，
     * 普通 `var` 赋值不会触发重组，切集后重新打开面板仍会画旧的选中项。
     */
    private var pendingIndexState = mutableStateOf(0)

    private var pendingIndex: Int
        get() = pendingIndexState.value
        set(value) {
            pendingIndexState.value = value
        }

    /** 已缓存完成、可离线播放的集（选集面板的数据源，顺序跟随缓存页的拖拽排序） */
    private val doneEpisodesState = mutableStateOf<List<OfflineEpisode>>(emptyList())

    private var doneEpisodes: List<OfflineEpisode>
        get() = doneEpisodesState.value
        set(value) {
            doneEpisodesState.value = value
        }

    /** 选集面板是否展开（Compose 覆盖层读它） */
    private val episodeSheetOpen = mutableStateOf(false)

    private var episodeSheetView: ComposeView? = null

    /** 当前是否横屏：决定选集面板从右侧滑入还是从底部弹出 */
    private val landscapeState = mutableStateOf(false)

    private val localSubtitlePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) playContainer?.onLocalSubtitlePicked(uri)
    }

    override fun shouldRefreshAutoSize(): Boolean = true

    override fun keepStatusBarHidden(): Boolean = true

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        landscapeState.value = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    override fun init() {
        pendingGroupKey = intent?.getStringExtra(EXTRA_GROUP_KEY).orEmpty()
        pendingIndex = intent?.getIntExtra(EXTRA_EPISODE_INDEX, 0) ?: 0
        if (pendingGroupKey.isEmpty()) {
            finish()
            return
        }
        enableTransparentEdgeToEdge()
        // 播放页进页即全屏：状态栏隐藏（走 BaseActivity 的实现，别再空覆盖）
        hideSysBar()
        landscapeState.value = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        onBackPressedDispatcher.addCallback(this) {
            // 选集面板开着时先收面板，别直接退出播放页
            if (episodeSheetOpen.value) {
                closeEpisodeSheet()
            } else {
                finish()
            }
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val episodes = AppGraph.offlineRepository.allEpisodes()
                .filter { it.groupKey() == pendingGroupKey }
            val done = OfflinePlayback.doneEpisodes(episodes)
            withContext(Dispatchers.Main) {
                if (done.isEmpty()) {
                    Toast.makeText(
                        this@OfflinePlayerActivity,
                        R.string.offline_file_missing,
                        Toast.LENGTH_SHORT,
                    ).show()
                    finish()
                    return@withContext
                }
                startPlayback(done)
            }
        }
    }

    private fun startPlayback(done: List<OfflineEpisode>) {
        doneEpisodes = done
        val first = done.first()
        startJob?.cancel()
        startJob = lifecycleScope.launch {
            // 离线页的 VodInfo 每次进入都会重建，播放参数（片头/片尾等）只能从离线历史里取回；
            // 本页内切集时内存里的 currentVod 更新（避免刚设置完就切集读到旧的落库值）
            val savedPlayerCfg = currentVod
                ?.takeIf { it.id == first.vodId && it.sourceKey == first.sourceKey }
                ?.playerCfg
                ?: withContext(Dispatchers.IO) {
                    runCatching {
                        AppGraph.historyRepository.getOfflineVodInfo(
                            first.sourceKey.orEmpty(),
                            first.vodId.orEmpty(),
                        )
                    }.getOrNull()?.playerCfg.orEmpty()
                }
            beginPlayback(done, savedPlayerCfg)
        }
    }

    private fun beginPlayback(done: List<OfflineEpisode>, savedPlayerCfg: String) {
        val first = done.first()
        val flag = first.flag.orEmpty()
        val series = ArrayList<VodInfo.VodSeries>(done.size)
        var startIndex = 0
        done.forEachIndexed { position, episode ->
            series.add(VodInfo.VodSeries(episode.episodeName, OfflinePlayback.toPlayableUri(episode.localFilePath.orEmpty())))
            if (episode.episodeIndex == pendingIndex) startIndex = position
        }
        val seriesMap = LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>()
        seriesMap[flag] = series
        val flags = arrayListOf(VodInfo.VodSeriesFlag(flag))
        val vod = VodInfo(
            id = first.vodId,
            name = first.vodName,
            pic = first.vodPic,
            playFlag = flag,
            playIndex = startIndex,
            seriesFlags = flags,
            seriesMap = seriesMap,
            sourceKey = first.sourceKey,
            // 历史行靠 playNote 展示「第N集 / 集名」，与在线播放同一口径
            playNote = done.getOrNull(startIndex)?.episodeName.orEmpty(),
            // 回显上次在离线页设置的片头/片尾等播放参数
            playerCfg = savedPlayerCfg,
            offlineRecord = true,
        )
        currentVod = vod
        // 离线播放单独记一条「离线」历史（与在线记录并存）：历史列表里点这一条要直接回到
        // 本地播放页，而不是在线详情页。只 upsert 本集所在剧的离线行，
        // 之后的进度采样（PlaybackProgressSampler.flush → touch）就能更新到它。
        EpisodeTotals.putFromVod(vod)
        HistoryWriter.writeOffline(first.sourceKey.orEmpty(), vod)
        val container = ensurePlayContainer()
        mountEpisodeSheet(container)
        container.setData(PlaybackSession(vod, first.sourceKey, false))
        watchPlayerCfg(container)
    }

    /**
     * 播放参数（片头/片尾等）变化后写回离线历史。
     *
     * 在线页由 `DetailViewModel` 订阅 `persistedPlayerCfg` 落库；离线页没有 ViewModel，
     * 这里补同一条链路，否则重进离线播放页时取不到上次的设置（不回显）。
     */
    private fun watchPlayerCfg(container: PlayContainer) {
        playerCfgJob?.cancel()
        playerCfgJob = lifecycleScope.launch {
            container.scheduler.persistedPlayerCfg.collect { cfg ->
                val vod = currentVod ?: return@collect
                val playing = container.scheduler.vod()
                if (playing?.id != vod.id || playing?.sourceKey != vod.sourceKey) return@collect
                if (cfg.isNullOrEmpty() || cfg == vod.playerCfg) return@collect
                val updated = vod.copy(playerCfg = cfg)
                currentVod = updated
                HistoryWriter.writeOffline(updated.sourceKey.orEmpty(), updated)
            }
        }
        watchSelection(container)
    }

    /**
     * 跟随播放器当前集，同步本页的「选中集」。
     *
     * 切集有三条路径：底栏上一集/下一集、自动连播、选集面板点击。
     * 前两条都只改 `PlaybackController.vod.playIndex`，而本页的 [pendingIndex]
     * （选集面板高亮 + 离线历史里的集号）原先只在点面板时才更新，
     * 于是「点下一集后打开选集面板，高亮还停在原集」。
     * 这里订阅 controller 的 selection 作为唯一真源，三种路径一并覆盖。
     *
     * 注意语义换算：`vod.playIndex` 是 [doneEpisodes] 列表里的**下标**，
     * 而 `pendingIndex` 存的是 `OfflineEpisode.episodeIndex`（源站集号）。
     */
    private fun watchSelection(container: PlayContainer) {
        selectionJob?.cancel()
        selectionJob = lifecycleScope.launch {
            container.scheduler.selection.collect {
                val playing = container.scheduler.vod() ?: return@collect
                if (playing.offlineRecord != true) return@collect
                val done = doneEpisodesState.value
                val episode = done.getOrNull(playing.playIndex) ?: return@collect
                if (pendingIndex == episode.episodeIndex) return@collect
                pendingIndex = episode.episodeIndex
                // 历史里存的是整条 VodInfo，切集后要跟着更新，否则重进会回到旧集
                val updated = playing.copy(playNote = episode.episodeName.orEmpty())
                currentVod = updated
                HistoryWriter.writeOffline(updated.sourceKey.orEmpty(), updated)
            }
        }
    }

    private fun ensurePlayContainer(): PlayContainer {
        val existing = playContainer
        if (existing != null) return existing
        val created = PlayContainer(this)
        created.pageHostRef = this
        // 与在线播放一致：视频尺寸就绪后，非竖屏视频切横屏
        created.videoSizeReadyListener = { portraitVideo ->
            if (!portraitVideo) {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
        playContainer = created
        setContentView(created)
        return created
    }

    /** 选集面板：叠在播放容器之上的 Compose 覆盖层（离线页没有 DetailViewModel）。 */
    private fun mountEpisodeSheet(container: PlayContainer) {
        val existing = episodeSheetView
        if (existing != null) return
        val overlay = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            // 面板关着时整个 View 不参与命中测试，否则全屏覆盖层会吞掉播放器手势
            visibility = android.view.View.GONE
        }
        episodeSheetView = overlay
        container.addView(
            overlay,
            android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        overlay.setContent {
            AVBoxTheme {
                val open = episodeSheetOpen.value
                // 投屏面板也走这里渲染：离线页没有 `DetailScreen` / `MusicPlayerScreen`,
                // 只设 `PlayerUiState.castSheet` 不会有任何消费方 —— 面板压根不出现
                // （表现为「点投屏没反应」，且反复点击会不断 create 新 token）
                val castSheet = playContainer?.uiState()?.castSheet
                // 显隐跟着面板状态走：都关着就 GONE，避免全屏覆盖层拦住播放器手势
                LaunchedEffect(open, castSheet != null) {
                    overlay.visibility = if (open || castSheet != null) {
                        android.view.View.VISIBLE
                    } else {
                        android.view.View.GONE
                    }
                }
                OfflineEpisodeSheet(
                    open = open,
                    episodes = doneEpisodesState.value,
                    currentEpisodeIndex = pendingIndex,
                    slideFromEnd = landscapeState.value,
                    onDismiss = { closeEpisodeSheet() },
                    onSelect = { episode -> switchToEpisode(episode) },
                )
                if (castSheet != null) {
                    CastSheet(castSheet, onDismiss = { playContainer?.uiState()?.dismissCastSheet() })
                }
            }
        }
    }

    private fun closeEpisodeSheet() {
        episodeSheetOpen.value = false
        playContainer?.setEpisodeSheetOpen(false)
    }

    private fun switchToEpisode(episode: OfflineEpisode) {
        closeEpisodeSheet()
        pendingIndex = episode.episodeIndex
        startPlayback(doneEpisodes)
    }

    /**
     * 回到前台时重读集顺序：用户可能退出去在缓存页拖过顺序，
     * 不重读的话选集面板与连播顺序还是进入本页时的那一份。
     */
    override fun onResume() {
        super.onResume()
        if (pendingGroupKey.isEmpty() || doneEpisodes.isEmpty()) return
        lifecycleScope.launch(Dispatchers.IO) {
            val episodes = AppGraph.offlineRepository.allEpisodes()
                .filter { it.groupKey() == pendingGroupKey }
            val done = OfflinePlayback.doneEpisodes(episodes)
            if (done.map { it.id } == doneEpisodes.map { it.id }) return@launch
            withContext(Dispatchers.Main) {
                // 只换面板的数据源，不打断正在播放的内容
                doneEpisodes = done
            }
        }
    }

    override fun context(): Context = this

    override fun isPageAlive(): Boolean = !isFinishing && !isDestroyed

    override fun runOnUi(action: Runnable) {
        runOnUiThread(action)
    }

    override fun toast(text: CharSequence) {
        runOnUiThread { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
    }

    override fun launchLocalSubtitlePicker() {
        try {
            SpiderStorageNotice.suppress()
            localSubtitlePicker.launch(arrayOf("*/*"))
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.toast_file_picker_unavailable), Toast.LENGTH_SHORT).show()
        }
    }

    override fun requestNotificationPermission() {
        PermissionHelper.requestNotificationIfNeeded(this)
    }

    override fun showEpisodeSheet() {
        if (doneEpisodes.isEmpty()) return
        // 离线页没有 DetailViewModel，选集面板由本页自己的 Compose 覆盖层渲染；
        // 这里仍要置位 `episodeSheetOpen`，让播放器知道面板盖住了画面（触摸转发判定）
        playContainer?.setEpisodeSheetOpen(true)
        episodeSheetOpen.value = true
    }

    override fun onPlaybackLinesExhausted(): Boolean = false

    override fun onDestroy() {
        playContainer?.hostDestroy()
        playContainer = null
        super.onDestroy()
    }
}
