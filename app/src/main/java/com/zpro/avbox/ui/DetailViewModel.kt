package com.zpro.avbox.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zpro.avbox.R
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.api.AppBootstrap
import com.zpro.avbox.event.UiChange
import com.zpro.avbox.event.UiEvents
import com.zpro.avbox.bean.AbsXml
import com.zpro.avbox.bean.EpisodeItem
import com.zpro.avbox.bean.EpisodePlaylist
import com.zpro.avbox.bean.Movie
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.offline.OfflineEpisodeOrder
import com.zpro.avbox.offline.OfflineNetwork
import com.zpro.avbox.offline.OfflineNotice
import com.zpro.avbox.offline.OfflinePlayback
import com.zpro.avbox.offline.OfflineTaskManager
import com.zpro.avbox.data.EpisodeTotals
import com.zpro.avbox.data.EpisodeMatcher
import com.zpro.avbox.data.EpisodeNameCleaner
import com.zpro.avbox.data.HistoryWriter
import com.zpro.avbox.data.VodFollow
import com.zpro.avbox.api.SearchSourcesState
import com.zpro.avbox.player.PlaybackService
import com.zpro.avbox.player.PlaybackSession
import com.zpro.avbox.player.state.EpisodeSheetState
import com.zpro.avbox.player.state.PlaybackEntryKind
import com.zpro.avbox.sourcedata.SourceViewModel
import com.zpro.avbox.util.AppContextHolder
import com.zpro.avbox.api.TmdbApi
import com.zpro.avbox.api.TmdbPoster
import com.zpro.avbox.bean.TmdbDetail
import com.zpro.avbox.bean.TmdbEpisode
import com.zpro.avbox.bean.TmdbPerson
import com.zpro.avbox.bean.TmdbPosterCache
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.KVKeys
import com.zpro.avbox.util.TmdbImages
import com.zpro.avbox.util.HistoryHelper
import com.zpro.avbox.util.SourceTitleMatch
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.LanguageManager
import com.zpro.avbox.sourcedata.Thunder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.zpro.avbox.ui.components.toVodInfo
class DetailViewModel : ViewModel(), TmdbPosterCache {

    val tmdbPosterStyleCode: StateFlow<Int> = TmdbImages.configEpoch
        .map { KV.get(KVKeys.TMDB_POSTER_STYLE, 0) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, KV.get(KVKeys.TMDB_POSTER_STYLE, 0))

    override fun tmdbCachedPoster(name: String?, year: Int, altName: String?): String? =
        TmdbPoster.cachedPoster(name, year, altName)

    /**
     * 同步取当前这部片的 TMDb 背景图地址（只读缓存，不发请求）。
     *
     * 供背景层在首帧就用「最终那张图」：真机上背景原先会先挂站点图、TMDb 图到了再替换，
     * 替换瞬间整层重挂（Crossfade + 取色重算）看起来就是闪一下。缓存命中时直接返回 TMDb 图，
     * 首帧定稿；未命中返回 null，调用方回落站点图（此时本来也没有更好的选择）。
     */
    fun cachedTmdbHeroImage(): String? {
        val info = vodInfo ?: return null
        val path = tmdbCachedPoster(info.name, info.year, info.en) ?: return null
        if (path.isEmpty()) return null
        return TmdbImages.backdropUrl(path)
    }

    /**
     * 预热背景图到 Coil 内存缓存。
     *
     * 背景层是 `AsyncImage`：URL 正确也不代表首帧有像素，解码完成前那一帧是空的，
     * 浅色主题下就是一闪白。预热后 `AsyncImage` 直接从内存缓存取，首帧即可有图。
     */
    private fun preloadHeroBackdrop(info: VodInfo) {
        val context = AppContextHolder.context() ?: return
        // 背景层与海报层是两张不同的图（backdrop / poster），都要预热：
        // 只预热一张时另一张仍会有「解码前空一帧」的闪。
        val backdropUrl = cachedTmdbHeroImage()
            ?: info.pic?.takeIf { it.isNotEmpty() }
        val posterUrl = tmdbCachedPoster(info.name, info.year, info.en)
            ?.takeIf { it.isNotEmpty() }
            ?.let { TmdbImages.fullPosterUrl(it) }
            ?: info.pic?.takeIf { it.isNotEmpty() }
        for (url in listOfNotNull(backdropUrl, posterUrl).distinct()) {
            try {
                val request = coil3.request.ImageRequest.Builder(context).data(url).build()
                coil3.SingletonImageLoader.get(context).enqueue(request)
            } catch (ignored: Throwable) {
            }
        }
    }

    private fun str(resId: Int, vararg args: Any): String {
        val context = AppContextHolder.context() ?: return ""
        return LanguageManager.localized(context).getString(resId, *args)
    }

    sealed interface PageState {
        data object Loading : PageState
        data class Empty(val msg: String? = null) : PageState
        data object Ready : PageState
    }

    data class SourceChip(val key: String, val name: String)

    /** 候选源的「有没有片源」探测结论。 */
    private enum class ProbeState { Probing, HasContent, NoContent }
    private val _pageState = MutableStateFlow<PageState>(PageState.Loading)
    val pageState = _pageState.asStateFlow()

    data class VodUiSnapshot(val rev: Int, val info: VodInfo)

    private val _vodUi = MutableStateFlow<VodUiSnapshot?>(null)
    val vodUi: StateFlow<VodUiSnapshot?> = _vodUi.asStateFlow()
    private val _fullScreen = MutableStateFlow(false)
    val fullScreen = _fullScreen.asStateFlow()
    private val _rotating = MutableStateFlow(false)
    val rotating: StateFlow<Boolean> = _rotating.asStateFlow()
    private val _enteringFullscreen = MutableStateFlow(false)
    val enteringFullscreen = _enteringFullscreen.asStateFlow()
    private val _exitingFullscreen = MutableStateFlow(false)
    val exitingFullscreen = _exitingFullscreen.asStateFlow()
    private val _playSignal = MutableStateFlow(0)
    val playSignal = _playSignal.asStateFlow()

    private val _playingVod = MutableStateFlow<VodInfo?>(null)

    /**
     * 引擎里当前正在播的、且属于本详情页的影片；null = 还没起播。
     *
     * 仅用于「小屏播放区是否该出现」，所以必须配合 [smallPlayerEnabled] 一起判断 ——
     * 在线入口点播放会直接进播放页，引擎里同样装着本片，但详情页不该出现小窗。
     */
    val playingVod = _playingVod.asStateFlow()

    private val _smallPlayerEnabled = MutableStateFlow(false)

    /**
     * 本页是否启用「小屏播放区」形态。
     *
     * 只有**历史记录入口**（详情页带 `autoPlay`）才会开启：那种场景要求进详情页就先小屏
     * 续播、点全屏进播放页、返回后小屏继续看。
     * 在线入口点播放是「直接进播放页」，返回详情页应回到大海报 Hero，不再出现小窗。
     */
    val smallPlayerEnabled = _smallPlayerEnabled.asStateFlow()

    /** 「打开统一播放页」信号（原先是详情页滑入全屏）。 */
    private val _openPlaybackPageSignal = MutableStateFlow(0)
    val openPlaybackPageSignal = _openPlaybackPageSignal.asStateFlow()
    private val _collected = MutableStateFlow(false)
    val collected = _collected.asStateFlow()
    private val _follow = MutableStateFlow<VodFollow?>(null)
    val follow = _follow.asStateFlow()

    private val _tmdbDetail = MutableStateFlow<TmdbDetail?>(null)
    val tmdbDetail = _tmdbDetail.asStateFlow()
    private val _tmdbLogoPath = MutableStateFlow<String?>(null)
    val tmdbLogoPath = _tmdbLogoPath.asStateFlow()
    private val _tmdbEpisodeMeta = MutableStateFlow<List<TmdbEpisode>?>(null)
    val tmdbEpisodeMeta = _tmdbEpisodeMeta.asStateFlow()
    private val _tmdbHeroImages = MutableStateFlow<TmdbImagesState?>(null)
    val tmdbHeroImages = _tmdbHeroImages.asStateFlow()
    private val _tmdbHeroBackdrops = MutableStateFlow<TmdbImagesState?>(null)
    val tmdbHeroBackdrops = _tmdbHeroBackdrops.asStateFlow()
    private val _tmdbPerson = MutableStateFlow<TmdbPersonState?>(null)
    val tmdbPerson = _tmdbPerson.asStateFlow()
    private val _tmdbPosterPath = MutableStateFlow<TmdbPosterPathState?>(null)
    val tmdbPosterPath = _tmdbPosterPath.asStateFlow()

    fun seasonHintFor(name: String?, flag: String?): Int? =
        TmdbApi.parseSeasonHint(name) ?: TmdbApi.parseSeasonHint(flag)

    fun ensureTmdbDetail(name: String?, altName: String?, year: Int) {
        if (name.isNullOrBlank()) {
            _tmdbDetail.value = null
            tmdbDetailKey = null
            return
        }
        val epoch = TmdbImages.configEpoch.value
        val key = listOf(name, altName, year, epoch)
        if (tmdbDetailKey == key) return
        tmdbDetailKey = key
        val cached = TmdbPoster.cachedDetail(name, year, altName)
        _tmdbDetail.value = cached
        if (cached == null) {
            viewModelScope.launch {
                val resolved = TmdbPoster.resolveDetail(name, year, altName)
                if (tmdbDetailKey == key) _tmdbDetail.value = resolved
            }
        }
    }

    fun ensureTmdbLogo(title: String?, altTitle: String?, year: Int) {
        if (title.isNullOrBlank()) {
            _tmdbLogoPath.value = null
            tmdbLogoKey = null
            return
        }
        val epoch = TmdbImages.configEpoch.value
        val key = listOf(title, altTitle, year, epoch)
        if (tmdbLogoKey == key) return
        tmdbLogoKey = key
        val cached = TmdbPoster.cachedLogo(title, year, altTitle)
        _tmdbLogoPath.value = cached
        if (cached == null) {
            viewModelScope.launch {
                val resolved = TmdbPoster.resolveLogo(title, year, altTitle)
                if (tmdbLogoKey == key) _tmdbLogoPath.value = resolved
            }
        }
    }

    fun ensureTmdbEpisodeMeta(
        name: String?,
        altName: String?,
        year: Int,
        episodeCount: Int,
        seasonHint: Int?,
        sourceOrder: List<Int>,
    ) {
        if (name.isNullOrBlank() || episodeCount <= 0) {
            _tmdbEpisodeMeta.value = null
            tmdbEpisodeMetaKey = null
            return
        }
        val epoch = TmdbImages.configEpoch.value
        val key = listOf(name, altName, year, episodeCount, seasonHint, sourceOrder, epoch)
        if (tmdbEpisodeMetaKey == key) return
        tmdbEpisodeMetaKey = key
        val cached = TmdbPoster.cachedEpisodeMeta(name, episodeCount, seasonHint, sourceOrder, altName)
        _tmdbEpisodeMeta.value = cached
        if (cached == null) {
            viewModelScope.launch {
                val resolved = TmdbPoster.resolveEpisodeMeta(
                    name, year, episodeCount, seasonHint, sourceOrder, altName,
                )
                if (tmdbEpisodeMetaKey == key) _tmdbEpisodeMeta.value = resolved
            }
        }
    }

    fun ensureTmdbHeroImages(title: String?, altTitle: String?, year: Int) {
        ensureTmdbImages(
            title, altTitle, year, _tmdbHeroImages,
            cached = { name, y, alt -> TmdbPoster.cachedImages(name, y, alt) },
            resolve = { name, y, alt -> TmdbPoster.resolveImages(name, y, alt) },
        )
    }

    fun ensureTmdbHeroBackdrops(title: String?, altTitle: String?, year: Int) {
        ensureTmdbImages(
            title, altTitle, year, _tmdbHeroBackdrops,
            cached = { name, y, alt -> TmdbPoster.cachedBackdrops(name, y, alt) },
            resolve = { name, y, alt -> TmdbPoster.resolveBackdrops(name, y, alt) },
        )
    }

    private fun ensureTmdbImages(
        title: String?,
        altTitle: String?,
        year: Int,
        target: MutableStateFlow<TmdbImagesState?>,
        cached: (String, Int, String?) -> List<String>?,
        resolve: suspend (String, Int, String?) -> List<String>,
    ) {
        if (title.isNullOrBlank()) {
            target.value = null
            return
        }
        val key = listOf(title, altTitle, year, TmdbImages.configEpoch.value)
        if (target.value?.key == key) return
        val cachedPaths = cached(title, year, altTitle)
        target.value = TmdbImagesState(key, cachedPaths)
        if (cachedPaths == null) {
            viewModelScope.launch {
                val resolved = resolve(title, year, altTitle)
                if (target.value?.key == key) target.value = TmdbImagesState(key, resolved)
            }
        }
    }

    fun ensureTmdbPerson(id: Int) {
        if (id <= 0) {
            _tmdbPerson.value = null
            return
        }
        val epoch = TmdbImages.configEpoch.value
        val existing = _tmdbPerson.value
        if (existing?.id == id && existing.epoch == epoch) return
        val cached = TmdbPoster.cachedPerson(id)
        _tmdbPerson.value = TmdbPersonState(id, epoch, cached, cached == null)
        if (cached == null) {
            viewModelScope.launch {
                val resolved = TmdbPoster.resolvePerson(id)
                val current = _tmdbPerson.value
                if (current?.id == id && current.epoch == epoch) {
                    _tmdbPerson.value = TmdbPersonState(id, epoch, resolved, false)
                }
            }
        }
    }

    data class TmdbImagesState(val key: List<Any?>, val paths: List<String>?)

    data class TmdbPersonState(val id: Int, val epoch: Int, val person: TmdbPerson?, val loading: Boolean)

    data class TmdbPosterPathState(val key: List<Any?>, val path: String?)

    fun ensureTmdbPosterPath(title: String?, altTitle: String?, year: Int) {
        val key = listOf(title, altTitle, year, TmdbImages.configEpoch.value)
        if (title.isNullOrBlank() || !TmdbImages.isActive()) {
            _tmdbPosterPath.value = TmdbPosterPathState(key, "")
            return
        }
        if (_tmdbPosterPath.value?.key == key) return
        // 先同步发布「已解析」状态再谈异步：
        // `cachedPoster` 命中时直接给出 path（可能是 ""，表示 TMDb 没这张图），
        // 界面据此立即决定「画海报」还是「回落站点图」，不会卡在 loading 分支上。
        // 未命中才置 "" 并异步解析——"" 也代表「已解析」，语义与 null（未开始）严格区分。
        val cached = TmdbPoster.cachedPoster(title, year, altTitle) ?: ""
        _tmdbPosterPath.value = TmdbPosterPathState(key, cached)
        if (cached.isEmpty()) {
            viewModelScope.launch {
                val resolved = TmdbPoster.resolvePoster(title, year, altTitle) ?: ""
                if (_tmdbPosterPath.value?.key == key) {
                    _tmdbPosterPath.value = TmdbPosterPathState(key, resolved)
                }
            }
        }
    }

    private var tmdbDetailKey: List<Any?>? = null
    private var tmdbLogoKey: List<Any?>? = null
    private var tmdbEpisodeMetaKey: List<Any?>? = null
    private val _qualityOptions = MutableStateFlow<List<String>>(emptyList())
    val qualityOptions = _qualityOptions.asStateFlow()
    private val _qualitySelected = MutableStateFlow(0)
    val qualitySelected = _qualitySelected.asStateFlow()
    private val _sourceChips = MutableStateFlow<List<SourceChip>>(emptyList())
    val sourceChips = _sourceChips.asStateFlow()
    private val _sourcesSearching = MutableStateFlow(false)
    val sourcesSearching = _sourcesSearching.asStateFlow()
    private val _episodeSheet = MutableStateFlow(false)
    val episodeSheet = _episodeSheet.asStateFlow()
    private val _offlineSheet = MutableStateFlow(false)
    val offlineSheet = _offlineSheet.asStateFlow()
    private val _offlineNotice = MutableStateFlow(false)
    val offlineNotice = _offlineNotice.asStateFlow()
    private val _offlineCachedIndices = MutableStateFlow<Set<Int>>(emptySet())

    /**
     * 当前线路已缓存完成的集号（源站集号）。
     *
     * 两个消费方：下载弹层（已缓存集置灰不可选）、选集面板（给每集打缓存标识）。
     */
    val offlineCachedIndices = _offlineCachedIndices.asStateFlow()
    private val _offlineQueuedIndices = MutableStateFlow<Set<Int>>(emptySet())

    /**
     * 当前线路「已加入下载任务、尚未完成」的集号（源站集号）。
     *
     * 只给下载弹层用：这些集的任务已在队列里（等待 / 解析 / 下载中 / 暂停 / 失败），
     * 再勾选一次只会把已有任务重置回等待态，所以与已缓存集一样置灰不可选。
     * 已完成的集在 [offlineCachedIndices] 里，两者由弹层取并集。
     */
    val offlineQueuedIndices = _offlineQueuedIndices.asStateFlow()

    /**
     * 选集面板是否只看缓存集。
     *
     * 初始值跟随入口：从缓存入口进来为 true、从在线入口为 false（需求 4 / 5），
     * 面板里的「全部 / 缓存」可随时覆盖。对外只经 [playlist]`.cacheMode` 暴露。
     */
    private var cacheModeOnly = false

    /**
     * 切「全部」之前的仅缓存列表快照。
     *
     * 拉全量会把 `vodInfo` 清空重来；失败后 `vodInfo` 为 null，缓存视图也拼不出列表 ——
     * 而需求要求「失败态仍能切回缓存列表」，所以进全量前先留一份，切回缓存时还原。
     */
    private var cachePlaylistSnapshot: EpisodePlaylist? = null

    /**
     * 缓存入口的当前播放集下标（压缩缓存排列里的位置，对应 `buildVodFromCache` 的 `playIndex`）。
     *
     * 详情预热回来之前 `vodInfo == null`，离线兜底列表没有 `info.playIndex` 可用，
     * 高亮/初始滚动只能靠它；切集时由播放器的 selection 同步更新（见 [syncPlayingVodInfo]）。
     */
    private var offlinePlayIndex = 0

    private val _playlist = MutableStateFlow<EpisodePlaylist?>(null)

    /** 选集面板的数据（展示顺序 + 缓存标识）。 */
    val playlist = _playlist.asStateFlow()
    private val _toastEvent = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val toastEvent: SharedFlow<String> = _toastEvent.asSharedFlow()

    private val _finishEvent = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val finishEvent: SharedFlow<Unit> = _finishEvent.asSharedFlow()

    /** 详情失败、但有本地缓存可播：投给 UI 层去起播放页（VM 不能自己 startActivity，见 [playCacheIfAvailable]）。 */
    class CachePlayRequest(val groupKey: String, val episodeIndex: Int)

    private val _cachePlayEvent = MutableSharedFlow<CachePlayRequest>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val cachePlayEvent: SharedFlow<CachePlayRequest> = _cachePlayEvent.asSharedFlow()

    private val playbackCommandChannel = Channel<PlaybackCommand>(Channel.BUFFERED)
    val playbackCommands: Flow<PlaybackCommand> = playbackCommandChannel.receiveAsFlow()

    var vodInfo: VodInfo? = null; private set
    var vodId = ""; private set
    var sourceKey = ""; private set
    var firstsourceKey = ""; private set

    /** 当前片名：详情未就绪（空态）时也要能显示，供缺省页的「搜索」入口用。 */
    val currentTitle: String
        get() = (vodInfo?.name?.takeIf { it.isNotBlank() } ?: vodName).trim()

    private var manualLineSwitchPending = false

    private var manualLineSwitchTargetIndex = -1

    private var vodName = ""
    private var vodPicture = ""
    private var fromCollect = false

    /** 历史入口：详情就绪后直接起播（小屏），不弹全屏。 */
    private var autoPlayPending = false

    /**
     * 播放页入参明确指定的起始集（`sourceKey` 无关，只锁线路/集号）。
     *
     * 历史记录要等真正起播后才写，所以播放页内的 VM 在详情回来时读到的历史
     * 可能仍是上一次的集号；这里记住入参集号，历史回填时不能把它盖掉。
     */
    private var pinnedPlaySelection: Pair<String?, Int>? = null

    /**
     * 历史入口带进来的「上次看到哪一集」。
     *
     * 历史记录可能来自**另一条线路**（例如当初在缓存条目上播的），拿 `sourceKey+vodId`
     * 去查接口返回的详情时，`playFlag` 未必存在，此时 `playIndex` 直接套用会落到第 0 集。
     * 这份快照用于在详情就绪后按「集名」把集号折算到当前线路。
     */
    private var resumeFromHistory = false

    /** 历史记录里「上次那一集」的集名（跨线路折算集号用）。 */
    private var historyResumeEpisode: String? = null

    val pendingPicture: String get() = vodPicture

    private val sourceViewModel = SourceViewModel()
    private val navStack = DetailNavStack()
    private var searchJob: Job? = null
    private var detailBuildToken = 0

    private var detailRequestToken = 0

    private var detailRetryTarget: String? = null
    private var detailRetryJob: Job? = null
    private var retryBootstrapJob: Job? = null
    private var cacheFallbackJob: Job? = null

    private val fallbackCandidates = ArrayList<Movie.Video>()
    private val candidateKeys = HashSet<String>()
    private val triedKeys = HashSet<String>()
    private val usedSourceKeys = HashSet<String>()
    private val semaphore = Semaphore(SOURCE_SEARCH_CONCURRENCY)
    private val pendingSearchDone = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    /**
     * 候选源的片源探测结论，键 = `源key|片id`。
     *
     * 搜索结果只证明「这个源搜到了同名条目」，**不证明点进去有可播片源**：
     * 源站下架、线路被清空、条目改成占位都会让详情返回空。
     * 面板要与「搜索页的结果」一致（都是真能看的），所以入池的候选先做一次静默探测，
     * 只有 [ProbeState.HasContent] 才会出现在面板里。
     */
    private val probeStates = ConcurrentHashMap<String, ProbeState>()

    /** 候选源探测专用的协程域（页面销毁时整体取消，不拖住 VM）。 */
    private var probeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * 探测并发上限。
     *
     * 设为 1（串行）是**成本考虑**：每个探测都是一次真实详情请求，
     * 十几个候选同时打出去会挤占主详情的连接、也让面板结论来得很乱。
     * 串行后同一时刻只有一个探测在飞，结论按顺序逐条补进面板。
     */
    private val probeLimiter = Semaphore(1)

    /**
     * 切换源期间临时抑制 [publishSourceChips]。
     *
     * 换源流程里 `resetEngineState` 会在 `sourceKey` 尚未切换时发布一次面板
     *（旧源被当成当前源剔除），紧接着切换完成后再发布一次 ——
     * 同一次点击里 chips 变两次，下拉面板的选项列表就重排两次，视觉上会跳。
     * 置位后只保留切换完成后的那一次发布。
     */
    private var suppressChipPublish = false
    private var fallbackKeepCurrentDetail = false
    private var fallbackLoadingCandidate = false
    private var fallbackActive = false
    private var fallbackAutoSwitch = false
    private var fallbackEpisode: VodInfo.VodSeries? = null
    private var fallbackEpisodeIndex = -1
    private var detailTimeoutScheduled = false
    private var detailTimeoutJob: Job? = null

    private class SwitchSnapshot(
        val vodInfo: VodInfo,
        val vodId: String,
        val sourceKey: String,
        val firstsourceKey: String,
        val vodName: String,
        val vodPicture: String,
        val wasPlaying: Boolean,
    )

    private var switchSnapshot: SwitchSnapshot? = null

    private var searchToken = 0
    private var searchTitle = ""

    /**
     * 候选源片源探测用的独立 token 段。
     *
     * 与 [detailRequestToken] 分开，是为了让探测响应**不会**被
     * `DetailResponseGuard.isCurrent` 当成当前详情的应答渲染到页面上。
     * 取值从负数开始，与主详情 token（正数自增）天然不撞。
     */
    private var detailProbeToken = -1

    /** 探测结果的回调表：token → 收到结果时执行。 */
    private val probeCallbacks = ConcurrentHashMap<Int, (VodInfo?) -> Unit>()

    /**
     * 探测专用实例，**不与主详情共用通道**。
     *
     * `detailResult` 是 `replay = 1` 的 SharedFlow：主详情和探测同时往里投递时，
     * 后一个会顶掉前一个，探测的响应就永远收不到（真机实测：请求拿到了 100KB+ 的完整
     * body，探测却 8 秒超时判成「没有片源」，换源面板只剩当前源）。
     * 用独立实例后探测有自己的 `detailResult`，两边互不干扰。
     */
    private val probeCaller = SourceViewModel()

    init {
        viewModelScope.launch {
            // 探测走**独立实例**的通道：`detailResult` 是 replay=1 的 SharedFlow，
            // 与主详情共用时后投递的会顶掉前一个，探测响应因此永远收不到。
            probeCaller.detailResult.flow.collect { data ->
                val token = data?.detailToken ?: return@collect
                if (token >= 0) return@collect
                val info = data?.movie?.videoList?.firstOrNull()?.let { VodInfo.fromVideo(it) }
                val hasCb = probeCallbacks.containsKey(token)
                AppLog.i(
                    "echo-detail-probe-recv token=$token cb=$hasCb" +
                        " videos=${data?.movie?.videoList?.size ?: -1}" +
                        " series=${info?.seriesMap?.size ?: -1}",
                )
                probeCallbacks.remove(token)?.invoke(info)
            }
        }
        viewModelScope.launch {
            sourceViewModel.detailResult.flow.collect { data ->
                if (DetailResponseGuard.isCurrent(detailRequestToken, data?.detailToken)) onDetailResult(data)
            }
        }
        viewModelScope.launch {
            sourceViewModel.searchResult.flow.collect { onSearchResult(it) }
        }
        observeUiEvents()
        observeEngineState()
        observeOfflineRepository()
        // 选集顺序（倒序 / 缓存自定义顺序 / 全部视图）变了就推给播放器：
        // 自动连播与「下一集」都按这份顺序走，不能等用户打开选集面板才生效。
        viewModelScope.launch {
            _playlist.collect { list ->
                if (list == null) return@collect
                PlaybackService.peek()?.controller()?.updateEpisodePlaylist(list)
            }
        }
    }

    private var engineStateJob: Job? = null

    private fun observeEngineState() {
        if (engineStateJob?.isActive == true) return
        engineStateJob = viewModelScope.launch {
            while (isActive) {
                val engine = PlaybackService.peek()
                val controller = engine?.controller()
                if (engine == null || controller == null) {
                    delay(250)
                    continue
                }
                val subscriptions = launch {
                    launch {
                        controller.selection.collect {
                            val playing = controller.vod() ?: return@collect
                            syncPlayingVodInfo(playing)
                        }
                    }
                    launch {
                        controller.quality.collect { result ->
                            val playing = controller.vod() ?: return@collect
                            val info = vodInfo ?: return@collect
                            // 只按 id 判定（sourceKey 在跨源/缓存场景下不可靠，见 syncPlayingVodInfo）。
                            if (playing.id != info.id) return@collect
                            updateQualityOptions(result)
                        }
                    }
                    launch {
                        // StateFlow 订阅会立刻收到当前值：必须丢掉首帧，并确认这段内容真的起播了，
                        // 否则引擎残留的上一次会话会让「只打开详情页」也写入历史。
                        controller.persistedPlayerCfg.drop(1).collect { cfg ->
                            val playing = controller.vod() ?: return@collect
                            val info = vodInfo ?: return@collect
                            if (playing.id != info.id) return@collect
                            if (!controller.isSameStartedContent() || !controller.isPlaybackStarted()) return@collect
                            if (cfg != null && info.playerCfg != cfg) {
                                commitVodInfo(info.copy(playerCfg = cfg))
                                updateHistoryIfExists()
                            }
                        }
                    }
                }
                while (isActive && PlaybackService.peek() === engine) delay(500)
                subscriptions.cancel()
            }
        }
    }

    fun initFromIntent(intent: Intent?) {
        if (vodId.isNotEmpty()) return
        val target = parseTarget(intent) ?: return
        navStack.push(target)
        applyTarget(target)
    }

    /**
     * 只登记「是哪一部片」，**不联网**（缓存入口用）。
     *
     * 缓存入口起播完全靠本地条目：此时不能调 [initFromIntent]，否则进页就发一次详情请求，
     * 断网时它必然失败并把 `vodInfo` 清成 null；而「全部剧集」的懒加载又依赖
     * `vodId` 已有值。所以这里只填定位字段，真正的详情等用户点「全部」再拉。
     * @param playIndex 当前播放集在**压缩缓存排列**里的位置（缓存入口的 `vod.playIndex`），
     *        详情还没预热回来时用于高亮离线兜底列表里的当前集。
     */
    fun bindOfflineTarget(
        vodId: String,
        sourceKey: String,
        title: String,
        picture: String,
        playIndex: Int = 0,
    ) {
        if (vodId.isEmpty()) return
        if (this.vodId.isNotEmpty()) return
        this.vodId = vodId
        this.sourceKey = sourceKey
        firstsourceKey = sourceKey
        vodName = title
        vodPicture = picture
        this.offlinePlayIndex = playIndex.coerceAtLeast(0)
        cacheModeOnly = true
        _pageState.value = PageState.Loading
        AppLog.i("echo-cache-bind key=$sourceKey id=$vodId")
        rebuildPlaylist()
    }

    /**
     * 播放页接手详情页**已经加载好**的内容（播放页入参里的完整 `VodInfo`）。
     *
     * 播放页是独立 Activity + 独立 VM，早先进页只传 id / sourceKey：入参里本来就有全量
     * 剧集，却要等详情接口再回来一次。这段空窗里 `rebuildPlaylist()` 只能走离线兜底，
     * 于是「选集」面板会被默认打到「缓存」列；用户点「全部」还会因为 `vodInfo` 为空
     * 再拉一次详情（报障：详情页明明已经加载过了）。
     *
     * 这里直接把内容装进 VM。`initFromIntent()` 触发的后台详情刷新**照常进行**
     * （换源候选、清晰度选项都依赖它），回来后按原逻辑覆盖。
     */
    fun adoptPlaybackContent(info: VodInfo) {
        if (info.seriesMap.isNullOrEmpty()) return
        val current = vodInfo
        if (current?.seriesMap.isNullOrEmpty()) {
            // publishVodInfo 会刷新离线索引并重建选集列表（见 observeOfflineIndices）。
            publishVodInfo(info)
        } else if (current!!.playFlag != info.playFlag || current.playIndex != info.playIndex) {
            // 快照缓存可能停在上一集：播放页入参带了明确起始集时以它为准，
            // 否则后续 playSignal / 选集面板都会把起始集拉回旧值。
            commitVodInfo(
                current.copy(
                    playFlag = info.playFlag,
                    playIndex = info.playIndex,
                    playNote = info.playNote,
                    playerCfg = info.playerCfg.ifEmpty { current.playerCfg },
                ),
            )
        }
        pinnedPlaySelection = info.playFlag to info.playIndex
    }

    fun pushTargetFromIntent(intent: Intent?) {
        val target = parseTarget(intent) ?: return
        if (!navStack.push(target)) return
        applyTarget(target)
    }

    fun backToPreviousTarget(): Boolean {
        val previous = navStack.pop() ?: return false
        applyTarget(previous)
        return true
    }

    private fun parseTarget(intent: Intent?): DetailNavStack.Target? {
        val bundle = intent?.extras ?: return null
        return DetailNavStack.Target(
            vodId = bundle.getString("id", "").orEmpty(),
            sourceKey = bundle.getString("sourceKey", "").orEmpty(),
            title = bundle.getString("title", "").orEmpty(),
            picture = bundle.getString("picture", "").orEmpty(),
            fromCollect = bundle.getBoolean("collect", false),
            entryOffline = bundle.getBoolean("entryOffline", false),
            autoPlay = bundle.getBoolean("autoPlay", false),
        )
    }

    private fun applyTarget(target: DetailNavStack.Target) {
        cancelInFlightContent()
        // 先问缓存再重置：`resetContentState()` 会把 pageState 打回 Loading 并清空 vodInfo，
        // 若在它之后才判断命中，界面照样会闪一帧骨架屏。
        val cached = sourceViewModel.hasCachedDetail(target.sourceKey, target.vodId)
        resetContentState(skipLoading = cached)
        sendCommand(PlaybackCommand.StopForContentSwitch)
        sendCommand(PlaybackCommand.SetEpisodeSheetOpen(false))
        fromCollect = target.fromCollect
        vodName = target.title
        vodPicture = target.picture
        // 需求 4 / 5：选集列表默认视图跟随入口 —— 缓存入口默认只看缓存集，在线入口默认全部。
        cacheModeOnly = target.entryOffline
        autoPlayPending = target.autoPlay
        resumeFromHistory = target.autoPlay
        historyResumeEpisode = null
        pinnedPlaySelection = null
        // 只有历史入口（autoPlay）才启用小屏播放区：在线入口点播放是「直接进播放页」，
        // 回来后应回到大海报 Hero，不该出现小窗。
        _smallPlayerEnabled.value = target.autoPlay
        // 首帧快照：重复进入时直接用上一轮渲染完成的数据，做到「不闪、不等」。
        // 必须放在 loadDetail 之前——loadDetail 会发请求，而请求回来前界面就该是完整的。
        val snapshot = DetailSnapshotCache.getEntry(target.sourceKey, target.vodId)
        if (snapshot != null) {
            publishVodInfo(snapshot.info)
            sourceKey = snapshot.info.sourceKey ?: sourceKey
            searchTitle = snapshot.info.name.orEmpty().trim()
            resetEngineState(keepChips = true)
            _pageState.value = PageState.Ready
            bumpRevision()
            // 取色也一并恢复：背景层用它着色，缺了就会先显示系统 surface 色再切过来，
            // 表现为「信息背景层闪白一下」。写进 HomeBackdrop 进程缓存后，
            // DetailScreen 首帧就能直接算对 colorScheme。
            val pic = snapshot.info.pic
            if (snapshot.seedArgb != null && !pic.isNullOrEmpty()) {
                com.zpro.avbox.ui.components.HomeBackdrop.put(pic, snapshot.seedArgb)
            }
            // 预热背景图：把「最终要显示的那张图」提前塞进 Coil 内存缓存。
            // 背景层是 AsyncImage，哪怕 URL 首帧就正确，解码完成前仍会空一帧 ——
            // 这就是「还有一点点闪」的来源。预热后同步命中内存缓存，首帧即可出图。
            preloadHeroBackdrop(snapshot.info)
            AppLog.i(
                "echo-detail-snapshot: hit key=${target.sourceKey} id=${target.vodId}" +
                    " flag=${snapshot.info.playFlag} seed=${snapshot.seedArgb}",
            )
        }
        loadDetail(target.vodId, target.sourceKey)
        AppLog.i("echo-detail-open collect=$fromCollect key=$sourceKey id=$vodId entry=${if (target.entryOffline) "cache" else "online"} autoPlay=${target.autoPlay}")
        if (vodName.isNotEmpty()) startSourceSearch()
    }

    private fun cancelInFlightContent() {
        searchJob?.cancel()
        searchJob = null
        pendingSearchDone.values.forEach { it.complete(Unit) }
        pendingSearchDone.clear()
        cancelDetailTimeout()
        searchToken = SEARCH_SEQ.incrementAndGet()
        // 换了片：上一部片的候选源探测结论不能复用（是否「有片源」是逐片判断的）。
        // 中止在飞的探测，避免它们的结论写进新片的面板。
        probeScope.cancel()
        probeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        probeStates.clear()
        probeCallbacks.clear()
    }

    private fun resetContentState(skipLoading: Boolean = false) {
        publishVodInfo(null)
        switchSnapshot = null
        firstsourceKey = ""
        searchTitle = ""
        manualLineSwitchPending = false
        _collected.value = false
        _follow.value = null
        _sourcesSearching.value = false
        _qualityOptions.value = emptyList()
        _qualitySelected.value = 0
        _episodeSheet.value = false
        // 命中详情缓存时不置 Loading：解析是即时的，置 Loading 会先渲染一帧骨架屏。
        // 此时内容层仍为空（vodInfo 已置 null），解析结果会在同一帧或下一帧填上。
        if (!skipLoading) _pageState.value = PageState.Loading
        fallbackEpisode = null
        fallbackEpisodeIndex = -1
        usedSourceKeys.clear()
        detailRetryTarget = null
        offlinePlayIndex = 0
        resetEngineState(keepChips = false)
    }

    /**
     * 当前状态下能不能打开播放页；返回 null = 可以，否则是要提示给用户的拒绝原因。
     *
     * 与原来「进全屏」用的是同一套门禁（[DetailFullScreenGate]），语义只是从
     * 「滑入详情页全屏」变成「打开统一播放页」。
     */
    fun playbackRefusalReason(): String? = DetailFullScreenGate.refusalReason(
        _pageState.value,
        loadingText = { str(R.string.detail_content_not_ready) },
        emptyText = { str(R.string.detail_empty_source) },
    )

    fun onFullScreenToggleRequested(requested: Boolean, facts: DetailPlaybackFacts) {
        if (requested) {
            // 详情页已经没有自己的全屏态：进「全屏」就是打开统一播放页。
            // 门禁与提示在 DetailActivity.openPlaybackPage() 里统一处理，避免两处判断分叉。
            _openPlaybackPageSignal.value += 1
            return
        }
        val next = DetailFullScreenSlide.exit(slideState()) ?: return
        applySlideState(next)
        Thunder.cancelPendingParse()
        _rotating.value = DetailPlaybackCommands.exitFullScreenState(facts).second
    }

    fun settleRotation() {
        if (!_rotating.value) return
        _rotating.value = false
    }

    fun bumpRevision() {
        _vodUi.update { it?.copy(rev = it.rev + 1) }
    }

    private fun commitVodInfo(info: VodInfo) {
        val lineChanged = info.playFlag != vodInfo?.playFlag || info.id != vodInfo?.id
        val selectionChanged = info.playIndex != vodInfo?.playIndex
        // 倒序 / 缓存视图都会改变播放顺序，必须一起触发重建，
        // 否则「切完倒序后自动连播」仍用旧顺序（真机表现：连播方向没变）。
        val orderChanged = info.reverseSort != vodInfo?.reverseSort
        vodInfo = info
        _vodUi.update { it?.copy(info = info, rev = it.rev + 1) }
        if (lineChanged) {
            _offlineCachedIndices.value = emptySet()
            _offlineQueuedIndices.value = emptySet()
            observeOfflineIndices()
        } else if (selectionChanged) {
            // 只是换了集号、顺序没变 ⇒ 不要整条重建：几百集时重建要重新净化一遍集名，
            // 「点某一集」就会卡一下。这里只改当前集号（顺序类输入都没动）。
            val current = _playlist.value
            if (current != null) {
                _playlist.value = current.copy(currentNumber = info.playIndex.coerceAtLeast(0))
            } else {
                rebuildPlaylist()
            }
        } else if (orderChanged) {
            rebuildPlaylist()
        }
    }

    private fun publishVodInfo(info: VodInfo?) {
        vodInfo = info
        _vodUi.value = info?.let { VodUiSnapshot(0, it) }
        _offlineCachedIndices.value = emptySet()
        _offlineQueuedIndices.value = emptySet()
        observeOfflineIndices()
    }
    /**
     * 记录当前这部片的海报取色结果，并补写进首帧快照。
     *
     * 快照本身在前面的渲染流程里已经写好了，但那时取色还没算完（要从海报位图里采样）。
     * 取色到位后由 [DetailScreen] 调这里补进去，下次重复进入时首帧背景色就是对的，
     * 不需要「先系统色、再切主题色」——那一步在真机上表现为信息背景层闪白一下。
     */
    fun rememberBackdropSeed(seedArgb: Int?) {
        if (seedArgb == null) return
        val info = vodInfo ?: return
        DetailSnapshotCache.put(sourceKey, vodId, info, seedArgb)
    }

    internal fun onPlayRequested(entry: DetailPlaybackEntry) {
        val list = vodInfo?.seriesMap?.get(vodInfo?.playFlag)
        if (list.isNullOrEmpty()) {
            _toastEvent.tryEmit(str(R.string.detail_no_playable_content))
            return
        }
        applyPlaybackEntry(entry)
    }

    internal fun applyPlaybackEntry(entry: DetailPlaybackEntry, resumable: Boolean = false) {
        val plan = DetailPlaybackPolicy.plan(entry, resumable)
        if (plan.enterFullScreen) {
            // 全屏播放交给统一播放页，详情页不再自己滑入全屏。
            _openPlaybackPageSignal.value += 1
            return
        }
        if (plan.startPlayback) _playSignal.value += 1
    }

    fun onEntrySlideFinished() {
        val next = DetailFullScreenSlide.entryFinished(slideState()) ?: return
        applySlideState(next)
    }

    fun onExitSlideFinished() {
        applySlideState(DetailFullScreenSlide.exitFinished(slideState()))
    }

    fun cancelEntrySlide() {
        val next = DetailFullScreenSlide.cancelEntry(slideState()) ?: return
        applySlideState(next)
    }

    private fun slideState() = DetailFullScreenSlideState(
        fullScreen = _fullScreen.value,
        entering = _enteringFullscreen.value,
        exiting = _exitingFullscreen.value,
    )

    private fun applySlideState(state: DetailFullScreenSlideState) {
        _fullScreen.value = state.fullScreen
        _enteringFullscreen.value = state.entering
        _exitingFullscreen.value = state.exiting
    }

    private fun consumeManualLineSwitch(): Boolean {
        val pending = manualLineSwitchPending
        manualLineSwitchPending = false
        return pending
    }

    fun showEpisodeSheet() {
        // 只置状态。真正「打开面板」由 `DetailActivity.showEpisodeSheet()` 统一入口完成
        // （容器在就直接在容器上开）。以前这里还会再发一次命令，于是两条路径都开面板，
        // 表现为「取消后又会弹一次」。
        rebuildPlaylist()
        _episodeSheet.value = true
    }

    fun dismissEpisodeSheet() {
        _episodeSheet.value = false
        sendCommand(PlaybackCommand.SetEpisodeSheetOpen(false))
    }

    /**
     * 静默清掉兜底面板的打开标记（**不发命令**）。
     *
     * 未起播时面板由详情页本地渲染（见 `DetailEpisodeSheetFallback`），起播后渲染点
     * 换成容器里的 `PlayerOverlay`。若不清位，等容器被释放（离开播放页等）会突然
     * 冒出一个没人点过的面板；而发 `SetEpisodeSheetOpen(false)` 又会把容器里刚打开的
     * 面板误关，所以这里只清状态。
     */
    fun clearEpisodeSheetFlag() {
        _episodeSheet.value = false
    }

    /**
     * 构造选集面板状态（供 `PlayContainer` 打开面板时拉取）。
     *
     * 面板由 `PlayerOverlay` 统一渲染，只认 `PlayerUiState`，所以这里把数据与回调一起交出去。
     * 返回 null 表示当前没有可展示的选集。
     */
    fun buildEpisodeSheetState(): EpisodeSheetState? {
        rebuildPlaylist()
        val loading = _playlistLoading.value
        val failed = _playlistLoadFailed.value
        val list = _playlist.value
        // ⚠️ 加载中 / 失败时列表可能是空的，但**必须照样返回状态**：
        // 早先这里是 `?: return null` / `isEmpty() return null`，于是断网切「全部」后
        // `PlayContainer.refreshEpisodeSheet()` 拿不到 sheet ⇒ 面板不刷新，
        // 永远停在旧的 loading 上，失败态根本推不进去（2026-12-12 用户报障）。
        if (!loading && !failed && (list == null || list.items.isEmpty())) return null
        // 失败态下标在「全部」：展示的是源站全量，缓存标识与集号都按全量口径。
        val cacheMode = list?.cacheMode ?: cacheModeOnly
        return EpisodeSheetState(
            playlist = list ?: EpisodePlaylist(items = emptyList(), currentNumber = -1, cacheMode = cacheMode),
            title = episodeSheetTitle(),
            canSwitchToCache = hasAnyCachedEpisode(),
            qualityOptions = _qualityOptions.value,
            qualitySelected = _qualitySelected.value,
            onSelectQuality = { position -> switchQuality(position) },
            onSelectCacheMode = { toCache -> selectCacheMode(toCache) },
            loading = loading,
            loadFailed = failed,
            onRetryLoad = { loadOnlinePlaylist(vodId, sourceKey) },
            // 详情页里的选集面板：点了就**在本页小屏里切集**，不是再开一次播放页。
            onSelect = { number -> playEpisodeNow(number) },
        )
    }

    /**
     * 面板 chip 的统一入口：切视图 + 必要时联网。
     *
     * 切到「全部」时若还没拉到过全量就发起请求（失败过也可以再点一次 = 重试）；
     * 切回「缓存」是纯本地操作，立即生效 —— 断网失败态下这就是唯一的出口。
     * 加载还在路上时切回「缓存」= 放弃这轮等待：取消协程等结果，缓存列表立刻可见。
     */
    fun selectCacheMode(toCache: Boolean) {
        if (toCache) cancelPlaylistLoad()
        // 只走一次视图切换：`setEpisodeCacheMode` 已经负责重建/还原，
        // 这里再 `rebuildPlaylist()` 会把刚还原的快照又冲掉。
        setEpisodeCacheMode(toCache)
        if (!toCache) loadOnlinePlaylist(vodId, sourceKey)
        publishPlaylistChanged()
    }

    /**
     * 放弃进行中的「全部剧集」加载（用户切回缓存列时）。
     *
     * 只取消等待、**不复位**底层 `loadDetail` 请求：详情照常回来并灌进 `vodInfo`，
     * 下次点「全部」直接走本地分支、零等待（也在后台替缓存入口预热全量）。
     * 序号自增让旧协程的成功/失败/晚到补偿全部作废，否则加载完成会把面板又顶回「全部」。
     */
    private fun cancelPlaylistLoad() {
        playlistLoadJob?.cancel()
        playlistLoadJob = null
        playlistLoadSeq += 1
        _playlistLoading.value = false
        _playlistLoadFailed.value = false
    }

    /**
     * 当前线路是否存在可播放的缓存集（不依赖当前展示的视图）。
     *
     * 详情页未起播时的兜底面板（`DetailEpisodeSheetFallback`）要在组合期调用它，
     * 所以放宽到模块内可见：调用方需订阅 [cacheEpoch]，缓存完成/删除后才会重算。
     */
    internal fun hasAnyCachedEpisode(): Boolean {
        // ⚠️ 不能只认 `vodInfo.playFlag`：断网切「全部」失败后详情被清空（vodInfo == null），
        // 这里直接 false ⇒ 面板的「缓存」chip 消失，用户被锁在失败态、回不到缓存列表
        //（用户需求：失败态仍可切换缓存列）。所以走离线仓库兜底：只要有本片已完成集即成立。
        val flag = vodInfo?.playFlag
        return offlineEpisodes.value.any {
            it.sourceKey == sourceKey && it.vodId == vodId &&
                (flag == null || it.flag == flag) &&
                it.status == OfflineEpisode.STATUS_DONE
        }
    }

    /**
     * 当前线路已缓存完成的**源站集名**集合。
     *
     * 缓存标识一律按集名判断：倒序会把 `seriesMap` 整体翻转，
     * 下标（`episodeIndex` / `playIndex`）与「哪一集」的对应关系随之改变。
     */
    fun cachedEpisodeNames(): Set<String> {
        val flag = vodInfo?.playFlag ?: return emptySet()
        return cachedEpisodeNamesOf(flag)
    }

    /**
     * 指定线路已缓存完成的**源站集名**集合（不依赖 `vodInfo`）。
     *
     * ⚠️ 取的是 `episodeNameRaw`（下载时另存的源站原名），不是 `episodeName`：
     * 后者是下载当时的显示名（净化开着就是 `E01`），跟 `seriesMap` 对不上。
     * 4→5 之前的旧行没有原名，只能回落到 `episodeName`。
     *
     * 播放页的兜底面板在详情还没回来时也要给「全部剧集」的已缓存集打标，
     * 那时 `vodInfo` 为空、问不出 `playFlag`，只能由调用方传当前播放的线路进来。
     */
    fun cachedEpisodeNamesOf(flag: String?): Set<String> {
        val id = vodId
        if (id.isEmpty()) return emptySet()
        return offlineEpisodes.value
            .asSequence()
            .filter {
                it.sourceKey == sourceKey && it.vodId == id && it.flag == flag &&
                    it.status == OfflineEpisode.STATUS_DONE
            }
            .mapNotNull { it.episodeNameRaw ?: it.episodeName }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    /**
     * 详情页内切集：把当前小屏的选集切到 [number] 并重新起播。
     *
     * 与 [onEpisodeClick] 分开：那个是「从详情页开门进播放页」，这里是「已经在播，换一集」。
     */
    /**
     * 小窗里**用户主动选集**：按需求直接进全屏播放页。
     *
     * 与自动连播区分：连播（`PlaybackController.onPlaybackCompleted`）只在小窗里继续，
     * 只有用户点了某一集才升到全屏。
     */
    fun playEpisodeNow(number: Int) {
        val info = vodInfo ?: return
        val list = info.seriesMap?.get(info.playFlag) ?: return
        if (number < 0 || number >= list.size) return
        manualLineSwitchPending = false
        commitVodInfo(info.copy(playIndex = number))
        // 用户主动选集 → 全屏播放页（小窗形态下）。
        if (_smallPlayerEnabled.value) {
            _openPlaybackPageSignal.value += 1
        } else {
            _playSignal.value += 1
        }
    }

    // ---- 离线缓存 ----

    fun openOfflineSheet() {
        if (vodInfo?.seriesMap?.get(vodInfo?.playFlag).isNullOrEmpty()) {
            _toastEvent.tryEmit(str(R.string.detail_no_playable_content))
            return
        }
        if (!OfflineNotice.accepted()) {
            _offlineNotice.value = true
            return
        }
        _offlineSheet.value = true
    }

    fun closeOfflineSheet() {
        _offlineSheet.value = false
    }

    fun acceptOfflineNotice() {
        OfflineNotice.accept()
        _offlineNotice.value = false
        _offlineSheet.value = true
    }

    fun dismissOfflineNotice() {
        _offlineNotice.value = false
    }

    /** 当前线路已缓存完成 / 已加入下载任务的集下标（弹层里都显示为不可选）。 */
    private fun observeOfflineIndices() {
        if (vodId.isEmpty()) {
            _offlineCachedIndices.value = emptySet()
            _offlineQueuedIndices.value = emptySet()
            rebuildPlaylist()
            return
        }
        val mine = offlineEpisodes.value.filter {
            it.sourceKey == sourceKey && it.vodId == vodId && it.flag == vodInfo?.playFlag
        }
        _offlineCachedIndices.value = mine
            .filter { it.status == OfflineEpisode.STATUS_DONE }
            .map { it.episodeIndex }
            .toSet()
        // 任务已存在但没完成：再入队会把它重置回等待态（`OfflineNotice.buildEpisode`），
        // 所以下载弹层里同样置灰 —— 续传/重试走缓存二级页的暂停/继续。
        _offlineQueuedIndices.value = mine
            .filter { it.status != OfflineEpisode.STATUS_DONE }
            .map { it.episodeIndex }
            .toSet()
        rebuildPlaylist()
    }

    /**
     * 重建选集面板数据。
     *
     * - 全部视图：源站顺序，`cached` 由 [offlineCachedIndices] 提供，`number` = 源站集号。
     * - 缓存视图：只用已缓存集，顺序跟随缓存在缓存集数页拖拽出的自定义排序
     *   （`OfflineEpisodeOrder` 由 `OfflinePlayback.doneEpisodes` 已应用）。
     *
     * ⚠️ 两套集号语义必须自洽：缓存入口的 `VodInfo` 是把已完成集**压缩排列**出来的
     * （`playIndex` 是压缩后的位置），所以缓存视图的 `number` 也用压缩位置；
     * 而在线/详情来的 `VodInfo` 用源站顺序，缓存视图则按源站集号。
     * 混用会出现「点第 3 集却高亮第 5 集」这类错位。
     */
    fun rebuildPlaylist() {
        val info = vodInfo ?: run {
            // ⚠️ 详情失败时**不要清空已有列表**：缓存入口点「全部」会触发一次详情拉取，
            // 失败后 `vodInfo` 被清空，若这里把 `_playlist` 置 null，
            // `refreshEpisodeSheet()` 就拿不到状态 ⇒ 选集面板直接消失、点不动
            //（2026-12-12 用户报「点全部弹窗消失，控件点不动」）。
            // 保留上一次的列表，面板至少还能显示失败态并切回缓存。
            if (_playlistLoadFailed.value || _playlistLoading.value) return
            // 缓存视图即使没有详情也必须有内容：详情拉不到（断网）正是缓存视图的唯一场景。
            val fallback = buildCacheItemsFromOffline()
            if (fallback.isNullOrEmpty()) {
                _playlist.value = null
                return
            }
            _playlist.value = EpisodePlaylist(
                items = fallback,
                // 离线兜底列表里 number = 压缩缓存排列的位置，当前集就是播放器传进来的下标。
                currentNumber = fallback.getOrNull(offlinePlayIndex)?.number
                    ?: fallback.firstOrNull()?.number ?: -1,
                cacheMode = true,
            )
            return
        }
        val flag = info.playFlag
        val series = info.seriesMap?.get(flag).orEmpty()
        if (series.isEmpty()) {
            if (_playlistLoadFailed.value || _playlistLoading.value) return
            val fallback = if (cacheModeOnly) buildCacheItemsFromOffline() else null
            if (!fallback.isNullOrEmpty()) {
                val current = info.playIndex.coerceAtLeast(0)
                _playlist.value = EpisodePlaylist(
                    items = fallback,
                    currentNumber = fallback.firstOrNull { it.number == current }?.number
                        ?: fallback.firstOrNull()?.number ?: -1,
                    cacheMode = true,
                )
                return
            }
            _playlist.value = null
            return
        }
        val cached = _offlineCachedIndices.value
        val cacheView = cacheModeOnly
        val cacheItems = if (cacheView) buildCacheItems(info, flag, series) else null
        // 缓存视图且确实有缓存集：用缓存页拖拽的自定义顺序（不叠加倒序）。
        // 缓存视图但一集都没下完：退回全部剧集，此时按全部视图的规则走（含倒序叠加）。
        val useCacheOrder = cacheItems != null
        val items = cacheItems ?: buildFullItems(series, cached)
        // 排序规则：
        // - 缓存视图 → 自定义缓存顺序（用户拖拽出来的）；
        // - 全部视图 → 源站顺序，可叠加用户的正序/倒序（不是固定顺序）。
        val ordered = if (info.reverseSort && !useCacheOrder) items.reversed() else items
        _playlist.value = EpisodePlaylist(
            items = ordered,
            currentNumber = info.playIndex.coerceAtLeast(0),
            cacheMode = cacheModeOnly && ordered.isNotEmpty() && ordered.all { it.cached },
        )
    }

    /**
     * 不依赖 `vodInfo` 的缓存视图：直接从离线仓库取本片已完成集。
     *
     * 断网切「全部」失败后详情会被清空，此时缓存视图没有 `seriesMap` 可依 ——
     * 而需求要求「加载失败仍可切换缓存列」，所以必须有一条只靠本地数据的路径。
     * 集号沿用缓存条目自己的 `episodeIndex`（缓存入口的压缩排列由
     * `PlaybackActivity.buildVodFromCache` 负责，本页只作面板展示）。
     */
    private fun buildCacheItemsFromOffline(): List<EpisodeItem>? {
        val id = vodId
        if (id.isEmpty()) return null
        val flag = vodInfo?.playFlag
        val done = offlineEpisodes.value.filter {
            it.sourceKey == sourceKey && it.vodId == id &&
                (flag == null || it.flag == flag) &&
                it.status == OfflineEpisode.STATUS_DONE &&
                !it.localFilePath.isNullOrEmpty()
        }
        if (done.isEmpty()) return null
        val ordered = OfflinePlayback.doneEpisodes(done)
        if (ordered.isEmpty()) return null
        // 有详情（源站全量）时按源站集号；没有详情（压缩排列）时退回压缩位置。
        val compressed = vodInfo == null
        return ordered.mapIndexed { position, episode ->
            EpisodeItem(
                name = episode.episodeName?.takeIf { it.isNotEmpty() }
                    ?: (position + 1).toString(),
                number = if (compressed) position else episode.episodeIndex,
                cached = true,
            )
        }
    }

    /**
     * 缓存视图：按缓存页的自定义顺序列出已完成集。
     *
     * ⚠️ 集名**必须**取 `OfflineEpisode.episodeName`（缓存条目的真实集名），
     * 不能拿 `series[number]` 回查 —— `series` 可能是倒序（用户开了倒序）、也可能是
     * 缓存入口的压缩排列，两种情况下标都会指向别的集，表现就是
     * 「选集列表的剧集和实际缓存对不上、点进去播的却是缓存内容」。
     *
     * 集号仍是展示列表下标（点它 = `onSelect(position)`），与 [EpisodePlaylist.items] 自洽。
     */
    private fun buildCacheItems(
        info: VodInfo,
        flag: String?,
        series: List<VodInfo.VodSeries>,
    ): List<EpisodeItem>? {
        val done = offlineEpisodes.value.filter {
            it.sourceKey == sourceKey && it.vodId == vodId && it.flag == flag &&
                it.status == OfflineEpisode.STATUS_DONE
        }
        if (done.isEmpty()) return null
        val ordered = OfflinePlayback.doneEpisodes(done)
        // 集名以缓存条目为准；只有它缺失时才回落 series。
        val compressed = series.all { it.url != null && OfflinePlayback.isLocalPath(it.url) }
        return ordered.mapIndexed { position, episode ->
            val number = if (compressed) position else episode.episodeIndex
            val fallback = series.getOrNull(number)?.name
            EpisodeItem(
                name = episode.episodeName?.takeIf { it.isNotEmpty() } ?: fallback,
                number = number,
                cached = true,
            )
        }
    }

    /**
     * 「全部剧集」视图。
     *
     * ⚠️ 缓存标识**必须按集名匹配**，不能用 `index in cachedIndices`：
     * 用户开「倒序」时 `series` 已被整体翻转，下标与 `OfflineEpisode.episodeIndex`
     * （源站顺序）不再对应 —— 表现为「全部剧集里的缓存标识和实际缓存对不上」。
     */
    private fun buildFullItems(
        series: List<VodInfo.VodSeries>,
        cached: Set<Int>,
    ): List<EpisodeItem> {
        // 有集名数据就按集名判断（倒序也正确）；没有集名时才退回按下标。
        val cachedNames = cachedEpisodeNames()
        val useNames = cachedNames.isNotEmpty() && series.any { it.name != null }
        val episodeNames = series.map { it.name }
        return series.mapIndexed { index, ep ->
            val isCached = if (useNames) {
                // `cachedNames` 是下载时另存的**源站原名**（`episodeNameRaw`），与这里同口径。
                ep.name != null && ep.name in cachedNames
            } else {
                index in cached
            }
            // 展示名走净化；`cached` 判定用源站原名，两者互不影响。
            EpisodeItem(
                name = displayEpisodeName(ep.name, episodeNames, index),
                number = index,
                cached = isCached,
            )
        }
    }
    /**
     * 切到指定视图（带方向）。
     *
     * 面板点「缓存」只做本地切换并清掉失败态 —— 断网失败后必须还能回到缓存列表；
     * 点「全部」且还没拉到过全量时，由 [selectCacheMode] 再触发 [loadOnlinePlaylist]。
     * 失败态下 `vodInfo` 可能已被清空，此时用切走前的快照还原缓存视图。
     */
    fun setEpisodeCacheMode(cacheMode: Boolean) {
        val changed = cacheModeOnly != cacheMode
        // 离开缓存视图前留一份快照：一旦拉全量失败、`vodInfo` 也被清空，
        // 切回来还得能出列表（需求：失败态仍可切换缓存列）。
        if (changed && !cacheMode && _playlist.value?.cacheMode == true) {
            cachePlaylistSnapshot = _playlist.value
        }
        cacheModeOnly = cacheMode
        if (cacheMode) {
            _playlistLoadFailed.value = false
            // 失败态里列表可能被清空/换过：优先用快照还原。
            val snapshot = cachePlaylistSnapshot
            if (changed && snapshot != null && _playlist.value?.cacheMode != true) {
                _playlist.value = snapshot
                return
            }
        }
        rebuildPlaylist()
    }

    private val _playlistLoading = MutableStateFlow(false)

    /** 选集列表正在为「全部剧集」拉取数据（缓存入口首次切全部时会有几秒空窗）。 */
    val playlistLoading = _playlistLoading.asStateFlow()

    private val _playlistLoadFailed = MutableStateFlow(false)

    /** 「全部剧集」拉取失败（断网 / 源失效）：面板给失败态 + 重试，而不是一直转圈。 */
    val playlistLoadFailed = _playlistLoadFailed.asStateFlow()

    private var playlistLoadJob: Job? = null

    /** 加载序号：重试一次就 +1，旧任务的结果按序号丢弃（防串扰）。 */
    private var playlistLoadSeq = 0

    /** 「全部剧集」已经成功拉到过：再切「全部」直接用本地数据，不再联网。 */
    private var onlinePlaylistReady = false

    /** 视图切换后把新数据推回播放器/面板（由宿主注入，VM 不认识 Activity）。 */
    private var playlistListener: (() -> Unit)? = null

    fun setPlaylistListener(listener: (() -> Unit)?) {
        playlistListener = listener
    }

    private fun publishPlaylistChanged() {
        playlistListener?.invoke()
    }

    /**
     * 拉取「全部剧集」（缓存入口切「全部」/ 失败后重试时调用）。
     *
     * 两条退出路径都必须落到明确状态：
     * ① 详情接口成功 ⇒ 用源站全量重建列表；
     * ② 失败或超时 ⇒ `playlistLoadFailed`，面板显示失败态 + 「重试 / 缓存」两个出口。
     *
     * ⚠️ 不能像早先那样只订阅 `pageState` 判失败：断网时详情请求可能一直挂着（DNS/连接超时），
     * 面板就永远转圈、既看不到失败也回不到缓存列表。所以这里加了整体超时兜底，
     * 并且**重试是幂等的**（不靠 `detailRequested` 这类一次性标记拦住第二次请求）。
     */
    fun loadOnlinePlaylist(vodId: String, sourceKey: String) {
        if (vodId.isEmpty()) return
        if (_playlistLoading.value) return
        // 已经有源站全量（在线入口进页就拉过 / 上一次已成功）：直接切视图，不再联网。
        // 否则在详情页里点「全部」会重新 loadDetail，把整页打回 loading（回归）。
        if (!vodInfo?.seriesMap.isNullOrEmpty()) {
            onlinePlaylistReady = true
            cacheModeOnly = false
            _playlistLoadFailed.value = false
            rebuildPlaylist()
            publishPlaylistChanged()
            return
        }
        if (onlinePlaylistReady) return
        playlistLoadJob?.cancel()
        playlistLoadSeq += 1
        val seq = playlistLoadSeq
        cacheModeOnly = false
        _playlistLoadFailed.value = false
        _playlistLoading.value = true
        // 芯片立即跟随「全部」：列表内容仍是缓存那份（面板在 loading 态不展示它），
        // 但不改 `cacheMode` 会让「缓存」一直显示成选中态，像是点击没生效。
        _playlist.value = _playlist.value?.copy(cacheMode = false)
        publishPlaylistChanged()
        loadDetail(vodId, sourceKey)
        playlistLoadJob = viewModelScope.launch {
            val ended = withTimeoutOrNull(playlistDetailTimeoutMs(sourceKey)) {
                combine(_pageState, _vodUi) { page, ui -> page to ui?.info }
                    .first { (page, info) -> !info?.seriesMap.isNullOrEmpty() || page !is PageState.Loading }
            }
            if (seq != playlistLoadSeq) return@launch
            _playlistLoading.value = false
            if (!_vodUi.value?.info?.seriesMap.isNullOrEmpty()) {
                onlinePlaylistReady = true
                cachePlaylistSnapshot = null
                cacheModeOnly = false
                _playlistLoadFailed.value = false
                rebuildPlaylist()
                AppLog.i("echo-cache-playlist-loaded key=$sourceKey id=$vodId")
            } else {
                // 超时 / 详情失败都落到失败态：给「重试」与「切回缓存」两个出口。
                AppLog.i("echo-cache-playlist-failed: show retry state timeout=${ended == null}")
                _playlistLoadFailed.value = true
            }
            publishPlaylistChanged()
            // 超时只是「这一轮没等到」：万一详情稍后才回来（弱网），要自动恢复成列表，
            // 不能把用户永远留在失败页（联网后点「全部」能正常加载的同一诉求）。
            if (ended == null) awaitOnlinePlaylistArrival(seq)
        }
    }

    /**
     * 「全部剧集」这一轮最多等多久。
     *
     * 源站请求自身超时是 `SourceBean.playTimeoutSeconds()`（默认 15 秒、可配 5~60 秒），
     * 选集超时若比它短，慢源/弱网会**请求还没结束就先判失败**，随后晚到补偿又把列表
     * 突然顶出来（用户看到的「加载失败一下又出现」）。所以取两者较大值：
     * 不小于 [PLAYLIST_DETAIL_TIMEOUT_MS]，并给源站超时留一段收尾缓冲。
     */
    private fun playlistDetailTimeoutMs(key: String): Long {
        val sourceTimeoutMs = ApiConfig.get().getSource(key)?.playTimeoutSeconds()?.times(1000L) ?: 0L
        return maxOf(PLAYLIST_DETAIL_TIMEOUT_MS, sourceTimeoutMs + PLAYLIST_DETAIL_TIMEOUT_BUFFER_MS)
    }

    /** 超时之后仍挂着的请求：一旦详情到了就自动收起失败态并展示全量列表。 */
    private suspend fun awaitOnlinePlaylistArrival(seq: Int) {
        withTimeoutOrNull(PLAYLIST_LATE_ARRIVAL_TIMEOUT_MS) {
            _vodUi.first { !it?.info?.seriesMap.isNullOrEmpty() }
        } ?: return
        if (seq != playlistLoadSeq) return
        onlinePlaylistReady = true
        cachePlaylistSnapshot = null
        cacheModeOnly = false
        _playlistLoadFailed.value = false
        _playlistLoading.value = false
        rebuildPlaylist()
        AppLog.i("echo-cache-playlist-late-loaded id=$vodId")
        publishPlaylistChanged()
    }

    /**
     * 设置选集默认视图（入口决定）。
     *
     * 缓存入口默认只看缓存集（需求 5），在线入口默认全部剧集（需求 4）。
     */
    fun setEntryCacheMode(cacheMode: Boolean) {
        if (cacheModeOnly == cacheMode) return
        cacheModeOnly = cacheMode
        rebuildPlaylist()
    }

    /**
     * 起播后后台预热「全部剧集」的详情数据（不切视图、不显示 loading）。
     *
     * 缓存入口起播时 VM 里只有离线兜底列表，第一次点「全部」要等一次详情请求；
     * 这里起播后顺手拉一次详情，回来后 `vodInfo` 已带 `seriesMap`，
     * 之后点「全部」直接走本地分支、零等待；失败保持静默，不影响缓存视图播放。
     * 已有全量（在线/历史入口已由 `adoptPlaybackContent` 灌好）或已有请求在跑则跳过。
     */
    fun prefetchOnlinePlaylist() {
        val id = vodId
        if (id.isEmpty()) return
        if (!vodInfo?.seriesMap.isNullOrEmpty()) return
        if (onlinePlaylistReady || _playlistLoading.value) return
        // 已经有详情请求发出过（在线/历史入口的 initFromIntent、或本页刚重试过）就不再重复发。
        if (detailRequestToken > 0) return
        loadDetail(id, sourceKey)
    }

    /**
     * 本页起播时应当使用的播放入口类型。
     *
     * - 历史入口（小屏形态）：首次**必然**提示一次播放路径（需求 6）；
     * - 其他（用户在详情页点播放）：只有真的走了缓存才提示（需求 4）。
     */
    fun playbackEntryKind(): PlaybackEntryKind =
        if (_smallPlayerEnabled.value) PlaybackEntryKind.History else PlaybackEntryKind.Online

    /** 选集面板要展示的标题（带片名）。 */
    fun episodeSheetTitle(): String {
        val name = vodInfo?.name
        return if (name.isNullOrEmpty()) str(R.string.detail_episodes) else str(R.string.detail_episodes_of, name)
    }

    /** 离线缓存全集快照：订阅一次，随下载完成/删除自动更新弹层状态。 */
    private val offlineEpisodes = MutableStateFlow<List<OfflineEpisode>>(emptyList())

    private val _cacheEpoch = MutableStateFlow(0)

    /** 缓存条目版本号：下载完成 / 删除后自增，驱动列表里的缓存角标刷新。 */
    val cacheEpoch = _cacheEpoch.asStateFlow()

    private fun observeOfflineRepository() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                AppGraph.offlineRepository.observeAllEpisodes().collect { episodes ->
                    withContext(Dispatchers.Main) {
                        offlineEpisodes.value = episodes
                        _cacheEpoch.value = _cacheEpoch.value + 1
                        observeOfflineIndices()
                    }
                }
            } catch (th: Throwable) {
                AppLog.e("DetailViewModel", th)
            }
        }
    }

    /** 批量入队当前线路的若干集。 */
    fun enqueueOfflineDownload(indices: Collection<Int>) {
        val info = vodInfo ?: return
        val flag = info.playFlag
        val list = info.seriesMap?.get(flag).orEmpty()
        if (list.isEmpty() || indices.isEmpty()) return
        if (OfflineNotice.wifiOnly() && !OfflineNetwork.isWifiConnected(AppContextHolder.context())) {
            _toastEvent.tryEmit(str(R.string.offline_wifi_required))
            return
        }
        val key = sourceKey
        val id = vodId
        val name = info.name
        val pic = info.pic
        viewModelScope.launch(Dispatchers.IO) {
            val existing = AppGraph.offlineRepository.allEpisodes()
                .filter { it.sourceKey == key && it.vodId == id && it.flag == flag }
                .associateBy { it.episodeIndex }
            val now = System.currentTimeMillis()
            // ⚠️ 入队顺序跟随**详情页当前的展示顺序**（倒序开关），不是源站集号升序：
            // 用户开了倒序时，弹窗里就是从后往前列的，下完的缓存列表也应按同一顺序排
            //（早先这里 `sorted()` 强制升序，于是「倒序选的集，缓存列表却是正序」）。
            val ordered = indices.distinct()
                .filter { it >= 0 && it < list.size }
                .let { picked -> if (vodInfo?.reverseSort == true) picked.sortedDescending() else picked.sorted() }
            val episodeNames = list.map { it.name }
            val targets = ordered.mapNotNull { index ->
                val series = list.getOrNull(index) ?: return@mapNotNull null
                if (existing[index]?.status == OfflineEpisode.STATUS_DONE) return@mapNotNull null
                OfflineNotice.buildEpisode(
                    sourceKey = key,
                    vodId = id,
                    vodName = name,
                    vodPic = pic,
                    flag = flag,
                    episodeIndex = index,
                    // ⚠️ 集名按**下载当时**的净化开关取值并落库。之后关掉开关只影响界面，
                    // 已入库的 `episodeName` 不被改写（用户要求的边界）。
                    episodeName = displayEpisodeName(series.name, episodeNames, index),
                    // 另存一份源站原始名：缓存角标 / 续播对齐要用它，展示名被净化过不能比。
                    rawEpisodeName = series.name,
                    rawUrl = series.url,
                    existing = existing[index],
                    now = now,
                )
            }
            withContext(Dispatchers.Main) {
                if (targets.isEmpty()) {
                    _toastEvent.tryEmit(str(R.string.offline_already_cached))
                    return@withContext
                }
                OfflineTaskManager.enqueue(targets)
                // 让缓存二级页的列表顺序与弹窗一致（倒序下载 → 缓存列表也倒序）。
                applyDownloadOrder(OfflineEpisode.groupKeyOf(key, id, flag), ordered)
                _offlineSheet.value = false
                _toastEvent.tryEmit(str(R.string.offline_enqueued, targets.size))
                observeOfflineIndices()
            }
        }
    }

    /**
     * 把本次入队顺序落成该组的**自定义缓存顺序**，让缓存二级页与下载弹窗一致。
     *
     * 「缓存集数页」的展示顺序由 `OfflineEpisodeOrder` 决定（没有自定义顺序时按集号升序）。
     * 开了倒序下载时，若只改入队顺序而不写这份顺序，缓存列表仍会按集号升序排 ——
     * 用户看到的就是「下载顺序没跟随」。
     *
     * 只合并**已存在的条目**之外的新集：保留用户在缓存页手动拖过的顺序，
     * 新入队的集按本次展示顺序插到末尾（避免一次下载把整组顺序推倒重来）。
     */
    private fun applyDownloadOrder(groupKey: String, ordered: List<Int>) {
        if (groupKey.isEmpty() || ordered.isEmpty()) return
        val saved = OfflineEpisodeOrder.load(groupKey)
        if (saved.isNullOrEmpty()) {
            // 还没有自定义顺序：直接用本次入队顺序（这就是用户刚看到的那一列）。
            OfflineEpisodeOrder.save(groupKey, ordered)
            return
        }
        // 已有自定义顺序：保留原有先后，新集按本次顺序追加在后面。
        val known = saved.toHashSet()
        val appended = saved + ordered.filter { it !in known }
        if (appended != saved) OfflineEpisodeOrder.save(groupKey, appended)
    }

    private fun retryDetailOnce(reason: String): Boolean {
        val key = sourceKey
        val id = vodId
        if (id.isEmpty()) return false
        val target = key + "|" + id
        if (detailRetryTarget == target) return false
        detailRetryTarget = target
        AppLog.i("echo-detail-retry key=$key id=$id reason=$reason")
        detailRetryJob?.cancel()
        detailRetryJob = viewModelScope.launch {
            delay(DETAIL_RETRY_DELAY_MS)
            if (sourceKey == key && vodId == id) loadDetail(id, key)
        }
        return true
    }

    private fun loadDetail(vid: String, key: String) {
        val requestToken = nextDetailRequestToken()
        val sameContent = vodId == vid.orEmpty() && !vodId.isEmpty()
        vodId = vid.orEmpty()
        sourceKey = key.orEmpty()
        // `firstsourceKey` 的语义是「**进入本页**时用的源」，不是「当前源」。
        //
        // 原先这里无条件赋值：换源（同一部片、不同源）也会把它改成新源，
        // 于是 `DetailScreen` 顶栏显示的名字跟着变，而「进入时的源」这个信息被抹掉，
        // 换源面板于是永远无法把最初那个源列回来。
        // 只有在**换了片**（vodId 变化 / 首次进入）时才重设。
        if (!sameContent) firstsourceKey = sourceKey
        usedSourceKeys.add(sourceKey)
        refreshCollectState(sourceKey, vodId)
        if (DetailResponseGuard.isUnloadableTarget(vodId, ApiConfig.get().getSource(sourceKey) == null)) {
            onDetailUnavailable()
            return
        }
        // 命中详情缓存时不进 Loading 态：缓存解析是即时的，若先置 Loading 再渲染，
        // 用户会看到骨架屏闪一下（这正是「命中缓存仍然看到 loading」的原因）。
        // 沿用当前已渲染的内容，让新数据到达后直接替换。
        // `vodInfo != null` 也视为「已有可渲染内容」——首帧快照预填后就是这种情况，
        // 此时绝不能再把状态打回 Loading，否则快照白做。
        val hasRendered = vodInfo != null
        if (!hasRendered && !sourceViewModel.hasCachedDetail(sourceKey, vodId)) {
            _pageState.value = PageState.Loading
        }
        sourceViewModel.getDetail(sourceKey, vodId, false, requestToken)
    }

    private fun nextDetailRequestToken(): Int = ++detailRequestToken

    private fun refreshCollectState(key: String, vid: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val isCollected = try {
                AppGraph.collectRepository.isVodCollect(key, vid)
            } catch (th: Throwable) {
                AppLog.e("DetailViewModel", "collect state read failed: " + th, th)
                return@launch
            }
            val followRecord = try {
                AppGraph.followRepository.find(key, vid)
            } catch (th: Throwable) {
                AppLog.e("DetailViewModel", "follow state read failed: " + th, th)
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (sourceKey != key || vodId != vid) return@withContext
                _collected.value = isCollected
                _follow.value = followRecord
            }
        }
    }

    /**
     * 详情页「重试」。
     *
     * 三条都要处理，缺一条就会表现为「点了没反应」：
     * ①**清掉自动重试的一次性护栏**（`detailRetryTarget`）；
     * ②**源不存在**时（断网进页 / 历史记录里的源已从当前订阅移除）先重跑一次启动配置加载，
     *   等 `Boot.Ready` 再拉详情 —— 否则 `DetailResponseGuard.isUnloadableTarget` 每次都直接
     *   `enterEmpty()`，点多少次都一样；
     * ③配置恢复后源**仍然**不存在 ⇒ 这部剧只能靠搜索换源，顺手发起一次按片名搜索，
     *   而不是让用户停在空态反复点。
     */
    fun retry() {
        AppLog.i("echo-detail-retry-enter key=$sourceKey id=$vodId page=${_pageState.value}")
        if (vodId.isEmpty()) return
        // ① 清掉自动重试的一次性护栏，否则同一次失败会被判定为「已经重试过」直接回到空态。
        detailRetryTarget = null
        val sourceMissing = ApiConfig.get().getSource(sourceKey) == null
        AppLog.i("echo-detail-retry-enter sourceMissing=$sourceMissing")
        if (sourceMissing) {
            AppLog.i("echo-detail-retry: source missing, re-bootstrap key=$sourceKey")
            _pageState.value = PageState.Loading
            AppBootstrap.retry()
            awaitBootstrapThenReload()
            return
        }
        loadDetail(vodId, sourceKey)
        // ② 源还在但详情拉不到（历史 / 收藏里的条目失效是常态）⇒ 顺手按片名换源搜索，
        //    别让用户盯着空态反复点重试。
        if (titleForSearch().isNotEmpty() && !_sourcesSearching.value) startSourceSearch()
    }

    /** 「重试」触发搜索时用的片名：优先当前详情名，其次进页时带的标题。 */
    private fun titleForSearch(): String =
        searchTitle.ifEmpty { vodInfo?.name?.trim().orEmpty() }.ifEmpty { vodName.trim() }

    /** 等配置就绪后重新拉一次详情；超时或失败就回到空态并提示。 */
    private fun awaitBootstrapThenReload() {
        retryBootstrapJob?.cancel()
        retryBootstrapJob = viewModelScope.launch {
            val ready = withTimeoutOrNull(BOOTSTRAP_RETRY_TIMEOUT_MS) {
                AppBootstrap.state.first { it is AppBootstrap.Boot.Ready || it is AppBootstrap.Boot.Error }
            } is AppBootstrap.Boot.Ready
            if (!ready) {
                _toastEvent.tryEmit(str(R.string.common_load_failed_network))
                enterEmpty()
                return@launch
            }
            // 配置恢复后站点表才有内容；仍未命中说明这部剧在当前配置里确实不存在。
            val id = vodId
            val key = sourceKey
            if (id.isEmpty()) return@launch
            loadDetail(id, key)
            if (searchTitle.isNotEmpty() && !_sourcesSearching.value) startSourceSearch()
        }
    }

    private fun onDetailUnavailable() {
        if (fallbackActive) {
            fallbackLoadingCandidate = false
            loadNextFallbackCandidate()
            return
        }
        if (vodName.isNotEmpty() && !_sourcesSearching.value) startSourceSearch()
        val staleSource = ApiConfig.get().getSource(sourceKey) == null
        if (!(staleSource && startFallbackIfNeeded(auto = true))) {
            if (!rollbackManualSwitch()) enterEmpty()
        }
    }

    fun onDetailResult(absXml: AbsXml?) {
        if (fallbackActive && !fallbackLoadingCandidate) return
        if (absXml != null && !absXml.sourceKey.isNullOrEmpty() && absXml.sourceKey != sourceKey) return
        val videoList = absXml?.movie?.videoList
        val detailToken = ++detailBuildToken
        if (videoList != null && videoList.isNotEmpty()) {
            val wasFallback = fallbackLoadingCandidate
            if (fallbackLoadingCandidate) {
                fallbackLoadingCandidate = false
                cancelDetailTimeout()
            }
            if (wasFallback) {
                val fallbackSource = ApiConfig.get().getSource(sourceKey)
                _toastEvent.tryEmit(str(R.string.detail_switch_site, fallbackSource?.name ?: sourceKey))
            }
            if (isSourceErrorMsg(absXml.msg)) {
                if (!rollbackManualSwitch(absXml.msg)) {
                    absXml.msg?.let { _toastEvent.tryEmit(it) }
                    enterEmpty(absXml.msg)
                }
                return
            }
            val detailVideo = videoList[0]
            detailVideo.id = vodId
            if (detailVideo.name.isNullOrEmpty()) detailVideo.name = vodName
            if (detailVideo.name.isNullOrEmpty()) detailVideo.name = "TVBox"
            if (detailVideo.pic.isNullOrEmpty() && vodPicture.isNotEmpty()) {
                detailVideo.pic = vodPicture
            }
            val keep = vodInfo?.takeIf { it.sourceKey == detailVideo.sourceKey }
            val keepFlag = keep?.playFlag
            val keepIndex = keep?.playIndex
            sourceKey = detailVideo.sourceKey ?: sourceKey

            val recordKey = sourceKey
            val recordId = vodId
            // ⚠️ 渲染与「续播进度恢复」必须解耦（2026-12 修「重复打开仍闪 loading」）。
            //
            // 原实现把 `_pageState.value = Ready` 放在读取历史记录的协程里，而那次读取是
            // Room 磁盘 IO ⇒ 即使详情缓存命中、解析瞬时完成，首帧仍要干等 IO，表现为
            // 每次打开都闪一下骨架屏（缓存只是把「等网络」换成了「等磁盘」）。
            //
            // 现在：先用不含历史的干净 info 立即发布并置 Ready，历史回来后只做增量修正
            // （选中集号/线路/播放器配置）。历史只影响「默认选中哪一集」，不影响页面能否渲染。
            var baseInfo = VodInfo.fromVideo(detailVideo)
            baseInfo = baseInfo.copy(sourceKey = detailVideo.sourceKey)
            if (baseInfo.playFlag == null ||
                baseInfo.seriesMap?.containsKey(baseInfo.playFlag) != true
            ) {
                baseInfo = baseInfo.copy(playFlag = baseInfo.seriesMap?.keys?.firstOrNull())
            }
            if (keepFlag != null && baseInfo.seriesMap?.containsKey(keepFlag) == true) {
                baseInfo = baseInfo.copy(
                    playFlag = keepFlag,
                    playIndex = (keepIndex ?: 0)
                        .coerceIn(0, (baseInfo.seriesMap?.get(keepFlag)?.size ?: 1) - 1),
                )
            }
            resetEngineState(keepChips = true)
            publishVodInfo(baseInfo)
            if (searchTitle.isEmpty() && !baseInfo.name.isNullOrEmpty()) {
                searchTitle = baseInfo.name.orEmpty().trim()
                startSourceSearch()
            }
            vodName = detailVideo.name ?: vodName
            val basePlayingList = baseInfo.seriesMap?.get(baseInfo.playFlag)
            if (!basePlayingList.isNullOrEmpty()) switchSnapshot = null
            _pageState.value = PageState.Ready
            bumpRevision()
            // 当前源此刻确实有可播剧集（下面会判空），直接记进候选池并标记「有片源」。
            //
            // 面板现在**也列出当前源**（靠高亮区分），所以它必须在池子里；
            // 而搜索会跳过当前源，光靠搜索永远进不来。这一步让「面板条目数」在
            // 切换源前后保持恒定，不再出现"一条先隐藏、再显示回来"的高度跳动。
            if (!basePlayingList.isNullOrEmpty()) rememberCurrentSourceAsCandidate(baseInfo)
            // 记快照：下一次进入同一部片时首帧直接用这份数据，不必等网络。
            DetailSnapshotCache.put(sourceKey, vodId, baseInfo)
            if (basePlayingList.isNullOrEmpty()) {
                if (retryDetailOnce("no-line")) return
                AppLog.i("echo-detail-no-line key=$sourceKey id=$vodId name=${baseInfo.name}")
                _toastEvent.tryEmit(str(R.string.detail_no_playable_content))
                return
            }
            if (autoPlayPending) {
                // 历史入口的续播必须等进度恢复完成再起播，否则会从第 0 集播起。
                // 这里只标记「渲染已完成」，真正的起播在下面的 launch 里做。
                AppLog.i("echo-detail autoplay pending until resume ready key=$sourceKey id=$vodId")
            }
            viewModelScope.launch {
                val record = withContext(Dispatchers.IO) {
                    if (HistoryHelper.isIncognito()) null else AppGraph.historyRepository.getVodInfo(recordKey, recordId)
                }
                if (detailToken != detailBuildToken || sourceKey != recordKey || vodId != recordId) return@launch
                var info = baseInfo
                info = if (record != null) {
                    // 把上次那一集的集名记下来，后面跨线路/跨下标折算时用。
                    //
                    // ⚠️ 历史记录的 seriesMap / seriesFlags 是**序列化排除**的，
                    // 所以这里能拿到的只有 playNote（播放时写入的集名）。
                    //
                    // ⚠️ 不再只在「历史入口」采集：缓存入口的 `playIndex` 是**压缩下标**
                    // （只算已缓存集），从在线入口读回来时直接索引全量列表会落到别的集上
                    // （真机：缓存页播第 3 集，在线详情选中第 17 集）。集名是唯一稳定的对齐依据，
                    // 所以任何入口都按集名再校准一次。
                    // ⚠️ 匹配用**原始全名**：`playNote` 是展示名（可能已被净化成缩写），
                    // 拿它去和源站全名比对会全失效。`playNoteRaw` 为空的是旧记录
                    //（那时 `playNote` 本身就是原始名），按现状兜底。
                    historyResumeEpisode = record.playNoteRaw
                        .ifEmpty { record.playNote }
                        .takeIf { it.isNotEmpty() }
                    if (resumeFromHistory) {
                        AppLog.i(
                            "echo-detail resume-record flag=${record.playFlag} index=${record.playIndex}" +
                                " note='${record.playNote}'",
                        )
                    }
                    info.copy(
                        playIndex = maxOf(record.playIndex, 0),
                        playFlag = record.playFlag,
                        playerCfg = record.playerCfg,
                        reverseSort = record.reverseSort,
                    )
                } else {
                    info.copy(playIndex = 0, playFlag = null, playerCfg = "", reverseSort = false)
                }
                // 不再按 reverseSort 物理翻转 seriesMap：倒序只是展示顺序，
                // 翻转会让 playIndex 的语义随开关变化（进度/缓存/续播全线错位）。
                if (info.playFlag == null || info.seriesMap?.containsKey(info.playFlag) != true) {
                    info = info.copy(playFlag = info.seriesMap?.keys?.firstOrNull())
                }
                // 注意：`keepFlag` 的首帧已经应用过一次（见上面的 baseInfo 构造），
                // 这里不再重复套用，否则会把「历史恢复算出来的集号」重新压回旧值。
                val restored = restoredSelection(info)
                info = info.copy(playFlag = restored.first, playIndex = restored.second)
                // 按「上次那一集的集名」把集号折算到当前线路。
                //
                // ⚠️ 必须放在**所有**下标改写之后（reverse / restoredSelection），
                // 否则前面任何一步都会把折算结果覆盖掉 —— 这就是「偶现不恢复到上次那一集」的原因。
                // 列表可能是倒序的，但集名匹配与顺序无关，所以折算本身不受 reverse 影响。
                //
                // ⚠️ 对所有入口都做：缓存入口写进历史的是**压缩下标**，直接拿它索引全量列表
                // 会指到别的集（真机：缓存页播第 3 集，在线详情选中第 17 集）。
                info = resolveHistoryResume(info, allowLineSwitch = resumeFromHistory)
                // 播放页入参指定的起始集优先于历史回填（历史要起播后才更新，此刻可能还是旧集）。
                pinnedPlaySelection?.let { (pinnedFlag, pinnedIndex) ->
                    if (pinnedFlag != null && info.seriesMap?.containsKey(pinnedFlag) == true) {
                        info = info.copy(playFlag = pinnedFlag, playIndex = pinnedIndex)
                    }
                }
                val effectiveList = info.seriesMap?.get(info.playFlag)
                if (!effectiveList.isNullOrEmpty()) {
                    info = info.copy(playIndex = info.playIndex.coerceIn(0, effectiveList.size - 1))
                }
                // 首帧已经发布并置 Ready，这里只做增量修正：重发一次 info 让选集面板/
                // 进度条切到恢复后的集号。`resetEngineState` 不能再调——首帧已调过，
                // 重复调用会把刚建立的引擎状态清掉。
                publishVodInfo(info)
                bumpRevision()
                // 历史恢复改了选中集/线路，快照要跟着更新，否则下次进来会先停在第 0 集
                DetailSnapshotCache.put(recordKey, recordId, info)
                if (!effectiveList.isNullOrEmpty() && autoPlayPending) {
                    // 历史入口：进度恢复完成后才起播，避免从第 0 集播起。
                    autoPlayPending = false
                    AppLog.i("echo-detail autoplay key=$sourceKey id=$vodId index=${info.playIndex}")
                    _playSignal.value += 1
                    schedulePlayingVodSync()
                }
            }
        } else {            if (fallbackLoadingCandidate) {
                if (retryDetailOnce("empty-candidate")) return
                fallbackLoadingCandidate = false
                cancelDetailTimeout()
                loadNextFallbackCandidate()
                return
            }
            handleEmptyDetail(absXml)
        }
    }

    private fun handleEmptyDetail(data: AbsXml?) {
        val msg = data?.msg.orEmpty()
        if (isSourceErrorMsg(msg)) {
            if (rollbackManualSwitch(msg)) return
            if (fallbackToPreviousTarget(msg)) return
            AppLog.i("echo-detail-finish reason=source-msg msg=$msg key=$sourceKey id=$vodId")
            resetEngineState(keepChips = false)
            _toastEvent.tryEmit(msg)
            _finishEvent.tryEmit(Unit)
            return
        }
        if (retryDetailOnce("empty-detail")) return
        if (fallbackActive) {
            fallbackLoadingCandidate = false
            loadNextFallbackCandidate()
        } else {
            AppLog.i("echo-detail-empty key=$sourceKey id=$vodId name=$vodName")
            if (!rollbackManualSwitch()) enterEmpty()
        }
    }

    private fun fallbackToPreviousTarget(reason: String?): Boolean {
        val previous = navStack.pop() ?: return false
        applyTarget(previous)
        if (!reason.isNullOrEmpty()) _toastEvent.tryEmit(reason)
        return true
    }

    private fun startSourceSearch() {
        val title = searchTitle.ifEmpty { vodName.trim() }
        if (title.isEmpty()) return
        if (_sourcesSearching.value && searchTitle == title) return
        searchTitle = title
        searchToken = SEARCH_SEQ.incrementAndGet()
        val myToken = searchToken
        val tokenStr = "detail_$myToken"
        val home = ApiConfig.get().homeSourceBean()
        val all = ApiConfig.get().getSourceBeanList()
        // 与搜索结果页保持**完全一致**的口径（`SearchViewModel` 用的是
        // `isSearchable() && SearchSourcesState.pickedKeys`）。
        //
        // 原来这里多加了 `isQuickSearch()`：结果就是「搜索页按勾选搜 6~14 个源，
        // 详情页换源只搜其中更少的一批」，用户看到的候选数对不上。
        // 用户的心智模型很简单 ——**搜索页能搜到几个源，详情页换源就该有几个**。
        val picked = SearchSourcesState.state.value.pickedKeys
        val sources = all
            .filter { it.isSearchable() && picked.contains(it.key) }
            .sortedBy { it.key != home.key }
        AppLog.i(
            "echo-detail-switch-search title='$title' all=${all.size} searched=${sources.size}" +
                " picked=${picked.size} excluded=${all.count { it.isSearchable() && !picked.contains(it.key) }}",
        )
        _sourcesSearching.value = sources.isNotEmpty()
        if (sources.isEmpty()) return
        searchJob = viewModelScope.launch {
            coroutineScope {
                sources.map { bean ->
                    async {
                        semaphore.withPermit {
                            val done = CompletableDeferred<Unit>()
                            pendingSearchDone.put(bean.key.orEmpty(), done)?.complete(Unit)
                            try {
                                withTimeoutOrNull(SOURCE_SEARCH_TIMEOUT_MS) {
                                    // ⚠️ 搜索必须走 `sourceViewModel` —— 本页只订阅了
                                    // `sourceViewModel.searchResult.flow`（见 init）。
                                    //
                                    // 这里原先用的是另一个 `SourceViewModel` 实例（`searchCaller`），
                                    // 它有自己的 `searchResult` 通道，响应全落进无人接收的流里：
                                    // `onSearchResult` 永不触发、`fallbackCandidates` 永远为空，
                                    // 于是「换源」面板只剩当前一条源。该实例已删除。
                                    sourceViewModel.getSearch(bean.key, title, tokenStr)
                                    done.await()
                                }
                            } finally {
                                pendingSearchDone.remove(bean.key)
                            }
                        }
                    }
                }.awaitAll()
            }
            if (tokenStr == currentTokenStr()) {
                _sourcesSearching.value = false
                if (fallbackActive && fallbackAutoSwitch && !fallbackLoadingCandidate) loadNextFallbackCandidate()
            }
        }
    }

    private fun onSearchResult(data: AbsXml?) {
        val info = data ?: return
        if (info.searchToken != currentTokenStr()) return
        pendingSearchDone.remove(info.sourceKey)?.complete(Unit)
        val videos = info.movie?.videoList.orEmpty()
        // 片名匹配用归一化比对，而不是 `name.trim() == searchTitle` 的**全等**。
        //
        // 各站点对同一部片的命名差异很大：`【国剧】云初令.全集【虞书欣】`、
        // `云初令(2026)`、`云初令 第01集` 都可能出现。用全等判断时这些源明明搜到了
        // 同一部片，却全部被丢掉 —— 表现为「搜索页有多个源，详情页换源只剩当前源」。
        // `SourceTitleMatch` 会去掉括号内容、标点空白、全集/集数后缀，并比对年份。
        val fresh = videos.filter {
            !it.id.isNullOrEmpty() &&
                SourceTitleMatch.isSameTitle(it.name, searchTitle) &&
                !usedSourceKeys.contains(it.sourceKey) &&
                it.sourceKey != sourceKey
        }.filter { candidateKeys.add(candidateKey(it)) }
        // 换源候选的取舍原来**完全没有日志**，出问题时（例如别的源明明搜到了同名片
        // 却没出现在「换源」面板里）设备上查不到任何线索。这里记下命中与丢弃的原因。
        if (videos.isNotEmpty()) {
            val dropped = videos.size - fresh.size
            AppLog.i(
                "echo-detail-switch-src key=${info.sourceKey} got=${videos.size} added=${fresh.size}" +
                    " dropped=$dropped search='$searchTitle'" +
                    " used=${usedSourceKeys.contains(info.sourceKey)}" +
                    " same=$sourceKey sample=${videos.take(3).joinToString("|") { it.name.orEmpty() }}",
            )
        }
        if (fresh.isNotEmpty()) {
            synchronized(fallbackCandidates) { fallbackCandidates.addAll(fresh) }
            publishSourceChips()
            // 入池即探测：面板只显示「确认有片源」的源，与搜索结果页口径一致。
            fresh.forEach { probeContentAvailability(it) }
            if (fallbackActive && fallbackAutoSwitch && !fallbackLoadingCandidate) loadNextFallbackCandidate()
        }
    }

    private fun currentTokenStr(): String = "detail_$searchToken"

    private fun publishSourceChips() {
        // 换源途中（`switchSource` 内）跳过中间态发布，只保留切换完成后的那次，
        // 否则面板选项会在一次点击里重排两次、看起来跳一下。
        if (suppressChipPublish) return
        val candidates = synchronized(fallbackCandidates) { fallbackCandidates.toList() }
        // 面板只列「**确实有片源**」的候选，与搜索结果页的口径对齐。
        //
        // 搜索命中只说明源站有这个条目；下架/线路被清空的条目点进去是空的。
        // 因此入池的候选先做一次静默探测（[probeContentAvailability]），
        // 只有确认有可播剧集的才进面板；探测中的先不显示，避免点进去落空。
        // 筛选规则抽在 [SourceChipFilter] 里，便于单测。
        //
        // ⚠️ 这里**不排除当前源**：排除会让面板在切换瞬间少一条、详情返回后再补回来，
        // 高度先缩后涨（用户看到「刚点的那条先消失又出现」）。当前源靠高亮区分即可。
        val visible = SourceChipFilter.visibleChips(
            candidates = candidates.map {
                SourceChipFilter.Candidate(
                    key = it.sourceKey.orEmpty(),
                    id = it.id.orEmpty(),
                )
            },
            probeOf = { ck -> probeStates[ck]?.toFilterProbe() },
            displayNameOf = { key -> ApiConfig.get().getSource(key)?.name ?: key },
        )
        _sourceChips.value = visible.map { (key, name) -> SourceChip(key, name) }
    }

    private fun ProbeState.toFilterProbe(): SourceChipFilter.Probe = when (this) {
        ProbeState.Probing -> SourceChipFilter.Probe.Probing
        ProbeState.HasContent -> SourceChipFilter.Probe.HasContent
        ProbeState.NoContent -> SourceChipFilter.Probe.NoContent
    }

    /**
     * 静默探测某个候选源是否真有片源。
     *
     * 走独立的 `detailProbeToken` 通道请求详情：**不能**复用 `detailRequestToken`，
     * 否则探测响应会被 `DetailResponseGuard.isCurrent` 当成当前详情的应答，
     * 把候选源的剧集列表渲染到页面上。
     *
     * 结论写入 [probeStates] 并触发面板刷新；失败/空响应一律视为「没有片源」。
     */
    private fun probeContentAvailability(video: Movie.Video) {
        val key = video.sourceKey.orEmpty()
        val id = video.id.orEmpty()
        if (key.isEmpty() || id.isEmpty()) return
        val ck = candidateKey(key, id)
        if (probeStates.putIfAbsent(ck, ProbeState.Probing) != null) return
        // 候选可能有十几个，全部同时探测会把站点打满、也会拖慢正在看的主详情。
        // 用小并发 + 可取消的 scope 排队。
        probeScope.launch {
            probeLimiter.withPermit {
                val token = nextDetailProbeToken()
                var settled = false
                // 结论只落一次：正常回调用它，超时兜底也用它。
                fun settle(hasContent: Boolean) {
                    if (settled) return
                    settled = true
                    probeCallbacks.remove(token)
                    probeStates[ck] = if (hasContent) ProbeState.HasContent else ProbeState.NoContent
                    AppLog.i("echo-detail-probe key=$key id=$id hasContent=$hasContent")
                    publishSourceChips()
                }
                // ⚠️ 必须先注册回调、再发请求：`getDetail` 在 Dispatchers.Main.immediate 上
                // launch，当前已在主线程时会同步跑完并投递结果 —— 那时若还没注册回调，
                // 结果就被丢掉了。
                probeCallbacks[token] = { info -> settle(info?.seriesMap?.isNotEmpty() == true) }
                AppLog.i("echo-detail-probe-send token=$token key=$key id=$id")
                // `fallback = false`：允许命中详情响应缓存 —— 之前进过的源
                // 通常已有缓存，能立刻得出「有没有片源」，不必再打一次站点。
                // ⚠️ 走 `probeCaller`（独立实例）：与主详情共用 `detailResult` 时，
                // replay=1 的通道会让两个请求的响应互相顶掉。
                probeCaller.getDetail(key, id, false, token)
                // 兜底超时：源站慢或响应丢失时按「没有片源」处理，不把面板卡住。
                // 用轮询式短等待而不是 `delay(超时)`：回调先到时能立刻让出 permit，
                // 串行队列里后面的候选不必陪着等满 8 秒。
                var waited = 0L
                while (!settled && waited < PROBE_TIMEOUT_MS) {
                    delay(PROBE_POLL_MS)
                    waited += PROBE_POLL_MS
                }
                settle(false)
            }
        }
    }

    private fun nextDetailProbeToken(): Int {
        val token = detailProbeToken
        detailProbeToken -= 1
        return token
    }

    fun candidateForKey(key: String): Movie.Video? =
        synchronized(fallbackCandidates) { fallbackCandidates.firstOrNull { it.sourceKey == key } }

    fun switchSource(video: Movie.Video) {
        stopPlaybackForSwitch()
        captureFallbackEpisode()
        detailRetryTarget = null
        usedSourceKeys.add(video.sourceKey.orEmpty())
        // 换源前把**当前看的这部片**在这个源上的条目记进候选池。
        //
        // 否则用户从源1 切到源2 之后，源1 在 `fallbackCandidates` 里从来没有过条目
        //（候选池只由「搜索到同名片」填充，而搜索会跳过当前源和已用源），
        // 面板就再也列不出源1 —— 想切回去也没入口。
        rememberCurrentAsCandidate()
        vodName = video.name ?: vodName
        vodPicture = video.pic ?: vodPicture
        // ⚠️ 用 `suppressChipPublish` 挡住 `resetEngineState` 内部那次发布。
        //
        // 那次发布发生在 `sourceKey` 还没切换时：旧源会被当成「当前源」从 chips 里剔除。
        // 紧接着下面再发一次（此时已切到新源），于是 `sourceChips` 在一次点击里**变两次**，
        // 面板选项列表随之重排两次 —— 真机上就是「点一下，菜单先缩一下再弹回来」的跳变。
        // 这里只让它变一次（切换完成后的那次）。
        suppressChipPublish = true
        try {
            resetEngineState(keepChips = true)
            loadDetail(video.id.orEmpty(), video.sourceKey.orEmpty())
        } finally {
            suppressChipPublish = false
        }
        publishSourceChips()
    }

    /**
     * 把当前正在看的这部片（当前源 + 当前 id）记进候选池，供「换源」面板列回去。
     *
     * 两个调用点：
     * - 详情加载成功时（[rememberCurrentSourceAsCandidate] 走这里）—— 让面板从一开始
     *   就包含当前源，条目数在后续切换前后保持恒定；
     * - 换源前（[rememberCurrentAsCandidate]）—— 此时当前源即将变成「用过的源」，
     *   必须留在池子里才能切回。
     */
    private fun rememberCurrentSourceAsCandidate(info: VodInfo? = null) {
        val key = sourceKey
        val id = vodId
        if (key.isEmpty() || id.isEmpty()) return
        // 当前正在看的这部片必然有片源（页面已经渲染出来了），无需探测。
        probeStates[candidateKey(key, id)] = ProbeState.HasContent
        if (!candidateKeys.add(candidateKey(key, id))) return
        val video = Movie.Video()
        video.id = id
        video.sourceKey = key
        video.name = info?.name ?: vodInfo?.name ?: vodName
        video.pic = info?.pic ?: vodInfo?.pic ?: vodPicture
        synchronized(fallbackCandidates) { fallbackCandidates.add(video) }
    }

    /** 换源前调用：把即将被切走的当前源记进候选池。 */
    private fun rememberCurrentAsCandidate() = rememberCurrentSourceAsCandidate()

    private fun stopPlaybackForSwitch() {
        val info = vodInfo ?: return
        if (switchSnapshot == null) {
            switchSnapshot = SwitchSnapshot(
                info,
                vodId,
                sourceKey,
                firstsourceKey,
                vodName,
                vodPicture,
                wasPlaying = _fullScreen.value,
            )
        }
        sendCommand(PlaybackCommand.StopForSourceSwitch(str(R.string.detail_switching_source)))
    }

    private fun rollbackManualSwitch(reason: String? = null): Boolean {
        val snapshot = switchSnapshot ?: return false
        if (snapshot.vodInfo.seriesMap?.get(snapshot.vodInfo.playFlag).isNullOrEmpty()) return false
        switchSnapshot = null
        nextDetailRequestToken()
        publishVodInfo(snapshot.vodInfo)
        vodId = snapshot.vodId
        sourceKey = snapshot.sourceKey
        firstsourceKey = snapshot.firstsourceKey
        vodName = snapshot.vodName
        vodPicture = snapshot.vodPicture
        resetEngineState(keepChips = true)
        _toastEvent.tryEmit(
            if (reason.isNullOrEmpty()) {
                str(R.string.detail_switch_failed)
            } else {
                str(R.string.detail_switch_failed_reason, reason)
            },
        )
        _pageState.value = PageState.Ready
        bumpRevision()
        applyPlaybackEntry(DetailPlaybackEntry.SwitchRollback, resumable = snapshot.wasPlaying)
        return true
    }

    private fun enterEmpty(msg: String? = null) {
        sendCommand(PlaybackCommand.ClearSourceSwitchTip)
        AppLog.i("echo-detail-empty-state msg=$msg key=$sourceKey id=$vodId")
        // 诊断：空态会覆盖整个详情页（用户看到「暂无片源」）。附带调用栈，
        // 用于区分「真的拉取失败」与「被某个交互意外触发」。
        AppLog.i("echo-detail-empty-stack: " + runCatching {
            Throwable().stackTrace
                .drop(1)
                .take(8)
                .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        }.getOrDefault("unavailable"))
        // 历史入口（autoPlay）走到空态 = 详情拉不到，但本地可能整组都缓存过。
        // 这时进详情页什么都看不了，而本地文件一定能播 ⇒ 转缓存播放页，
        // 行为与「缓存页进入播放」一致（`startFromCache` 带 `cacheMode`，选集默认只看缓存集）。
        //
        // ⚠️ **只有真的跳到缓存播放页时才清 `autoPlayPending`**：空态本身不是「消费掉待起播」，
        // 用户点了重试、详情恢复后仍应按历史入口自动起播（小窗）。早先在这里无条件清掉，
        // 导致「重试成功但小窗不自动播放」。
        if (autoPlayPending) {
            cacheFallbackJob?.cancel()
            cacheFallbackJob = viewModelScope.launch {
                if (playCacheIfAvailable()) {
                    autoPlayPending = false
                    return@launch
                }
                _pageState.value = PageState.Empty(msg)
            }
            return
        }
        _pageState.value = PageState.Empty(msg)
    }

    /**
     * 详情不可用时，若本组存在已缓存的集，请求转到缓存播放页。
     *
     * ⚠️ **不在 VM 里 `startActivity`**：VM 只能拿到 Application context，用它起 Activity
     * 必须补 `NEW_TASK`，漏了就是 `AndroidRuntimeException` 直接崩（2026-12-12 真机白屏退出）。
     * 这里只把「播哪一组、从第几集」投给 UI 层，由持有 Activity 的 Compose 侧执行跳转。
     *
     * 起始集按历史集名对齐（缓存条目存源站集号，历史里只有集名可信），
     * 与 `PlaybackActivity.buildVodFromCache` 的 `episodeIndex` 口径一致。
     *
     * @return true = 已有缓存可播，调用方不要再进入空态。
     */
    private suspend fun playCacheIfAvailable(): Boolean {
        val id = vodId
        val key = sourceKey
        if (id.isEmpty()) return false
        val episodes = withContext(Dispatchers.IO) {
            runCatching { AppGraph.offlineRepository.completedEpisodes() }.getOrDefault(emptyList())
        }
        val done = episodes.filter {
            it.sourceKey.orEmpty() == key && it.vodId.orEmpty() == id &&
                it.status == OfflineEpisode.STATUS_DONE &&
                !it.localFilePath.isNullOrEmpty()
        }
        if (done.isEmpty()) return false
        val playable = OfflinePlayback.doneEpisodes(done)
        if (playable.isEmpty()) return false
        val targetName = historyResumeEpisode
        // `targetName` 是历史记录里的**源站原名**（`playNoteRaw`），只能跟 `episodeNameRaw` 比；
        // `episodeName` 是下载当时的显示名（可能已净化），旧行没有原名时才回落。
        val startIndex = playable.firstOrNull { (it.episodeNameRaw ?: it.episodeName) == targetName }?.episodeIndex
            ?: playable.firstOrNull { it.episodeIndex == vodInfo?.playIndex }?.episodeIndex
            ?: playable.first().episodeIndex
        val groupKey = playable.first().groupKey()
        AppLog.i("echo-detail-cache-fallback key=$key id=$id index=$startIndex")
        _toastEvent.tryEmit(str(R.string.offline_playing_cache))
        _cachePlayEvent.tryEmit(CachePlayRequest(groupKey, startIndex))
        return true
    }

    fun startFallbackAfterLinesExhausted(): Boolean = startFallbackIfNeeded(auto = true, fromLinesExhausted = true)

    private fun startFallbackIfNeeded(auto: Boolean, fromLinesExhausted: Boolean = false): Boolean {
        val currentSource = ApiConfig.get().getSource(sourceKey)
        if (currentSource != null && !currentSource.isChangeable()) return false
        if (fallbackActive) return true
        val title = (if (vodInfo?.name.isNullOrEmpty()) vodName else vodInfo?.name).orEmpty().trim()
        if (title.isEmpty()) return false
        fallbackKeepCurrentDetail = fromLinesExhausted && vodInfo != null && !vodInfo?.seriesMap.isNullOrEmpty()
        captureFallbackEpisode()
        searchTitle = title
        usedSourceKeys.add(sourceKey)
        fallbackActive = true
        fallbackAutoSwitch = auto
        triedKeys.add(candidateKey(sourceKey, vodId))
        loadNextFallbackCandidate()
        return fallbackActive
    }

    private fun loadNextFallbackCandidate() {
        // ⚠️ 只**挑**候选，不从 `fallbackCandidates` 里删除。
        //
        // 原先这里 `removeAt(index)`，被自动兜底试过的源就从列表里消失了 ——
        // 而「换源」面板正是渲染这份列表，于是自动切过几次后，面板条目越来越少，
        // 与「搜索页能搜到几个源」彻底对不上。
        // 去重交给 `usedSourceKeys` / `triedKeys`，它们本来就是干这个的。
        val video = synchronized(fallbackCandidates) {
            fallbackCandidates.firstOrNull {
                isAutoSwitchable(it.sourceKey.orEmpty()) &&
                    !usedSourceKeys.contains(it.sourceKey) &&
                    !triedKeys.contains(candidateKey(it))
            }
        }
        if (video == null || !triedKeys.add(candidateKey(video))) {
            publishSourceChips()
            if (!_sourcesSearching.value) finishFallbackWithoutResult()
            return
        }
        usedSourceKeys.add(video.sourceKey.orEmpty())
        vodName = video.name ?: vodName
        vodPicture = video.pic ?: vodPicture
        fallbackLoadingCandidate = true
        fallbackActive = true
        fallbackAutoSwitch = true
        publishSourceChips()
        scheduleDetailTimeout()
        loadDetailInternal(video.id.orEmpty(), video.sourceKey.orEmpty(), detailRequestToken)
    }

    private fun isAutoSwitchable(key: String): Boolean {
        if (key.isEmpty()) return false
        val source = ApiConfig.get().getSource(key) ?: return false
        return source.isChangeable()
    }

    private fun loadDetailInternal(vid: String, key: String, requestToken: Int) {
        vodId = vid
        sourceKey = key
        firstsourceKey = key
        refreshCollectState(sourceKey, vodId)
        sourceViewModel.getDetail(sourceKey, vodId, true, requestToken)
    }

    private fun finishFallbackWithoutResult() {
        val keep = fallbackKeepCurrentDetail
        resetEngineState(keepChips = true)
        if (!keep && rollbackManualSwitch()) return
        if (!keep && _pageState.value != PageState.Ready) {
            enterEmpty()
        }
    }

    private fun scheduleDetailTimeout() {
        if (detailTimeoutScheduled) return
        detailTimeoutScheduled = true
        detailTimeoutJob = viewModelScope.launch {
            delay(DETAIL_FALLBACK_DETAIL_TIMEOUT_MS)
            detailTimeoutScheduled = false
            if (fallbackLoadingCandidate) {
                fallbackLoadingCandidate = false
                sourceViewModel.cancelDetail()
                loadNextFallbackCandidate()
            }
        }
    }

    private fun cancelDetailTimeout() {
        detailTimeoutScheduled = false
        detailTimeoutJob?.cancel()
        detailTimeoutJob = null
        detailRetryJob?.cancel()
        detailRetryJob = null
    }

    private fun captureFallbackEpisode() {
        val info = vodInfo
        fallbackEpisode = null
        fallbackEpisodeIndex = -1
        if (info?.seriesMap == null || info.playFlag.isNullOrEmpty()) return
        val list = info.seriesMap?.get(info.playFlag) ?: return
        if (list.isEmpty()) return
        fallbackEpisodeIndex = info.playIndex.coerceIn(0, list.size - 1)
        fallbackEpisode = list[fallbackEpisodeIndex]
    }

    /**
     * 把历史记录里的集号折算到当前详情的线路。
     *
     * 两种失效场景：
     * ① 记录里的线路在当前详情中不存在（跨源/跨线路）—— 用集名在全线路里找同名集；
     * ② 线路纵向对不上，但集名能匹配 —— 换成匹配到的那条线路与下标。
     * 都找不到才保留原值（至少不会比丢掉记录更差）。
     *
     * 集名匹配必须走「集号优先 + 归一化包含」：历史里存的常是 `第12集`，
     * 而源站集名是 `[825.87MB] 斗破第3季 第12集_4K.mp4`，精确相等永远命中不了。
     *
     * @param allowLineSwitch 是否允许为了匹配集名而**换线路**。只有历史入口可以；
     * 在线/缓存入口只做同线路内的下标校准，避免默认线路被悄悄换掉。
     */
    private fun resolveHistoryResume(info: VodInfo, allowLineSwitch: Boolean): VodInfo {
        val episodeName = historyResumeEpisode?.takeIf { it.isNotEmpty() } ?: return info
        val target = EpisodeMatcher.extractEpisodeNumber(episodeName)
        val flag = info.playFlag

        fun matchIndex(list: List<VodInfo.VodSeries>): Int {
            if (target > 0) {
                val byNumber = list.indexOfFirst { EpisodeMatcher.extractEpisodeNumber(it.name) == target }
                if (byNumber >= 0) return byNumber
            }
            val exact = list.indexOfFirst { it.name == episodeName }
            if (exact >= 0) return exact
            val key = episodeName.trim()
            if (key.isEmpty()) return -1
            return list.indexOfFirst { series ->
                val name = series.name.orEmpty()
                name.contains(key) || key.contains(name)
            }
        }

        val current = info.seriesMap?.get(flag)
        if (!current.isNullOrEmpty()) {
            val index = matchIndex(current)
            if (index >= 0) {
                if (index != info.playIndex) {
                    AppLog.i("echo-detail resume by episode=$episodeName index=$index")
                }
                return info.copy(playIndex = index)
            }
        }
        for ((candidateFlag, candidateList) in info.seriesMap.orEmpty()) {
            if (candidateFlag == flag) continue
            // 非历史入口只做「同线路内的下标校准」：用户从在线入口进详情页，
            // 默认线路不该被历史里的另一条线路悄悄替换掉。
            if (!allowLineSwitch) break
            val index = matchIndex(candidateList)
            if (index >= 0) {
                AppLog.i("echo-detail resume switch line=$candidateFlag index=$index episode=$episodeName")
                return info.copy(playFlag = candidateFlag, playIndex = index)
            }
        }
        return info
    }

    private fun restoredSelection(info: VodInfo): Pair<String?, Int> {        val episode = fallbackEpisode
        if (episode == null || fallbackEpisodeIndex < 0 || info.seriesMap == null) {
            return info.playFlag to info.playIndex
        }
        val preferredFlag = info.playFlag
        val preferredList = info.seriesMap?.get(preferredFlag)
        var matched = findMatchingEpisodeIndex(episode, preferredList)
        if (matched >= 0) {
            return preferredFlag to matched
        }
        for (flag in info.seriesFlags.orEmpty()) {
            if (flag.name.isNullOrEmpty() || flag.name == preferredFlag) continue
            matched = findMatchingEpisodeIndex(episode, info.seriesMap?.get(flag.name))
            if (matched >= 0) {
                return flag.name to matched
            }
        }
        if (preferredList != null && preferredList.isNotEmpty()) {
            return preferredFlag to fallbackEpisodeIndex.coerceIn(0, preferredList.size - 1)
        }
        return preferredFlag to info.playIndex
    }

    private fun resetEngineState(keepChips: Boolean) {
        fallbackActive = false
        fallbackAutoSwitch = false
        fallbackKeepCurrentDetail = false
        fallbackLoadingCandidate = false
        detailTimeoutScheduled = false
        cancelDetailTimeout()
        triedKeys.clear()
        if (!keepChips) {
            synchronized(fallbackCandidates) { fallbackCandidates.clear() }
            candidateKeys.clear()
        }
        publishSourceChips()
    }

    fun destroyEngine() {
        cancelDetailTimeout()
        sourceViewModel.cancelDetail()
        // 与 `startSourceSearch` 一致：搜索走 `sourceViewModel`，取消也要落到同一个实例上，
        // 否则会留下一个没人取消、也没人接收的搜索链。
        sourceViewModel.cancelSearch()
        // 候选源探测一并取消：页面都要销毁了，没必要再为面板项跑请求。
        probeScope.cancel()
        probeCaller.cancelDetail()
        probeStates.clear()
        probeCallbacks.clear()
        Thunder.cancelPendingParse()
    }

    private fun candidateKey(video: Movie.Video): String =
        (video.sourceKey ?: "") + "|" + (video.id ?: "")

    private fun candidateKey(key: String, id: String): String = "$key|$id"

    fun onEpisodeClick(position: Int) {
        val info = vodInfo ?: return
        val list = info.seriesMap?.get(info.playFlag) ?: return
        if (position < 0 || position >= list.size) return
        if (position != manualLineSwitchTargetIndex) manualLineSwitchPending = false
        commitVodInfo(info.copy(playIndex = position))
        onPlayRequested(DetailPlaybackEntry.Episode)
    }

    fun onFlagClick(flagName: String) {
        val info = vodInfo ?: return
        if (info.playFlag == flagName) return
        val oldList = info.seriesMap?.get(info.playFlag)
        val currentIndex = info.playIndex.coerceAtLeast(0)
        val currentSeries = oldList?.getOrNull(currentIndex)
        val newList = info.seriesMap?.get(flagName)
        val newIndex = if (newList != null && newList.isNotEmpty()) {
            findSameEpisodeIndex(currentSeries, newList, currentIndex)
        } else {
            info.playIndex
        }
        manualLineSwitchPending = true
        manualLineSwitchTargetIndex = newIndex
        _qualityOptions.value = emptyList()
        _qualitySelected.value = 0
        commitVodInfo(info.copy(playFlag = flagName, playIndex = newIndex))
    }

    /**
     * 切换选集展示顺序（正序 / 倒序）。
     *
     * ⚠️ **不再物理翻转 `seriesMap`**。以前这里是 `info.reverse()` + 翻转 `playIndex`，
     * 于是同一集的下标会随倒序状态改变（第01集可能是 0 也可能是 23），
     * 进而让播放进度键、缓存标识、历史续播、缓存命中全部错位。
     *
     * 现在倒序只作用于**展示顺序**（`EpisodePlaylist.items` 的排列），
     * `seriesMap` 永远是源站顺序，`playIndex` 永远是源站集号。
     */
    fun toggleReverse() {
        val info = vodInfo ?: return
        val list = info.seriesMap?.get(info.playFlag) ?: return
        if (list.size <= 1) return
        // commitVodInfo 会因 reverseSort 变化而重建 playlist（见 orderChanged），
        // 重建后的顺序就是连播顺序。
        commitVodInfo(info.copy(reverseSort = !info.reverseSort))
        // 落库：倒序是这部剧的观看偏好，下次进详情页 / 从缓存入口起播都要沿用。
        // 但只能更新已有记录：没播过就点倒序不应凭空生成历史。
        updateHistoryIfExists()
    }

    /**
     * 剧集名净化开关（全局偏好，默认开启）。
     *
     * ⚠️ 只影响**展示**与**下载时写入的集名快照**：
     * `seriesMap` 本身不动（集名是历史续播 / 缓存命中 / 弹幕字幕缓存键的对齐依据），
     * 已入库的 `OfflineEpisode.episodeName` 也不会被改写 —— 关掉开关只让界面回到原始名，
     * 已下载的剧名保持下载当时的样子（用户明确要求的边界）。
     */
    private val _cleanEpisodeName = MutableStateFlow(OfflineNotice.cleanEpisodeName())
    val cleanEpisodeName: StateFlow<Boolean> = _cleanEpisodeName.asStateFlow()

    /** 净化开关的版本号：网格订阅它才能在切换后**立即**重排文本。 */
    private val _cleanEpoch = MutableStateFlow(0)
    val cleanEpoch: StateFlow<Int> = _cleanEpoch.asStateFlow()

    fun toggleCleanEpisodeName() {
        val next = !_cleanEpisodeName.value
        _cleanEpisodeName.value = next
        OfflineNotice.setCleanEpisodeName(next)
        // ⚠️ 光改 StateFlow 不够：选集网格的 `name` 是普通参数，`itemsIndexed` 的 key 没变，
        // LazyRow 不会重新取文本（真机表现：切了要退出重进才生效）。
        // 这里再推一个版本号，让订阅它的网格强制重组。
        _cleanEpoch.value = _cleanEpoch.value + 1
        rebuildPlaylist()
        bumpRevision()
        // 过渡提示：一眼确认当前是开还是关（开关态只体现在胶囊配色，容易被忽略）。
        _toastEvent.tryEmit(
            str(if (next) R.string.detail_episode_clean_on else R.string.detail_episode_clean_off),
        )
    }

    /** 按当前开关把这个集名换成展示用名字；关闭时原样返回。 */
    fun displayEpisodeName(
        name: String?,
        episodeNames: List<String?>? = null,
        index: Int = -1,
    ): String? {
        if (!_cleanEpisodeName.value) return name
        return EpisodeNameCleaner.clean(name, episodeNames, index)
    }

    /**
     * 长按剧集卡：把**站点原始集名**复制到剪贴板。
     *
     * 复制的是原始名（未净化），这样用户能拿到站点上的完整名字去别处搜索 / 比对。
     * 提示不再走系统 Toast —— 长 ASCII 集名的断行由系统决定，会被切成半截；
     * 改由剧集卡在长按期间自己盖一层原文浮层（`EpisodeRawNameOverlay`）。
     */
    fun copyEpisodeRawName(name: String?) {
        val raw = name?.trim().orEmpty()
        if (raw.isEmpty()) return
        val context = AppContextHolder.context() ?: return
        try {
            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            manager?.setPrimaryClip(ClipData.newPlainText("episode_name", raw))
        } catch (th: Throwable) {
            AppLog.e("DetailViewModel", "copy episode name failed: " + th, th)
        }
    }

    fun toggleCollect() {
        val info = vodInfo ?: return
        val key = sourceKey
        if (_collected.value) {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    AppGraph.collectRepository.deleteVodCollect(key, info)
                } catch (th: Throwable) {
                    AppLog.e("DetailViewModel", "collect delete failed: " + th, th)
                }
            }
            _toastEvent.tryEmit(str(R.string.toast_removed_from_collect))
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    AppGraph.collectRepository.insertVodCollect(key, info)
                } catch (th: Throwable) {
                    AppLog.e("DetailViewModel", "collect insert failed: " + th, th)
                }
            }
            _toastEvent.tryEmit(str(R.string.toast_added_to_collect))
        }
        _collected.value = !_collected.value
    }

    fun saveFollow(days: Set<Int>, hour: Int) {
        val info = vodInfo ?: return
        val key = sourceKey
        val vid = vodId
        viewModelScope.launch(Dispatchers.IO) {
            try {
                AppGraph.followRepository.upsert(key, info, days, hour)
                val record = AppGraph.followRepository.find(key, vid)
                withContext(Dispatchers.Main) { _follow.value = record }
            } catch (th: Throwable) {
                AppLog.e("DetailViewModel", "follow save failed: " + th, th)
            }
        }
        _toastEvent.tryEmit(str(R.string.toast_follow_saved))
    }

    private fun updateQualityOptions(result: org.json.JSONObject?) {
        val options = ArrayList<String>()
        try {
            val value = result?.opt("url")
            val urls = when (value) {
                is org.json.JSONArray -> value
                is String -> org.json.JSONArray(value)
                else -> null
            }
            if (urls != null) {
                var i = 0
                while (i + 1 < urls.length()) {
                    options.add(urls.optString(i))
                    i += 2
                }
            }
        } catch (ignored: Throwable) {
            AppLog.d("DetailViewModel", "quality url list parse failed, keep empty options")
        }
        if (options == _qualityOptions.value) return
        _qualityOptions.value = options
        _qualitySelected.value = 0
    }

    fun switchQuality(position: Int) {
        sendCommand(PlaybackCommand.SelectQuality(position))
    }

    fun onQualitySelectionAccepted(position: Int) {
        _qualitySelected.value = position
    }

    private fun sendCommand(command: PlaybackCommand) {
        playbackCommandChannel.trySend(command)
    }

    private fun observeUiEvents() {
        viewModelScope.launch {
            UiEvents.changes.collect { change ->
                if (change is UiChange.PlaybackStarted) onPlaybackStarted()
            }
        }
    }

    private fun onPlaybackStarted() {
        val info = vodInfo ?: return
        val playing = PlaybackService.peek()?.controller()?.vod() ?: return
        // 只按 id：缓存入口的 sourceKey 与详情接口返回的可能不同。
        if (playing.id != info.id) return
        // 集号必须比：这是「真正开始播这一集才算看过」的门槛。
        if (playing.playFlag != info.playFlag || playing.playIndex != info.playIndex) return
        val controller = PlaybackService.peek()?.controller() ?: return
        if (!controller.isSameStartedContent()) return
        AppLog.i("echo-history insert on playback-started key=" + sourceKey + "|" + vodId)
        insertVod()
    }

    fun syncEpisodeAfterMusicReturn() {
        val info = vodInfo ?: return
        val playing = PlaybackService.peek()?.controller()?.vod() ?: return
        if (playing.id != info.id) return
        if (playing.playFlag == info.playFlag && playing.playIndex == info.playIndex) return
        syncPlayingVodInfo(playing)
    }

    suspend fun isVideoCollected(video: Movie.Video): Boolean = withContext(Dispatchers.IO) {
        AppGraph.collectRepository.isVodCollect(video.sourceKey, video.id)
    }

    fun toggleVideoCollect(video: Movie.Video, toCollect: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            if (toCollect) {
                AppGraph.collectRepository.insertVodCollect(video.sourceKey, toVodInfo(video))
            } else {
                AppGraph.collectRepository.deleteVodCollect(video.sourceKey, toVodInfo(video))
            }
        }
    }

    /**
     * 自动起播后主动同步一次 `playingVod`。
     *
     * `controller.selection` 只在**切集**时发射；首次起播不一定触发，
     * 于是小屏形态的判据 `playingVod != null` 会一直是 false（「偶现不出小窗」）。
     * 这里在起播后短延时再读一次引擎内容兜底。
     */
    private fun schedulePlayingVodSync() {
        viewModelScope.launch {
            repeat(6) {
                delay(300)
                val controller = PlaybackService.peek()?.controller()
                val playing = controller?.vod()
                if (playing != null) {
                    syncPlayingVodInfo(playing)
                    if (_playingVod.value != null) return@launch
                }
            }
        }
    }

    private fun syncPlayingVodInfo(playing: VodInfo) {
        val info = vodInfo
        if (info == null) {
            // 详情还没预热回来：选集只有离线兜底列表（压缩缓存排列，number = 压缩下标），
            // 当前集高亮跟着播放器的这个下标走（缓存入口切集后再打开面板也不会高亮错位）。
            if (vodId.isEmpty() || playing.id.orEmpty() != vodId) return
            val index = playing.playIndex.coerceAtLeast(0)
            if (index == offlinePlayIndex) return
            offlinePlayIndex = index
            val current = _playlist.value
            if (current != null && current.cacheMode) {
                val number = current.items.getOrNull(index)?.number ?: return
                if (current.currentNumber != number) {
                    _playlist.value = current.copy(currentNumber = number)
                }
            }
            return
        }
        // 只按 id 判定是否同一部剧：`sourceKey` 不可靠 —— 历史/缓存记录里的 sourceKey
        // 与详情接口返回的可能不同（同一部剧在不同源命中），严格比较会让
        // `playingVod` 一直是 null，表现为「历史入口偶现不出小窗」。
        if (playing.id != info.id) {
            _playingVod.value = null
            return
        }
        _playingVod.value = playing
        val newFlag = playing.playFlag
        if (newFlag.isNullOrEmpty() || info.seriesMap?.containsKey(newFlag) != true) return
        val newList = info.seriesMap?.get(newFlag) ?: return
        if (newList.isEmpty()) return
        val playingList = playing.seriesMap?.get(newFlag)
        val playingSeries = playingList?.getOrNull(playing.playIndex.coerceIn(0, playingList.size - 1))
        val newIndex = findSameEpisodeIndex(playingSeries, newList, playing.playIndex)
        val cfg = playing.playerCfg ?: info.playerCfg
        commitVodInfo(
            info.copy(
                playFlag = newFlag,
                playIndex = newIndex,
                playerCfg = cfg,
                playNote = playNoteOf(info, newFlag, newIndex),
            ),
        )
        AppLog.i("echo-detail sync -> $newFlag/$newIndex")
    }

    private fun insertVod() {
        val info = vodInfo ?: return
        EpisodeTotals.putFromVod(info)
        HistoryWriter.write(firstsourceKey, info.copy(playNote = playNoteOf(info, info.playFlag, info.playIndex)))
    }

    private fun updateHistoryIfExists() {
        val info = vodInfo ?: return
        EpisodeTotals.putFromVod(info)
        HistoryWriter.writeIfExists(firstsourceKey, info.copy(playNote = playNoteOf(info, info.playFlag, info.playIndex)))
    }

    private fun playNoteOf(info: VodInfo, flag: String?, index: Int): String {
        return try {
            info.seriesMap?.get(flag)?.get(index)?.name ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * 交给统一播放页的快照。
     *
     * 带上全量剧集（`seriesFlags` / `seriesMap`），播放页据此直接起播、切集与连播，
     * 不需要为了播放再请求一次详情。
     */
    fun snapshotForPlayback(): VodInfo? {
        val info = vodInfo ?: return null
        return info.copy(
            playNote = playNoteOf(info, info.playFlag, info.playIndex),
            seriesFlags = copySeriesFlags(info.seriesFlags),
            seriesMap = copySeriesMap(info.seriesMap),
            sourceKey = firstsourceKey.ifEmpty { info.sourceKey },
        )
    }

    fun preparePlaySession(): PlaybackSession? {
        val info = vodInfo ?: return null
        val list = info.seriesMap?.get(info.playFlag) ?: return null
        if (list.isEmpty()) return null
        val preview = info.copy(
            playNote = playNoteOf(info, info.playFlag, info.playIndex),
            seriesFlags = copySeriesFlags(info.seriesFlags),
            seriesMap = copySeriesMap(info.seriesMap),
        )
        return PlaybackSession(preview, sourceKey, consumeManualLineSwitch())
    }

    private fun copySeriesFlags(flags: ArrayList<VodInfo.VodSeriesFlag>?): ArrayList<VodInfo.VodSeriesFlag>? {
        if (flags == null) return null
        val copy = ArrayList<VodInfo.VodSeriesFlag>(flags.size)
        for (flag in flags) {
            copy.add(VodInfo.VodSeriesFlag(flag.name))
        }
        return copy
    }

    private fun copySeriesMap(
        map: LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>?,
    ): LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>? {
        if (map == null) return null
        val copy = LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>()
        for ((flag, list) in map) {
            val items = ArrayList<VodInfo.VodSeries>(list.size)
            for (series in list) {
                items.add(VodInfo.VodSeries(series.name, series.url))
            }
            copy[flag] = items
        }
        return copy
    }

    /**
     * 跨线路切集时，用「同名集」把下标折算到目标线路。
     *
     * 委托给 [EpisodeMatcher]（已包含季号排除），避免这里和 data 层各写一份
     * 解析规则 —— 两份规则一旦分叉，就会出现「播放器在第 N 集、选集高亮第 M 集」。
     */
    private fun findSameEpisodeIndex(current: VodInfo.VodSeries?, target: List<VodInfo.VodSeries>, fallback: Int): Int =
        EpisodeMatcher.sameEpisodeIndex(current, target, fallback)

    private fun findMatchingEpisodeIndex(current: VodInfo.VodSeries?, target: List<VodInfo.VodSeries>?): Int {
        if (target.isNullOrEmpty()) return -1
        if (target.size == 1) return 0
        if (current == null || current.name.isNullOrEmpty()) return -1
        val currentEpisode = EpisodeMatcher.extractEpisodeNumber(current.name)
        var matched = -1
        var best = 0
        target.forEachIndexed { i, series ->
            val score = EpisodeMatcher.episodeMatchScore(current.name, currentEpisode, series.name)
            if (score > best) {
                best = score
                matched = i
            }
        }
        return matched
    }

    private fun episodeMatchScore(currentName: String?, currentEpisode: Int, targetName: String?): Int =
        EpisodeMatcher.episodeMatchScore(currentName, currentEpisode, targetName)

    private fun extractEpisodeNumber(name: String?): Int = EpisodeMatcher.extractEpisodeNumber(name)

    override fun onCleared() {
        destroyEngine()
        super.onCleared()
    }

    companion object {
        private val SEARCH_SEQ = java.util.concurrent.atomic.AtomicInteger(0)

        private const val DETAIL_FALLBACK_DETAIL_TIMEOUT_MS = 6000L

        /**
         * 「全部剧集」加载的整体上限（下限值；源站超时更长时以源站超时为准，见
         * [playlistDetailTimeoutMs]）。
         *
         * 断网时详情请求可能不报错、也不返回（DNS/连接一直挂着），只订阅状态永远等不到
         * 「失败」那一帧 ⇒ 面板一直转圈。超过这个时长一律按失败处理，给用户重试的出口。
         */
        private const val PLAYLIST_DETAIL_TIMEOUT_MS = 12_000L

        /** 源站超时之上额外留的收尾缓冲（请求正常结束后才会回调，这一段是余量）。 */
        private const val PLAYLIST_DETAIL_TIMEOUT_BUFFER_MS = 2_000L

        /** 超时后仍等待详情晚到的窗口：弱网下请求可能只是慢，回来就要自动展示。 */
        private const val PLAYLIST_LATE_ARRIVAL_TIMEOUT_MS = 30_000L
        private const val DETAIL_RETRY_DELAY_MS = 700L
        private const val BOOTSTRAP_RETRY_TIMEOUT_MS = 20_000L
        private const val SOURCE_SEARCH_TIMEOUT_MS = 30_000L
        private const val SOURCE_SEARCH_CONCURRENCY = 6

        /**
         * 候选源「有没有片源」的探测超时。
         *
         * 比搜索超时短得多：它只是决定面板里**要不要多列一项**，
         * 慢的源直接当作「暂时不确定」不显示即可，不该拖住面板。
         */
        private const val PROBE_TIMEOUT_MS = 8_000L

        /** 探测等待的轮询粒度：决定「回调先到」时多久能让出串行队列。 */
        private const val PROBE_POLL_MS = 120L

        private const val SOURCE_EMPTY_MSG = "数据列表" // i18n: keep(源错误消息判据值,只比较不展示)

        internal fun isSourceErrorMsg(msg: String?): Boolean =
            !msg.isNullOrEmpty() && msg != SOURCE_EMPTY_MSG
    }
}
