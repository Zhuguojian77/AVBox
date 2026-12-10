package com.zpro.avbox.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.zpro.avbox.R
import com.zpro.avbox.bean.EpisodeItem
import com.zpro.avbox.bean.EpisodePlaylist
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.EpisodeMatcher
import com.zpro.avbox.data.EpisodeTotals
import com.zpro.avbox.data.HistoryWriter
import com.zpro.avbox.offline.OfflinePlayback
import com.zpro.avbox.player.PageHost
import com.zpro.avbox.player.PlaybackSession
import com.zpro.avbox.player.state.EpisodeSheetState
import com.zpro.avbox.player.state.PlaybackEntryKind
import com.zpro.avbox.ui.base.BaseActivity
import com.zpro.avbox.ui.player.PlayContainer
import com.zpro.avbox.ui.theme.enableTransparentEdgeToEdge
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.PermissionHelper
import com.zpro.avbox.util.SpiderStorageNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 唯一的播放页。在线入口、缓存入口、详情页全屏都进这里。
 *
 * 播放内核（`PlaybackService` 单例 + `PlayContainer`）与选集面板都由这里统一装配：
 * 缓存与在线只是**选集列表的两种视图**，不再各有一套页面。
 *
 * 选集数据来自与详情页同一个 [DetailViewModel]：
 * 它既提供全量剧集（切「全部剧集」时用，需要联网），也提供缓存标识与缓存视图排序。
 * 断网时详情加载失败不影响起播 —— 起始集来自 intent 里带过来的 `VodInfo`。
 */
class PlaybackActivity : BaseActivity(), PageHost {

    companion object {
        private const val EXTRA_VOD = "vod"
        private const val EXTRA_SOURCE_KEY = "sourceKey"
        private const val EXTRA_ENTRY = "entry"
        private const val EXTRA_CACHE_MODE = "cacheMode"
        private const val EXTRA_GROUP_KEY = "groupKey"
        private const val EXTRA_EPISODE_INDEX = "episodeIndex"

        /** 由详情页小窗**交接**过来（同一段播放接着放），不是一次新的起播。 */
        private const val EXTRA_HANDOVER = "handover"

        const val ENTRY_ONLINE = "online"
        const val ENTRY_CACHE = "cache"
        const val ENTRY_HISTORY = "history"

        /**
         * @param entry 入口类型，决定首次起播的路径提示（见 `PlaybackPathPrompt`）
         * @param cacheMode 选集列表默认视图：true = 仅缓存
         * @param handover true = 从详情页小窗交接过来的同一段播放（不重置路径提示）
         */
        fun start(
            context: Context,
            vod: VodInfo?,
            sourceKey: String?,
            entry: String,
            cacheMode: Boolean,
            handover: Boolean = false,
        ) {
            val intent = Intent(context, PlaybackActivity::class.java)
                .putExtra(EXTRA_VOD, vod)
                .putExtra(EXTRA_SOURCE_KEY, sourceKey.orEmpty())
                .putExtra(EXTRA_ENTRY, entry)
                .putExtra(EXTRA_CACHE_MODE, cacheMode)
                .putExtra(EXTRA_HANDOVER, handover)
            context.startActivity(intent)
        }

        /** 缓存集数页入口：只有分组键与集号，内容由本页从离线仓库构造。 */
        fun startFromCache(context: Context, groupKey: String, episodeIndex: Int) {
            context.startActivity(
                Intent(context, PlaybackActivity::class.java)
                    .putExtra(EXTRA_GROUP_KEY, groupKey)
                    .putExtra(EXTRA_EPISODE_INDEX, episodeIndex)
                    .putExtra(EXTRA_ENTRY, ENTRY_CACHE)
                    .putExtra(EXTRA_CACHE_MODE, true),
            )
        }
    }

    private val vm: DetailViewModel by lazy {
        ViewModelProvider(this)[DetailViewModel::class.java]
    }

    private var playContainer: PlayContainer? = null

    private var startJob: Job? = null

    private var playerCfgJob: Job? = null

    private var selectionJob: Job? = null

    private var startVod: VodInfo? = null

    private var startSourceKey: String = ""

    private var entryKind: PlaybackEntryKind = PlaybackEntryKind.Online

    private var playlistJob: Job? = null

    /** 缓存入口：起播时只有本地已缓存集，选集列表是「压缩排列」。 */
    private var cacheOnlyMode = false

    /** 从详情页小窗交接过来的同一段播放：不重置路径提示（否则会重复提示一次）。 */
    private var handoverFromDetail = false

    /**
     * 缓存入口的「压缩下标 → 源站集号」映射（`playIndex` 是已缓存集里的位置）。
     *
     * 历史记录一律写**源站集号**：详情页从在线入口进来时直接拿 `playIndex` 索引全量列表，
     * 写压缩下标会落到别的集上（真机：缓存页播第 3 集，在线详情定位到第 17 集）。
     * 切到「全部剧集」后列表已换成源站全量，这里置空。
     */
    private var cacheSourceIndexes: List<Int>? = null

    /** 「全部剧集」详情是否已经请求过（懒加载，只请求一次）。 */
    private var detailRequested = false

    private val localSubtitlePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) playContainer?.onLocalSubtitlePicked(uri)
    }

    override fun shouldRefreshAutoSize(): Boolean = true

    override fun keepStatusBarHidden(): Boolean = true

    override fun init() {
        val intent = intent ?: run {
            finish()
            return
        }
        startVod = intent.getSerializableExtraCompat(EXTRA_VOD)
        startSourceKey = intent.getStringExtra(EXTRA_SOURCE_KEY).orEmpty()
        val groupKey = intent.getStringExtra(EXTRA_GROUP_KEY).orEmpty()
        handoverFromDetail = intent.getBooleanExtra(EXTRA_HANDOVER, false)
        entryKind = when (intent.getStringExtra(EXTRA_ENTRY)) {
            ENTRY_CACHE -> PlaybackEntryKind.Cache
            ENTRY_HISTORY -> PlaybackEntryKind.History
            else -> PlaybackEntryKind.Online
        }
        val cacheMode = intent.getBooleanExtra(EXTRA_CACHE_MODE, entryKind == PlaybackEntryKind.Cache)
        if (startVod == null && groupKey.isEmpty()) {
            finish()
            return
        }
        enableTransparentEdgeToEdge()
        hideSysBar()
        onBackPressedDispatcher.addCallback(this) {
            val state = playContainer?.uiState()
            if (state?.episodeSheet != null || state?.episodeSheetOpen == true) {
                playContainer?.dismissEpisodeSheet()
            } else {
                finish()
            }
        }
        if (groupKey.isNotEmpty()) {
            // 缓存入口：只从离线仓库构造内容 —— 断网也一定可播，且不必等详情接口。
            // 「全部剧集」视图按需联网加载（见 [ensureOnlinePlaylist]）。
            startJob = lifecycleScope.launch {
                val episodeIndex = intent.getIntExtra(EXTRA_EPISODE_INDEX, 0)
                val vod = withContext(Dispatchers.IO) { buildVodFromCache(groupKey, episodeIndex) }
                if (vod == null) {
                    Toast.makeText(this@PlaybackActivity, R.string.offline_file_missing, Toast.LENGTH_SHORT).show()
                    finish()
                    return@launch
                }
                startVod = vod
                startSourceKey = vod.sourceKey.orEmpty()
                cacheOnlyMode = true
                startPlayback()
                watchPlayerCfg()
            }
            return
        }
        // 详情页的 ViewModel 也在这里装配：它负责全量剧集（切「全部」需要联网）、
        // 缓存标识、清晰度与「本线路播完自动换源」。
        vm.initFromIntent(buildDetailIntent())
        vm.setEntryCacheMode(cacheMode)
        startPlayback()
        watchPlayerCfg()
    }

    /**
     * 从缓存入口点「全部剧集」时才拉详情。
     *
     * 缓存入口的 `VodInfo` 是「已完成集压缩排列」的，而源站详情的 `seriesMap` 是源站顺序 ——
     * 两套下标混用会让选集高亮与续播点错位，所以等到真要看全集才加载。
     * 加载期间面板显示 loading：这一步是联网请求，真机上要几秒，不能静默。
     */
    private fun ensureOnlinePlaylist() {
        if (!cacheOnlyMode || detailRequested) return
        detailRequested = true
        vm.setPlaylistLoading(true)
        // 先把 loading 推给面板，让用户立刻看到反馈。
        playContainer?.refreshEpisodeSheet()
        vm.initFromIntent(buildDetailIntent())
        playlistJob?.cancel()
        playlistJob = lifecycleScope.launch {
            vm.vodUi.collect { snapshot ->
                val info = snapshot?.info ?: return@collect
                if (info.seriesMap.isNullOrEmpty()) return@collect
                vm.setPlaylistLoading(false)
                vm.setEntryCacheMode(false)
                adoptOnlineContent(info)
                playContainer?.scheduler?.updateEpisodePlaylist(vm.playlist.value)
                playContainer?.refreshEpisodeSheet()
            }
        }
    }

    /**
     * 切到「全部剧集」后，把播放器里的内容换成源站全量剧集。
     *
     * 缓存入口起播时播放器的 `seriesMap` 只有已缓存集（压缩排列），切集下标在源站列表里
     * 会越界 —— 表现就是「在全部剧集里点某一集没反应」。
     * 这里把当前集**按集名**折算成源站下标后再换内容，保证高亮与播放一致。
     */
    private fun adoptOnlineContent(info: VodInfo) {
        val scheduler = playContainer?.scheduler ?: return
        val playing = scheduler.vod() ?: return
        if (playing.seriesMap == info.seriesMap) {
            // 已经是源站全量列表：压缩下标映射不再适用，避免把源站集号又折算一次。
            cacheSourceIndexes = null
            return
        }
        val flag = info.playFlag
        val list = info.seriesMap?.get(flag).orEmpty()
        if (list.isEmpty()) return
        // 用集名把「当前播放的那一集」对齐到源站列表。
        val currentName = playing.seriesMap?.get(playing.playFlag)
            ?.getOrNull(playing.playIndex)?.name
        val targetIndex = currentName?.let { name ->
            EpisodeMatcher.extractEpisodeNumber(name).takeIf { it > 0 }?.let { number ->
                list.indexOfFirst { EpisodeMatcher.extractEpisodeNumber(it.name) == number }
            }?.takeIf { it >= 0 }
        } ?: playing.playIndex.coerceIn(0, list.size - 1)
        val updated = info.copy(playIndex = targetIndex)
        scheduler.adoptContent(updated)
        // 列表已换成源站全量：压缩下标映射失效，后续写历史直接存 playIndex 即可。
        cacheSourceIndexes = null
        AppLog.i("echo-playback adopt online: $flag/$targetIndex name='${currentName}'")
    }

    /** 把播放页的入参转成详情页认得的 intent 形状（同一套 target 解析）。 */
    private fun buildDetailIntent(): Intent {
        val vod = startVod
        return Intent().apply {
            putExtra("id", vod?.id.orEmpty())
            putExtra("sourceKey", startSourceKey.ifEmpty { vod?.sourceKey.orEmpty() })
            putExtra("title", vod?.name.orEmpty())
            putExtra("picture", vod?.pic.orEmpty())
        }
    }

    /**
     * 从缓存条目构造 `VodInfo`：只含已缓存完成的集，顺序跟随缓存页的自定义排序。
     *
     * 与旧 `OfflinePlayerActivity.beginPlayback` 同一口径；历史写入统一由 [HistoryWriter]
     * 在 [startPlayback] 完成，不再单独写。
     */
    private suspend fun buildVodFromCache(groupKey: String, episodeIndex: Int): VodInfo? {
        val episodes = AppGraph.offlineRepository.allEpisodes()
            .filter { it.groupKey() == groupKey }
        val done = OfflinePlayback.doneEpisodes(episodes)
        if (done.isEmpty()) return null
        val first = done.first()
        val flag = first.flag.orEmpty()
        val series = ArrayList<VodInfo.VodSeries>(done.size)
        var startIndex = 0
        done.forEachIndexed { position, episode ->
            series.add(
                VodInfo.VodSeries(
                    episode.episodeName,
                    OfflinePlayback.toPlayableUri(episode.localFilePath.orEmpty()),
                ),
            )
            if (episode.episodeIndex == episodeIndex) startIndex = position
        }
        // 播放参数（片头/片尾等）从历史回显：统一一条记录后不再分在线/离线。
        val savedPlayerCfg = runCatching {
            AppGraph.historyRepository.getVodInfo(
                first.sourceKey.orEmpty(),
                first.vodId.orEmpty(),
            )?.playerCfg.orEmpty()
        }.getOrDefault("")
        val seriesMap = LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>()
        seriesMap[flag] = series
        val flags = arrayListOf(VodInfo.VodSeriesFlag(flag))
        // 缓存列表是「压缩排列」：下标 = 已缓存集里的位置，而 episodeIndex 才是源站集号。
        // 历史记录必须写**源站集号** —— 详情页从在线入口进来时拿 `playIndex` 直接索引
        // 全量 `seriesMap`，压缩下标会落在别的集上（真机：第 3 集被定位到第 17 集）。
        cacheSourceIndexes = done.map { it.episodeIndex }
        return VodInfo(
            id = first.vodId,
            name = first.vodName,
            pic = first.vodPic,
            playFlag = flag,
            playIndex = startIndex,
            seriesFlags = flags,
            seriesMap = seriesMap,
            sourceKey = first.sourceKey,
            playNote = done.getOrNull(startIndex)?.episodeName.orEmpty(),
            playerCfg = savedPlayerCfg,
            // 从缓存入口进来：历史里记 origin = 缓存入口
            offlineRecord = true,
        )
    }

    /**
     * 写历史前把缓存入口的**压缩下标**折算成**源站集号**。
     *
     * 缓存入口的 `seriesMap` 只有已缓存集（可能是自定义顺序），`playIndex` 是压缩后的位置；
     * 详情页从在线入口进来时拿 `playIndex` 直接索引全量列表，写压缩下标会落到别的集上
     * （真机：缓存页播第 3 集，在线详情选中第 17 集）。
     */
    private fun historyInfo(vod: VodInfo): VodInfo {
        val indexes = cacheSourceIndexes ?: return vod
        val sourceIndex = indexes.getOrNull(vod.playIndex) ?: return vod
        return vod.copy(playIndex = sourceIndex)
    }

    private fun startPlayback() {
        val vod = startVod ?: return
        startJob?.cancel()
        startJob = lifecycleScope.launch {
            // 先按入口带过来的这一集立刻起播，不等详情接口 —— 缓存入口断网也必须能播。
            val container = ensurePlayContainer()
            val sourceKey = startSourceKey.ifEmpty { vod.sourceKey.orEmpty() }
            EpisodeTotals.putFromVod(vod)
            HistoryWriter.writeEntry(
                sourceKey,
                historyInfo(vod),
                cacheEntry = entryKind == PlaybackEntryKind.Cache,
            )
            // ⚠️ 入口类型与选集顺序必须在 setData **之前**声明：
            // 复用已有内核时 setData 可能同步走到 goPlayUrl，那里就会触发路径提示；
            // 晚一步设置会让首次提示被判定成「非首集」而静默跳过（真机表现：在线入口播缓存不提示）。
            //
            // 本页是一次**新的播放入口判断**：控制器是进程级单例，必须先清掉上一次播放
            // （可能是别的入口 / 别的页面）留下的「当前是离线播放」标记，否则三条入口
            // 路线互相污染 —— 真机表现就是「缓存入口播过一次缓存后，从在线入口播缓存不提示」。
            // 由详情页小窗交接过来的是同一段播放（提示已经在详情页给过），不重置。
            if (!handoverFromDetail) container.scheduler.resetPlaybackPathPrompt()
            container.scheduler.setPlaybackEntry(
                entryKind,
                vod.sourceKey + "|" + vod.id + "|" + vod.playFlag,
            )
            container.scheduler.updateEpisodePlaylist(vm.playlist.value)
            container.setData(PlaybackSession(vod, sourceKey, false))
            syncPlaylistWithPlayback()
        }
    }

    /**
     * 详情页的播放信号：自动换源 / 换清晰度 / 历史续播后由 VM 触发。
     * 这里只处理「内容变了要重新 setData」，起播本身仍在容器内完成。
     */
    private fun watchPlaybackSignals() {
        lifecycleScope.launch {
            vm.playSignal.collect {
                val session = vm.preparePlaySession() ?: return@collect
                playContainer?.setData(session)
                scheduler().updateEpisodePlaylist(vm.playlist.value)
            }
        }
    }

    private fun scheduler() = ensurePlayContainer().scheduler

    private fun ensurePlayContainer(): PlayContainer {
        val existing = playContainer
        if (existing != null) return existing
        val created = PlayContainer(this)
        created.pageHostRef = this
        // 与在线播放一致：视频尺寸就绪后，非竖屏视频切横屏。
        created.videoSizeReadyListener = { portraitVideo ->
            if (!portraitVideo) {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
        playContainer = created
        setContentView(created)
        watchPlaybackSignals()
        return created
    }

    /** 选集列表跟随播放器当前集（切集后打开面板要落在正确的项上）。 */
    private fun syncPlaylistWithPlayback() {
        playlistJob?.cancel()
        playlistJob = lifecycleScope.launch {
            vm.playlist.collect { list ->
                if (list == null) return@collect
                scheduler().updateEpisodePlaylist(list)
                playContainer?.refreshEpisodeSheet()
            }
        }
    }

    /**
     * 播放参数（片头/片尾等）变化后写回历史。
     *
     * 与详情页同一条链路，只是这里没有 VM 的 `commitVodInfo`，直接按当前 vod 写。
     */
    private fun watchPlayerCfg() {
        playerCfgJob?.cancel()
        playerCfgJob = lifecycleScope.launch {
            ensurePlayContainer().scheduler.persistedPlayerCfg.collect { cfg ->
                val playing = playContainer?.scheduler?.vod() ?: return@collect
                if (cfg.isNullOrEmpty() || cfg == playing.playerCfg) return@collect
                val updated = playing.copy(playerCfg = cfg)
                HistoryWriter.writeEntry(
                    updated.sourceKey.orEmpty(),
                    historyInfo(updated),
                    cacheEntry = updated.offlineRecord,
                )
            }
        }
        watchSelection()
    }

    private fun watchSelection() {
        selectionJob?.cancel()
        selectionJob = lifecycleScope.launch {
            ensurePlayContainer().scheduler.selection.collect {
                val playing = playContainer?.scheduler?.vod() ?: return@collect
                val updated = playing.copy(
                    playNote = playing.seriesMap?.get(playing.playFlag)
                        ?.getOrNull(playing.playIndex)?.name.orEmpty(),
                )
                HistoryWriter.writeEntry(
                    updated.sourceKey.orEmpty(),
                    historyInfo(updated),
                    cacheEntry = updated.offlineRecord,
                )
                // 切集后的路径提示同样等「真正起播」那一刻（PlaybackController.goPlayUrl），
                // 这里只同步历史，避免在地址解析完成前把在线误判成最终路径。
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
    }

    override fun onPause() {
        playContainer?.hostPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        playContainer?.hostResume()
    }

    override fun onDestroy() {
        startJob?.cancel()
        playerCfgJob?.cancel()
        selectionJob?.cancel()
        playlistJob?.cancel()
        playContainer?.hostDestroy()
        playContainer = null
        vm.destroyEngine()
        super.onDestroy()
    }

    // ---- PageHost ----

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
        playContainer?.showEpisodeSheetFromHost()
    }

    /**
     * 选集面板数据。
     *
     * **唯一数据源是 `DetailViewModel`**：它在 `cacheModeOnly` 时用缓存条目构造
     * 仅缓存视图（集名取 `OfflineEpisode.episodeName`），非缓存模式用源站全量。
     * 播放页不再自己拼一份「压缩排列」的数据 —— 两套数据正是「列表和实际缓存对不上」的根源。
     */
    override fun episodeSheetState(): EpisodeSheetState? {
        val sheet = vm.buildEpisodeSheetState()
        if (sheet == null) {
            // 详情还没就绪（纯缓存入口首次打开）：用播放器自身内容兜底，保证面板不是空的。
            return cacheFallbackSheet()
        }
        return EpisodeSheetState(
            playlist = sheet.playlist,
            title = sheet.title,
            canSwitchToCache = sheet.canSwitchToCache,
            qualityOptions = sheet.qualityOptions,
            qualitySelected = sheet.qualitySelected,
            onSelectQuality = sheet.onSelectQuality,
            onToggleCacheMode = {
                // 切到「全部剧集」时按需联网；切回缓存是纯本地操作，立即生效。
                if (sheet.playlist.cacheMode) ensureOnlinePlaylist()
                vm.toggleEpisodeCacheMode()
                refreshSheetAfterModeChange()
            },
            loading = vm.playlistLoading.value,
            onSelect = { number -> switchToEpisode(number) },
        )
    }

    /** 详情未就绪时的兜底：直接列播放器的本地集。 */
    private fun cacheFallbackSheet(): EpisodeSheetState? {
        val playing = playContainer?.scheduler?.vod() ?: return null
        val list = playing.seriesMap?.get(playing.playFlag).orEmpty()
        if (list.isEmpty()) return null
        val title = playing.name?.takeIf { it.isNotEmpty() }
            ?.let { getString(R.string.detail_episodes_of, it) }
            ?: getString(R.string.detail_episodes)
        return EpisodeSheetState(
            playlist = EpisodePlaylist(
                items = list.mapIndexed { index, ep ->
                    EpisodeItem(name = ep.name, number = index, cached = true)
                },
                currentNumber = playing.playIndex.coerceAtLeast(0),
                cacheMode = true,
            ),
            title = title,
            canSwitchToCache = true,
            onToggleCacheMode = {
                ensureOnlinePlaylist()
                vm.toggleEpisodeCacheMode()
                refreshSheetAfterModeChange()
            },
            loading = vm.playlistLoading.value,
            onSelect = { number -> switchToEpisode(number) },
        )
    }

    /** 视图切换后立刻把新数据推给面板（不等下一次 collect）。 */
    private fun refreshSheetAfterModeChange() {
        playContainer?.scheduler?.updateEpisodePlaylist(vm.playlist.value)
        playContainer?.refreshEpisodeSheet()
    }

    /** 播放页内切集：改选集并起播，历史由 `watchSelection` 跟随。 */
    private fun switchToEpisode(number: Int) {
        val scheduler = playContainer?.scheduler ?: return
        val playing = scheduler.vod() ?: return
        val list = playing.seriesMap?.get(playing.playFlag) ?: return
        if (number < 0 || number >= list.size) return
        playContainer?.dismissEpisodeSheet()
        scheduler.updateSelection(playing.playFlag, number)
        scheduler.play(false)
    }

    override fun onPlaybackLinesExhausted(): Boolean = vm.startFallbackAfterLinesExhausted()

    private fun Intent.getSerializableExtraCompat(key: String): VodInfo? = try {
        @Suppress("DEPRECATION")
        getSerializableExtra(key) as? VodInfo
    } catch (th: Throwable) {
        AppLog.e("PlaybackActivity", "bad vod extra", th)
        null
    }
}
