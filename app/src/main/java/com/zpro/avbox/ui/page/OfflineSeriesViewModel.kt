package com.zpro.avbox.ui.page

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.api.TmdbPoster
import com.zpro.avbox.bean.TmdbPosterCache
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.EpisodeProgress
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.offline.OfflineLive
import com.zpro.avbox.offline.OfflineTaskManager
import com.zpro.avbox.offline.OfflineEpisodeOrder
import com.zpro.avbox.util.HistoryHelper
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 集数行：库里的一条缓存 + 实时进度。 */
data class OfflineEpisodeRow(
    val episode: OfflineEpisode,
    val live: OfflineLive?,
    /**
     * 该集是否已领到下载槽位（内存态，比 DB 状态更早一步）。
     *
     * `resume()` 先落库 WAITING、调度线程随后才改成 RESOLVING；中间那一帧只看 DB 会画出
     * 「等待中」的时钟图标再跳成箭头（暂停→继续时闪一下）。为 true 时按下载中渲染。
     */
    val hasSlot: Boolean = false,
    /** 该集的观看百分比（0~100，null = 没看过）：来自 [EpisodeProgress]。 */
    val watchedPercent: Int? = null,
) {
    /**
     * 已下载字节：**优先取实时进度**。
     * `offlineEpisode.downloadedBytes` 只在暂停/完成时落库，下载途中一直是 0/B 级陈旧值，
     * 直接读库会让「已下载大小」「占用」在下载过程中纹丝不动。
     */
    val liveBytes: Long
        get() = when {
            episode.status == OfflineEpisode.STATUS_DONE -> episode.totalBytes
            live != null && live.downloadedBytes > 0 -> live.downloadedBytes
            else -> episode.downloadedBytes
        }

    /** 该集总字节：实时进度给了就用，否则回落到库里的值（可能是 0）。 */
    val liveTotal: Long
        get() = when {
            episode.status == OfflineEpisode.STATUS_DONE -> episode.totalBytes
            live != null && live.totalBytes > 0 -> live.totalBytes
            else -> episode.totalBytes
        }

    /** 瞬时网速（字节/秒）；只有真正在下载时才有值。 */
    val speed: Long
        get() = if (episode.status == OfflineEpisode.STATUS_DOWNLOADING) {
            live?.bytesPerSecond ?: 0L
        } else {
            0L
        }

    /** 已领槽位的集：DB 可能还是 WAITING，但它在跑（见 [hasSlot]）。 */
    val running: Boolean
        get() = displayStatus == OfflineEpisode.STATUS_DOWNLOADING ||
            displayStatus == OfflineEpisode.STATUS_RESOLVING

    val progress: Float
        get() = when {
            episode.status == OfflineEpisode.STATUS_DONE -> 1f
            live != null && live.segmentsTotal > 0 -> live.segmentsDone.toFloat() / live.segmentsTotal
            live != null && live.totalBytes > 0 -> live.downloadedBytes.toFloat() / live.totalBytes
            episode.totalBytes > 0 -> episode.downloadedBytes.toFloat() / episode.totalBytes
            else -> 0f
        }.coerceIn(0f, 1f)

    /**
     * 总量未知（服务器没给 Content-Length / 分片数）：只能显示「不确定进度」。
     *
     * 不能退回 0% 死条，更不能拿已下载量当总量（那会直接 100%）。
     * 解析阶段不算不确定：那时还没开始下，显示 0% 更直观，也不会让进度条形态来回切换。
     */
    val indeterminate: Boolean
        get() = episode.status == OfflineEpisode.STATUS_DOWNLOADING &&
            liveTotal <= 0 && (live == null || live.segmentsTotal <= 0)

    /** 实际用于渲染的状态：已占槽位的 WAITING 视同 RESOLVING。 */
    val displayStatus: Int
        get() = if (hasSlot && episode.status == OfflineEpisode.STATUS_WAITING) {
            OfflineEpisode.STATUS_RESOLVING
        } else {
            episode.status
        }

    /**
     * 是否显示进度条。
     *
     * 除「已完成」外都显示：等待（排在队列里，可能已下了一部分）、进行中、**暂停**、失败
     * 都保留已下载比例，用户才看得出「停在哪」。完成后由播放钮表达。
     * ⚠️ 不要按状态整体隐藏：等队列时把进度条藏掉会让卡片高度来回跳。
     */
    val showsProgressBar: Boolean
        get() = episode.status != OfflineEpisode.STATUS_DONE
}

class OfflineSeriesViewModel : ViewModel(), TmdbPosterCache {

    override fun tmdbCachedPoster(name: String?, year: Int, altName: String?): String? =
        TmdbPoster.cachedPoster(name, year, altName)


    private val _rows = MutableStateFlow<List<OfflineEpisodeRow>>(emptyList())
    val rows: StateFlow<List<OfflineEpisodeRow>> = _rows.asStateFlow()

    private val _title = MutableStateFlow("")
    val title: StateFlow<String> = _title.asStateFlow()

    private val _sourceName = MutableStateFlow("")
    val sourceName: StateFlow<String> = _sourceName.asStateFlow()

    private val _doneCount = MutableStateFlow(0)
    val doneCount: StateFlow<Int> = _doneCount.asStateFlow()

    private val _totalBytes = MutableStateFlow(0L)
    val totalBytes: StateFlow<Long> = _totalBytes.asStateFlow()

    /**
     * 「全部暂停 / 全部开始」只作用于**本剧**（需求 10）：A 剧暂停不影响 B 剧，
     * 让出的下载槽位由调度器补给别人。
     */
    fun pauseAll() {
        if (groupKey.isEmpty()) return
        OfflineTaskManager.pauseGroup(groupKey)
    }

    fun resumeAll() {
        if (groupKey.isEmpty()) return
        OfflineTaskManager.resumeGroup(groupKey)
    }

    private var latest: List<OfflineEpisode> = emptyList()

    /** 集级观看百分比快照（`owner\u0001集标识` → 百分比），随 [EpisodeProgress] 刷新。 */
    private var watched: Map<String, Int> = emptyMap()

    private var groupKey: String = ""

    /** 整组被删除（或无任何缓存条目）时回调，宿主用来关闭页面。 */
    var onEmpty: (() -> Unit)? = null

    /** 是否处于拖拽排序模式（右上角按钮开启） */
    private val _reorderMode = MutableStateFlow(false)
    val reorderMode: StateFlow<Boolean> = _reorderMode.asStateFlow()

    /**
     * 用户自定义的集顺序（episodeIndex 列表，null = 未自定义）。
     *
     * 拖拽只是**展示/播放顺序**，不动 `episodeIndex`（它同时是源站集号、缓存目录名与
     * 离线播放 key 的一部分，改了会找不到已下好的文件）。持久化在 KV，按 groupKey 分键。
     */
    private var customOrder: List<Int>? = null

    fun enterReorder() {
        _selectedMode.value = false
        _selected.value = emptySet()
        _reorderMode.value = true
    }

    fun exitReorder() {
        _reorderMode.value = false
    }

    /**
     * 一次性退出「多选 / 拖拽」这类就地编辑态。
     *
     * 用于离开本页的导航（点封面进详情、点播放全部进播放页）：两种情况都会离开当前页，
     * 编辑态留着会让返回时顶栏还停在完成/删除那一排、勾选也还在，用户得再手动退一次。
     * 两个模式互斥，这里只按需清空，避免把另一个模式的选中集无谓地重置掉。
     */
    fun exitTransientModes() {
        if (_selectedMode.value) exitSelect()
        if (_reorderMode.value) exitReorder()
    }

    /** 多选删除模式（右上角按钮开启），交互逻辑与记录页一致。 */
    private val _selectedMode = MutableStateFlow(false)
    val selectedMode: StateFlow<Boolean> = _selectedMode.asStateFlow()

    /** 选中的集（按 `OfflineEpisode.id`）。 */
    private val _selected = MutableStateFlow<Set<Int>>(emptySet())
    val selected: StateFlow<Set<Int>> = _selected.asStateFlow()

    fun enterSelect() {
        _reorderMode.value = false
        _selectedMode.value = true
    }

    fun exitSelect() {
        _selectedMode.value = false
        _selected.value = emptySet()
    }

    fun toggleSelected(episodeId: Int) {
        _selected.value = if (episodeId in _selected.value) {
            _selected.value - episodeId
        } else {
            _selected.value + episodeId
        }
    }

    fun pruneSelection(ids: Set<Int>) {
        val pruned = _selected.value.intersect(ids)
        if (pruned.size != _selected.value.size) _selected.value = pruned
        if (ids.isEmpty()) _selectedMode.value = false
    }

    /** 批量删除选中的集（与单集删除同一条链路），完成后退出多选。 */
    fun deleteSelected(ids: Collection<Int>) {
        if (ids.isEmpty()) return
        for (id in ids.toList()) OfflineTaskManager.deleteEpisode(id)
        exitSelect()
    }

    /** 提交一次拖拽结果并落盘。 */
    fun applyReorder(orderedIndexes: List<Int>) {
        if (orderedIndexes.isEmpty()) return
        customOrder = orderedIndexes
        persistOrder(orderedIndexes)
        publish()
    }

    /**
     * 一键反转当前展示顺序（拖拽模式右上角按钮）。
     *
     * 以**当前展示顺序**（已叠加自定义顺序）为基准整体倒置后落盘，
     * 所以「先拖两下再反转」的结果也是用户眼前那一列的镜像，不会跳回原始顺序。
     * 集本身不动 —— `episodeIndex` 同时是源站集号、缓存目录名与播放 key，
     * 这里只改展示/连播顺序（与 [applyReorder] 同一条链路）。
     */
    fun reverseOrder() {
        val current = _rows.value.map { it.episode.episodeIndex }
        if (current.size < 2) return
        val reversed = current.reversed()
        customOrder = reversed
        persistOrder(reversed)
        publish()
    }

    private fun loadOrder() {
        customOrder = OfflineEpisodeOrder.load(groupKey)
    }

    private fun persistOrder(ordered: List<Int>) {
        OfflineEpisodeOrder.save(groupKey, ordered)
    }

    /** 按自定义顺序（缺失的集按集号补在后面）排出展示用列表。 */
    private fun ordered(episodes: List<OfflineEpisode>): List<OfflineEpisode> =
        OfflineEpisodeOrder.apply(episodes, customOrder)

    fun bind(groupKey: String, fallbackTitle: String) {
        if (this.groupKey == groupKey) return
        this.groupKey = groupKey
        _title.value = fallbackTitle
        loadOrder()
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.offlineRepository.observeEpisodes(groupKey).collect { episodes ->
                latest = episodes
                withContext(Dispatchers.Main) {
                    publish()
                    if (episodes.isEmpty()) onEmpty?.invoke()
                }
            }
        }
        viewModelScope.launch {
            OfflineTaskManager.live.collect {
                publish()
            }
        }
        viewModelScope.launch {
            OfflineTaskManager.runningIds.collect {
                publish()
            }
        }
        viewModelScope.launch {
            OfflineTaskManager.events.collect {
                viewModelScope.launch(Dispatchers.IO) {
                    latest = AppGraph.offlineRepository.allEpisodes()
                        .filter { it.groupKey() == groupKey }
                    withContext(Dispatchers.Main) { publish() }
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            EpisodeProgress.percents.collect { map ->
                watched = if (HistoryHelper.isIncognito()) emptyMap() else map
                withContext(Dispatchers.Main) { publish() }
            }
        }
    }

    private fun publish() {
        val live = OfflineTaskManager.live.value
        val episodes = latest
        if (episodes.isNotEmpty()) {
            val first = episodes.first()
            _title.value = first.vodName.orEmpty().ifEmpty { _title.value }
            val bean = ApiConfig.get().getSource(first.sourceKey)
            _sourceName.value = bean?.name?.takeIf { it.isNotEmpty() } ?: first.sourceKey.orEmpty()
        }
        val running = OfflineTaskManager.runningIds.value
        val rows = ordered(episodes).map { episode ->
            OfflineEpisodeRow(
                episode = episode,
                live = live[episode.id],
                hasSlot = episode.id in running,
                watchedPercent = watchedPercentOf(episode),
            )
        }
        _doneCount.value = episodes.count { it.status == OfflineEpisode.STATUS_DONE }
        _totalBytes.value = rows.sumOf { it.liveBytes }
        _rows.value = rows
    }

    /**
     * 这一集看过多少。
     *
     * 缓存条目的集名是**下载当时的快照**（可能已被净化成 `S04E02`），而进度是按源站
     * 集名记的 ⇒ 优先用集号对齐（两侧都能算出同一个集号），集号拿不到才退回集名。
     */
    private fun watchedPercentOf(episode: OfflineEpisode): Int? {
        if (watched.isEmpty()) return null
        val owner = EpisodeProgress.owner(episode.sourceKey, episode.vodId)
        val byNumber = EpisodeProgress.token(episode.episodeName)
        if (byNumber.isNotEmpty()) {
            watched[EpisodeProgress.key(owner, byNumber)]?.let { return it }
        }
        val name = episode.episodeName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (name.isEmpty()) return null
        return watched[EpisodeProgress.key(owner, "n:" + name)]
    }

    fun pause(episodeId: Int) = OfflineTaskManager.pause(episodeId)

    fun resume(episodeId: Int) = OfflineTaskManager.resume(episodeId)

    fun delete(episodeId: Int) = OfflineTaskManager.deleteEpisode(episodeId)

    fun deleteGroup() {
        if (groupKey.isEmpty()) return
        OfflineTaskManager.deleteGroup(groupKey)
    }

    /** 第一集已完成的集下标（缓存集数页「播放全部」用）。 */
    fun firstDoneIndex(): Int? =
        latest.filter { it.status == OfflineEpisode.STATUS_DONE && !it.localFilePath.isNullOrEmpty() }
            .minByOrNull { it.episodeIndex }
            ?.episodeIndex

    fun isGroupEmpty(): Boolean = latest.isEmpty()
}
