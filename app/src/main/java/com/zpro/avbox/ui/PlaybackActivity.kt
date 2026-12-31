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
import com.zpro.avbox.event.UiChange
import com.zpro.avbox.event.UiEvents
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
import kotlinx.coroutines.flow.drop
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
        private const val EXTRA_PAYLOAD_ID = "payloadId"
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
                .putExtra(EXTRA_SOURCE_KEY, sourceKey.orEmpty())
                .putExtra(EXTRA_ENTRY, entry)
                .putExtra(EXTRA_CACHE_MODE, cacheMode)
                .putExtra(EXTRA_HANDOVER, handover)
            PlaybackHandoff.offer(vod)?.let { intent.putExtra(EXTRA_PAYLOAD_ID, it) }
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

    private var historyJob: Job? = null

    private var startVod: VodInfo? = null

    private var startSourceKey: String = ""

    private var entryKind: PlaybackEntryKind = PlaybackEntryKind.Online

    /** 上次由「策略」写进 `requestedOrientation` 的值；`Int.MIN_VALUE` = 还没设过。 */
    private var appliedPolicyOrientation: Int = Int.MIN_VALUE

    private var playlistJob: Job? = null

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
        startVod = PlaybackHandoff.resolve(intent.getStringExtra(EXTRA_PAYLOAD_ID))
            ?: readLegacyVodExtra(intent)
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
                // 只登记定位字段：缓存入口断网也要能播，不放「详情」这个前置条件。
                vm.bindOfflineTarget(
                    vodId = vod.id.orEmpty(),
                    sourceKey = startSourceKey,
                    title = vod.name.orEmpty(),
                    picture = vod.pic.orEmpty(),
                    playIndex = vod.playIndex,
                )
                // 起播后顺手在后台预热全量剧集详情：之后点「全部」直接本地切换，不用再等网络。
                vm.prefetchOnlinePlaylist()
                vm.setPlaylistListener { refreshSheetFromVm() }
                startPlayback()
                watchPlaybackStarted()
                watchPlayerCfg()
                watchEpisodeNameClean()
            }
            return
        }
        // 详情页的 ViewModel 也在这里装配：它负责全量剧集（切「全部」需要联网）、
        // 缓存标识、清晰度与「本线路播完自动换源」。
        //
        // 起播不放「详情就绪」这个前置条件：缓存入口由 `bindOfflineTarget` +
        // `prefetchOnlinePlaylist` 后台预热全量（断网也能播缓存），在线入口由
        // `initFromIntent` 正常拉一次；两边都保证点「全部」时可以直接本地切换。
        vm.initFromIntent(buildDetailIntent())
        vm.setEntryCacheMode(cacheMode)
        // 详情页/历史页已经把全量剧集交过来了（`EXTRA_VOD`）：直接装进 VM。
        // 否则详情请求回来之前，选集面板只能走离线兜底 → 默认显示成「缓存」列，
        // 点「全部」还会再拉一次详情（用户报：详情页明明已经加载过）。
        startVod?.let { vm.adoptPlaybackContent(it) }
        vm.prefetchOnlinePlaylist()
        vm.setPlaylistListener { refreshSheetFromVm() }
        startPlayback()
        watchPlaybackStarted()
        watchPlayerCfg()
        watchEpisodeNameClean()
    }

    /**
     * 「全部剧集」的加载状态机在 `DetailViewModel.loadOnlinePlaylist`：
     * 成功 → 换成源站全量；失败/超时 → 面板失败态 + 重试 / 切回缓存。
     *
     * 这里只负责把 `vodId/sourceKey` 交过去。调用是幂等的（加载中/已就绪时 VM 自行忽略，
     * 失败后再次调用即「重试」），所以失败态点「全部」也能重新加载。
     */
    private fun ensureOnlinePlaylist() {
        val vodId = startVod?.id.orEmpty()
        if (vodId.isEmpty()) return
        vm.loadOnlinePlaylist(vodId, startSourceKey.ifEmpty { startVod?.sourceKey.orEmpty() })
    }

    /** 面板/播放器跟随 VM 的最新列表（加载中、失败、成功三种状态都由 VM 推送）。 */
    private fun refreshSheetFromVm() {
        adoptOnlineContentWhenReady()
        playContainer?.scheduler?.updateEpisodePlaylist(vm.playlist.value)
        playContainer?.refreshEpisodeSheet()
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
     * 在真正起播后完成，不再单独写。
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
            // ⚠️ 历史不在这里写：此刻地址还没解析，失败/秒退也会留下记录。
            // 真正起播（进度推进满 1 秒）后由 [watchPlaybackStarted] 写。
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
            // playSignal 是 StateFlow：订阅时会立刻收到初始值 0，
            // 不能拿它再 setData 一次，否则会用 VM 里的旧集号覆盖 startVod 指定的起始集。
            vm.playSignal.drop(1).collect {
                val session = vm.preparePlaySession() ?: return@collect
                playContainer?.setData(session)
                scheduler().updateEpisodePlaylist(vm.playlist.value)
            }
        }
    }

    private fun scheduler() = ensurePlayContainer().scheduler

    /**
     * 播放页默认横屏（2026-12-12）。
     *
     * 基类的策略是「手机锁竖屏、大屏跟随设备」，那是页面浏览场景的口径；
     * 播放页是专门的视频页，进来就该是横屏，不该等视频尺寸就绪后才转 ——
     * 竖屏片源（短剧/竖版 MV）在旧实现下会一直停在竖屏，观感与播放器 UI 都不对。
     */
    override fun orientationPolicyValue(): Int = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

    /**
     * 策略生效前先记下「用户手动旋转」。
     *
     * 播放器旋转按钮（`PlayerActionsDelegate.onRotateClicked`）直接写 `requestedOrientation`，
     * 而基类的 `onConfigurationChanged` / `onResume` 都会回调 [applyOrientationPolicy] 复位方向。
     * `player/controller` 不允许依赖 `ui`，所以不能从那边通知本页「这是用户操作」——
     * 改为在这里比对：`requestedOrientation` 与「我们上次设的值」不同 ⇒ 一定是外部（用户）改的，
     * 记下来并直接返回，别覆盖掉用户的选择。
     */
    override fun applyOrientationPolicy() {
        val current = requestedOrientation
        if (appliedPolicyOrientation != Int.MIN_VALUE && current != appliedPolicyOrientation &&
            (current == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT ||
                current == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        ) {
            // 用户手动转过：保持现状，不再写 requestedOrientation。
            appliedPolicyOrientation = current
            return
        }
        val desired = orientationPolicyValue()
        if (appliedPolicyOrientation == desired) return
        appliedPolicyOrientation = desired
        requestedOrientation = desired
    }

    private fun ensurePlayContainer(): PlayContainer {
        val existing = playContainer
        if (existing != null) return existing
        val created = PlayContainer(this)
        created.pageHostRef = this
        // 方向由 [orientationPolicyValue] 统一决定（默认横屏），不再监听视频尺寸后二次覆盖：
        // 那会让竖屏片源被钉在竖屏，与「播放页默认横屏」的口径冲突。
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
                // 加载中 / 失败态的列表是「缓存快照占位」，推给播放器会污染连播顺序。
                if (vm.playlistLoading.value || vm.playlistLoadFailed.value) return@collect
                // 详情晚到（后台预热 / 切全部）时先把播放器内容换成源站全量，
                // 否则缓存列已按源站集号重建，播放器还是压缩排列的缓存列表，点集会错位。
                adoptOnlineContentWhenReady()
                scheduler().updateEpisodePlaylist(list)
                playContainer?.refreshEpisodeSheet()
            }
        }
    }

    /**
     * 净化开关变化后重刷播放器标题（顶栏「剧名 + 分辨率」里的剧名要跟着换）。
     *
     * 标题由 `PlayContainer.setPlayTitle()` 按开关现算，所以只需在开关变化时再调一次。
     */
    private fun watchEpisodeNameClean() {
        lifecycleScope.launch {
            vm.cleanEpoch.collect {
                playContainer?.refreshPlayTitle()
            }
        }
    }

    /**
     * 真正开始播放后写历史。
     *
     * `UiChange.PlaybackStarted` 由 `PlaybackProgress` 在进度实际推进 ≥1 秒后发出，
     * 与详情页「真正开始播这一集才算看过」同一口径；解析失败、没起播就退出时不会落库。
     * 切集后新一集起播也会再次触发，顺带刷新 `playNote` / 集号。
     */
    private fun watchPlaybackStarted() {
        historyJob?.cancel()
        historyJob = lifecycleScope.launch {
            UiEvents.changes.collect { change ->
                if (change is UiChange.PlaybackStarted) writeHistoryForStartedPlayback()
            }
        }
    }

    private fun writeHistoryForStartedPlayback() {
        val scheduler = playContainer?.scheduler ?: return
        val playing = scheduler.vod() ?: return
        if (!scheduler.isSameStartedContent()) return
        val episodeName = playing.seriesMap?.get(playing.playFlag)
            ?.getOrNull(playing.playIndex)?.name
        val updated = playing.copy(
            playNote = episodeName?.takeIf { it.isNotEmpty() } ?: playing.playNote.orEmpty(),
        )
        HistoryWriter.writeEntry(
            updated.sourceKey.orEmpty().ifEmpty { startSourceKey },
            historyInfo(updated),
            cacheEntry = entryKind == PlaybackEntryKind.Cache,
        )
    }

    /**
     * 播放参数（片头/片尾等）变化后写回历史。
     *
     * 与详情页同一条链路，只是这里没有 VM 的 `commitVodInfo`，直接按当前 vod 写。
     * StateFlow 订阅的首个当前值必须丢弃，且只认已真正起播的当前内容。
     */
    private fun watchPlayerCfg() {
        playerCfgJob?.cancel()
        playerCfgJob = lifecycleScope.launch {
            ensurePlayContainer().scheduler.persistedPlayerCfg.drop(1).collect { cfg ->
                val scheduler = playContainer?.scheduler ?: return@collect
                val playing = scheduler.vod() ?: return@collect
                if (!scheduler.isSameStartedContent()) return@collect
                if (cfg.isNullOrEmpty() || cfg == playing.playerCfg) return@collect
                val updated = playing.copy(playerCfg = cfg)
                HistoryWriter.writeEntry(
                    updated.sourceKey.orEmpty().ifEmpty { startSourceKey },
                    historyInfo(updated),
                    cacheEntry = updated.offlineRecord,
                )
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
        historyJob?.cancel()
        playlistJob?.cancel()
        // 解绑：VM 的生命周期比页面长（复用同一份详情状态），留着会把刷新打到已销毁的容器上。
        vm.setPlaylistListener(null)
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
            onSelectCacheMode = { toCache ->
                vm.selectCacheMode(toCache)
                if (!toCache) adoptOnlineContentWhenReady()
                refreshSheetFromVm()
            },
            loading = sheet.loading,
            loadFailed = sheet.loadFailed,
            onRetryLoad = { ensureOnlinePlaylist() },
            onSelect = { number -> switchToEpisode(number) },
        )
    }

    /** 详情未就绪时的兜底：直接列播放器当前的剧集。 */
    private fun cacheFallbackSheet(): EpisodeSheetState? {
        val playing = playContainer?.scheduler?.vod() ?: return null
        val list = playing.seriesMap?.get(playing.playFlag).orEmpty()
        if (list.isEmpty()) return null
        val title = playing.name?.takeIf { it.isNotEmpty() }
            ?.let { getString(R.string.detail_episodes_of, it) }
            ?: getString(R.string.detail_episodes)
        // ⚠️ 只有**缓存入口**起播时，播放器里的列表才是「整列都来自本地文件」的压缩排列；
        // 在线 / 历史入口拿到的是源站全量，只能按离线下完的集逐条打标。
        // 早先这里无条件 `cached = true` + `cacheMode = true`：详情还没回来的那几秒里，
        // 面板会先显示「缓存列 + 满屏缓存角标」（用户报「实际当前没有缓存」），
        // 等 VM 推来真实列表又整体翻回「全部」。
        val cacheEntry = entryKind == PlaybackEntryKind.Cache
        // 「全部剧集」也要给已缓存的集打标，与 VM 的全量视图同口径：按**源站集名**匹配
        // （`cachedEpisodeNamesOf` 取的是下载时另存的原名，倒序 / 压缩排列下集号不可靠）。
        // 缓存入口整列都是本地文件，直接全标。
        val cachedNames = if (cacheEntry) emptySet() else vm.cachedEpisodeNamesOf(playing.playFlag)
        return EpisodeSheetState(
            playlist = EpisodePlaylist(
                items = list.mapIndexed { index, ep ->
                    EpisodeItem(
                        name = ep.name,
                        number = index,
                        cached = cacheEntry || (ep.name != null && ep.name in cachedNames),
                    )
                },
                currentNumber = playing.playIndex.coerceAtLeast(0),
                cacheMode = cacheEntry,
            ),
            title = title,
            // 「全部 / 缓存」是否有意义取决于**真实**缓存：在线入口等详情时就已能问出来，
            // 这样切换芯片不会先冒出来、几秒后又消失。
            canSwitchToCache = cacheEntry || vm.hasAnyCachedEpisode(),
            onSelectCacheMode = { toCache ->
                vm.selectCacheMode(toCache)
                if (!toCache) adoptOnlineContentWhenReady()
                refreshSheetFromVm()
            },
            loading = vm.playlistLoading.value,
            loadFailed = vm.playlistLoadFailed.value,
            onRetryLoad = { ensureOnlinePlaylist() },
            onSelect = { number -> switchToEpisode(number) },
        )
    }

    /**
     * 详情已就绪时把播放器内容换成源站全量剧集。
     *
     * 只在详情确实到手、且列表不是加载/失败态时执行：失败的场景列表仍是缓存那份，
     * 拿它去折换算集号会把高亮和实际播放错位。
     * 缓存列也要换 —— 只要 `vodInfo` 有全量，VM 的缓存列表就是按**源站集号**建的，
     * 播放器内容如果还停在压缩排列（缓存入口起播的列表）点集就会错位。
     * 当前正在播的视频流不受影响（[PlaybackController.adoptContent] 只改列表不重解析）。
     */
    private fun adoptOnlineContentWhenReady() {
        val info = vm.vodUi.value?.info ?: return
        if (info.seriesMap.isNullOrEmpty()) return
        if (vm.playlistLoading.value || vm.playlistLoadFailed.value) return
        adoptOnlineContent(info)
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

    private fun readLegacyVodExtra(intent: Intent): VodInfo? = try {
        @Suppress("DEPRECATION")
        intent.getSerializableExtra(EXTRA_VOD) as? VodInfo
    } catch (th: Throwable) {
        AppLog.e("PlaybackActivity", "bad vod extra", th)
        null
    }
}
