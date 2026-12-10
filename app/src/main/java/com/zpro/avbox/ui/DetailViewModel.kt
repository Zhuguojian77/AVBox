package com.zpro.avbox.ui

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zpro.avbox.R
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.event.UiChange
import com.zpro.avbox.event.UiEvents
import com.zpro.avbox.bean.AbsXml
import com.zpro.avbox.bean.EpisodeItem
import com.zpro.avbox.bean.EpisodePlaylist
import com.zpro.avbox.bean.Movie
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.offline.OfflineNetwork
import com.zpro.avbox.offline.OfflineNotice
import com.zpro.avbox.offline.OfflinePlayback
import com.zpro.avbox.offline.OfflineTaskManager
import com.zpro.avbox.data.EpisodeTotals
import com.zpro.avbox.data.EpisodeMatcher
import com.zpro.avbox.data.HistoryWriter
import com.zpro.avbox.data.VodFollow
import com.zpro.avbox.net.SearchHelper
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
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.LanguageManager
import com.zpro.avbox.sourcedata.Thunder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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

    /**
     * 选集面板是否只看缓存集。
     *
     * 初始值跟随入口：从缓存入口进来为 true、从在线入口为 false（需求 4 / 5），
     * 面板里的「全部 / 缓存」可随时覆盖。对外只经 [playlist]`.cacheMode` 暴露。
     */
    private var cacheModeOnly = false

    private val _playlist = MutableStateFlow<EpisodePlaylist?>(null)

    /** 选集面板的数据（展示顺序 + 缓存标识）。 */
    val playlist = _playlist.asStateFlow()
    private val _offlineQueueCount = MutableStateFlow(0)
    val offlineQueueCount = _offlineQueueCount.asStateFlow()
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

    private val playbackCommandChannel = Channel<PlaybackCommand>(Channel.BUFFERED)
    val playbackCommands: Flow<PlaybackCommand> = playbackCommandChannel.receiveAsFlow()

    var vodInfo: VodInfo? = null; private set
    var vodId = ""; private set
    var sourceKey = ""; private set
    var firstsourceKey = ""; private set

    private var manualLineSwitchPending = false

    private var manualLineSwitchTargetIndex = -1

    private var vodName = ""
    private var vodPicture = ""
    private var fromCollect = false

    /** 历史入口：详情就绪后直接起播（小屏），不弹全屏。 */
    private var autoPlayPending = false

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

    private val fallbackCandidates = ArrayList<Movie.Video>()
    private val candidateKeys = HashSet<String>()
    private val triedKeys = HashSet<String>()
    private val usedSourceKeys = HashSet<String>()
    private val semaphore = Semaphore(SOURCE_SEARCH_CONCURRENCY)
    private val pendingSearchDone = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val searchCaller = SourceViewModel()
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

    init {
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
                        controller.persistedPlayerCfg.collect { cfg ->
                            val playing = controller.vod() ?: return@collect
                            val info = vodInfo ?: return@collect
                            if (playing.id != info.id) return@collect
                            if (cfg != null && info.playerCfg != cfg) {
                                commitVodInfo(info.copy(playerCfg = cfg))
                                insertVod()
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
        resetContentState()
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
        // 只有历史入口（autoPlay）才启用小屏播放区：在线入口点播放是「直接进播放页」，
        // 回来后应回到大海报 Hero，不该出现小窗。
        _smallPlayerEnabled.value = target.autoPlay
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
    }

    private fun resetContentState() {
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
        _pageState.value = PageState.Loading
        fallbackEpisode = null
        fallbackEpisodeIndex = -1
        usedSourceKeys.clear()
        detailRetryTarget = null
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
            observeOfflineIndices()
        } else if (selectionChanged || orderChanged) {
            rebuildPlaylist()
        }
    }

    private fun publishVodInfo(info: VodInfo?) {
        vodInfo = info
        _vodUi.value = info?.let { VodUiSnapshot(0, it) }
        _offlineCachedIndices.value = emptySet()
        observeOfflineIndices()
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
        val list = _playlist.value ?: return null
        if (list.items.isEmpty()) return null
        // 「全部 / 缓存」切换的可用性看**缓存条目本身**，不看当前列表里有没有缓存集：
        // 否则在「全部」视图且当前线路没缓存时按钮会消失，用户就再也切不回去了。
        return EpisodeSheetState(
            playlist = list,
            title = episodeSheetTitle(),
            canSwitchToCache = hasAnyCachedEpisode(),
            qualityOptions = _qualityOptions.value,
            qualitySelected = _qualitySelected.value,
            onSelectQuality = { position -> switchQuality(position) },
            onToggleCacheMode = { toggleEpisodeCacheMode() },
            loading = _playlistLoading.value,
            // 详情页里的选集面板：点了就**在本页小屏里切集**，不是再开一次播放页。
            onSelect = { number -> playEpisodeNow(number) },
        )
    }

    /**
     * 当前线路是否存在可播放的缓存集（不依赖当前展示的视图）。
     *
     * 详情页未起播时的兜底面板（`DetailEpisodeSheetFallback`）要在组合期调用它，
     * 所以放宽到模块内可见：调用方需订阅 [cacheEpoch]，缓存完成/删除后才会重算。
     */
    internal fun hasAnyCachedEpisode(): Boolean {
        val flag = vodInfo?.playFlag ?: return false
        return offlineEpisodes.value.any {
            it.sourceKey == sourceKey && it.vodId == vodId && it.flag == flag &&
                it.status == OfflineEpisode.STATUS_DONE
        }
    }

    /**
     * 当前线路已缓存完成的**集名**集合。
     *
     * 缓存标识一律按集名判断：倒序会把 `seriesMap` 整体翻转，
     * 下标（`episodeIndex` / `playIndex`）与「哪一集」的对应关系随之改变。
     */
    fun cachedEpisodeNames(): Set<String> {
        val flag = vodInfo?.playFlag ?: return emptySet()
        return offlineEpisodes.value
            .asSequence()
            .filter {
                it.sourceKey == sourceKey && it.vodId == vodId && it.flag == flag &&
                    it.status == OfflineEpisode.STATUS_DONE
            }
            .mapNotNull { it.episodeName?.takeIf { name -> name.isNotEmpty() } }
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

    /** 当前线路已缓存完成的集下标（弹层里显示为不可选）。 */
    private fun observeOfflineIndices() {
        if (vodId.isEmpty()) {
            _offlineCachedIndices.value = emptySet()
            _offlineQueueCount.value = 0
            rebuildPlaylist()
            return
        }
        val cached = offlineEpisodes.value
        _offlineCachedIndices.value = cached
            .filter {
                it.sourceKey == sourceKey && it.vodId == vodId && it.flag == vodInfo?.playFlag &&
                    it.status == OfflineEpisode.STATUS_DONE
            }
            .map { it.episodeIndex }
            .toSet()
        _offlineQueueCount.value = cached.count {
            it.sourceKey == sourceKey && it.vodId == vodId &&
                it.status != OfflineEpisode.STATUS_DONE
        }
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
            _playlist.value = null
            return
        }
        val flag = info.playFlag
        val series = info.seriesMap?.get(flag).orEmpty()
        if (series.isEmpty()) {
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
        return series.mapIndexed { index, ep ->
            val isCached = if (useNames) {
                ep.name != null && ep.name in cachedNames
            } else {
                index in cached
            }
            EpisodeItem(name = ep.name, number = index, cached = isCached)
        }
    }

    /** 切换「全部 / 缓存」视图（选集面板里的分段 chip）。 */
    fun toggleEpisodeCacheMode() {
        cacheModeOnly = !cacheModeOnly
        rebuildPlaylist()
    }

    private val _playlistLoading = MutableStateFlow(false)

    /** 选集列表正在为「全部剧集」拉取数据（缓存入口首次切全部时会有几秒空窗）。 */
    val playlistLoading = _playlistLoading.asStateFlow()

    fun setPlaylistLoading(loading: Boolean) {
        _playlistLoading.value = loading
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
            val targets = indices.distinct().sorted().mapNotNull { index ->
                val series = list.getOrNull(index) ?: return@mapNotNull null
                if (existing[index]?.status == OfflineEpisode.STATUS_DONE) return@mapNotNull null
                OfflineNotice.buildEpisode(
                    sourceKey = key,
                    vodId = id,
                    vodName = name,
                    vodPic = pic,
                    flag = flag,
                    episodeIndex = index,
                    episodeName = series.name,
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
                _offlineSheet.value = false
                _toastEvent.tryEmit(str(R.string.offline_enqueued, targets.size))
                observeOfflineIndices()
            }
        }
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
        vodId = vid.orEmpty()
        sourceKey = key.orEmpty()
        firstsourceKey = sourceKey
        usedSourceKeys.add(firstsourceKey)
        refreshCollectState(sourceKey, vodId)
        if (DetailResponseGuard.isUnloadableTarget(vodId, ApiConfig.get().getSource(sourceKey) == null)) {
            onDetailUnavailable()
            return
        }
        _pageState.value = PageState.Loading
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

    fun retry() {
        if (vodId.isEmpty()) return
        detailRetryTarget = null
        loadDetail(vodId, sourceKey)
        if (searchTitle.isNotEmpty() && !_sourcesSearching.value) startSourceSearch()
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
            var info = VodInfo.fromVideo(detailVideo)
            info = info.copy(sourceKey = detailVideo.sourceKey)
            sourceKey = detailVideo.sourceKey ?: sourceKey

            val recordKey = sourceKey
            val recordId = vodId
            viewModelScope.launch {
                val record = withContext(Dispatchers.IO) {
                    if (HistoryHelper.isIncognito()) null else AppGraph.historyRepository.getVodInfo(recordKey, recordId)
                }
                if (detailToken != detailBuildToken || sourceKey != recordKey || vodId != recordId) return@launch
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
                    historyResumeEpisode = record.playNote.takeIf { it.isNotEmpty() }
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
                if (keepFlag != null && info.seriesMap?.containsKey(keepFlag) == true) {
                    info = info.copy(
                        playFlag = keepFlag,
                        playIndex = (keepIndex ?: 0).coerceIn(0, (info.seriesMap?.get(keepFlag)?.size ?: 1) - 1),
                    )
                }
                val restored = restoredSelection(info)
                info = info.copy(playFlag = restored.first, playIndex = restored.second)
                resetEngineState(keepChips = true)
                val playingList = info.seriesMap?.get(info.playFlag)
                // 按「上次那一集的集名」把集号折算到当前线路。
                //
                // ⚠️ 必须放在**所有**下标改写之后（reverse / keepFlag / restoredSelection），
                // 否则前面任何一步都会把折算结果覆盖掉 —— 这就是「偶现不恢复到上次那一集」的原因。
                // 列表可能是倒序的，但集名匹配与顺序无关，所以折算本身不受 reverse 影响。
                //
                // ⚠️ 对所有入口都做：缓存入口写进历史的是**压缩下标**，直接拿它索引全量列表
                // 会指到别的集（真机：缓存页播第 3 集，在线详情选中第 17 集）。
                info = resolveHistoryResume(info, allowLineSwitch = resumeFromHistory)
                if (!playingList.isNullOrEmpty()) {
                    info = info.copy(playIndex = info.playIndex.coerceIn(0, playingList.size - 1))
                }
                publishVodInfo(info)
                if (searchTitle.isEmpty() && !info.name.isNullOrEmpty()) {
                    searchTitle = info.name.orEmpty().trim()
                    startSourceSearch()
                }
                vodName = detailVideo.name ?: vodName
                if (!playingList.isNullOrEmpty()) switchSnapshot = null
                _pageState.value = PageState.Ready
                bumpRevision()
                if (playingList.isNullOrEmpty()) {
                    if (retryDetailOnce("no-line")) return@launch
                    AppLog.i("echo-detail-no-line key=$sourceKey id=$vodId name=${info.name}")
                    _toastEvent.tryEmit(str(R.string.detail_no_playable_content))
                } else {
                    // 历史入口：详情就绪后直接续播上次那一集，以小屏呈现（不弹全屏）。
                    if (autoPlayPending) {
                        autoPlayPending = false
                        AppLog.i("echo-detail autoplay key=$sourceKey id=$vodId index=${info.playIndex}")
                        _playSignal.value += 1
                        schedulePlayingVodSync()
                    }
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
        val checked = SearchHelper.getSourcesForSearch()
        val home = ApiConfig.get().homeSourceBean()
        val sources = ApiConfig.get().getSourceBeanList()
            .filter { it.isSearchable() && it.isQuickSearch() && (checked == null || checked.containsKey(it.key)) }
            .sortedBy { it.key != home.key }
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
                                    searchCaller.getSearch(bean.key, title, tokenStr)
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
        val fresh = videos.filter {
            !it.id.isNullOrEmpty() && it.name?.trim() == searchTitle
                    && !usedSourceKeys.contains(it.sourceKey)
                    && it.sourceKey != sourceKey
        }.filter { candidateKeys.add(candidateKey(it)) }
        if (fresh.isNotEmpty()) {
            synchronized(fallbackCandidates) { fallbackCandidates.addAll(fresh) }
            publishSourceChips()
            if (fallbackActive && fallbackAutoSwitch && !fallbackLoadingCandidate) loadNextFallbackCandidate()
        }
    }

    private fun currentTokenStr(): String = "detail_$searchToken"

    private fun publishSourceChips() {
        val candidates = synchronized(fallbackCandidates) { fallbackCandidates.toList() }
        _sourceChips.value = candidates
            .filter { !usedSourceKeys.contains(it.sourceKey) && it.sourceKey != sourceKey }
            .map { video ->
                val key = video.sourceKey.orEmpty()
                SourceChip(key, ApiConfig.get().getSource(key)?.name ?: key)
            }
            .distinctBy { it.key }
    }

    fun candidateForKey(key: String): Movie.Video? =
        synchronized(fallbackCandidates) { fallbackCandidates.firstOrNull { it.sourceKey == key } }

    fun switchSource(video: Movie.Video) {
        stopPlaybackForSwitch()
        captureFallbackEpisode()
        detailRetryTarget = null
        usedSourceKeys.add(video.sourceKey.orEmpty())
        vodName = video.name ?: vodName
        vodPicture = video.pic ?: vodPicture
        resetEngineState(keepChips = true)
        loadDetail(video.id.orEmpty(), video.sourceKey.orEmpty())
    }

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
        _pageState.value = PageState.Empty(msg)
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
        while (true) {
            val video = synchronized(fallbackCandidates) {
                val index = fallbackCandidates.indexOfFirst { isAutoSwitchable(it.sourceKey.orEmpty()) }
                if (index < 0) null else fallbackCandidates.removeAt(index)
            } ?: break
            val cKey = candidateKey(video)
            if (usedSourceKeys.contains(video.sourceKey) || !triedKeys.add(cKey)) continue
            fallbackLoadingCandidate = true
            fallbackActive = true
            fallbackAutoSwitch = true
            usedSourceKeys.add(video.sourceKey.orEmpty())
            vodName = video.name ?: vodName
            vodPicture = video.pic ?: vodPicture
            publishSourceChips()
            scheduleDetailTimeout()
            loadDetailInternal(video.id.orEmpty(), video.sourceKey.orEmpty(), detailRequestToken)
            return
        }
        publishSourceChips()
        if (!_sourcesSearching.value) finishFallbackWithoutResult()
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
        searchCaller.cancelSearch()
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
        insertVod()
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

    private fun syncPlayingVodInfo(playing: VodInfo) {        val info = vodInfo ?: return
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
        private const val DETAIL_RETRY_DELAY_MS = 700L
        private const val SOURCE_SEARCH_TIMEOUT_MS = 30_000L
        private const val SOURCE_SEARCH_CONCURRENCY = 6

        private const val SOURCE_EMPTY_MSG = "数据列表" // i18n: keep(源错误消息判据值,只比较不展示)

        internal fun isSourceErrorMsg(msg: String?): Boolean =
            !msg.isNullOrEmpty() && msg != SOURCE_EMPTY_MSG
    }
}
