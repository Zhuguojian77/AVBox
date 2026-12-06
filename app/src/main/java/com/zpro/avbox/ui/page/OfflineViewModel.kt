package com.zpro.avbox.ui.page

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.api.TmdbPoster
import com.zpro.avbox.bean.TmdbPosterCache
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.data.OfflineGroup
import com.zpro.avbox.data.OfflineGroupState
import com.zpro.avbox.offline.OfflineEvent
import com.zpro.avbox.offline.OfflineLive
import com.zpro.avbox.offline.OfflineTaskManager
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.KVKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 缓存卡片：聚合结果 + 组内实时进度 + 源名。 */
data class OfflineCard(
    val group: OfflineGroup,
    val sourceName: String,
    val doneCount: Int,
    val episodeCount: Int,
    val totalBytes: Long,
    val fraction: Float,
    val active: Boolean,
    val failed: Boolean,
    /** 剧集级聚合状态：只要组内有 downloading 就是下载中，否则有 waiting 是等待中，其余不显示 */
    val state: OfflineGroupState,
    /** 正在下载但总量未知（服务器没给总长）：进度条走不确定态，别显示 0%/100% */
    val indeterminate: Boolean = false,
)

class OfflineViewModel : ViewModel(), TmdbPosterCache {

    override fun tmdbCachedPoster(name: String?, year: Int, altName: String?): String? =
        TmdbPoster.cachedPoster(name, year, altName)


    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _cards = MutableStateFlow<List<OfflineCard>>(emptyList())
    val cards: StateFlow<List<OfflineCard>> = _cards.asStateFlow()

    private val _live = MutableStateFlow<Map<Int, OfflineLive>>(emptyMap())

    private val _editMode = MutableStateFlow(false)
    val editMode: StateFlow<Boolean> = _editMode.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _placementAnim = MutableStateFlow(false)
    val placementAnim = _placementAnim.asStateFlow()

    private var latestEpisodes: List<OfflineEpisode> = emptyList()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.offlineRepository.observeGroups().collect { groups ->
                val all = AppGraph.offlineRepository.allEpisodes()
                latestEpisodes = all
                withContext(Dispatchers.Main) { publish(groups, all) }
            }
        }
        viewModelScope.launch {
            OfflineTaskManager.live.collect { live ->
                _live.value = live
                publish(OfflineGroup.groupAll(latestEpisodes), latestEpisodes)
            }
        }
        viewModelScope.launch {
            OfflineTaskManager.events.collect { event ->
                if (event is OfflineEvent.Done || event is OfflineEvent.Changed || event is OfflineEvent.Failed) {
                    viewModelScope.launch(Dispatchers.IO) {
                        val all = AppGraph.offlineRepository.allEpisodes()
                        latestEpisodes = all
                        withContext(Dispatchers.Main) { publish(OfflineGroup.groupAll(all), all) }
                    }
                }
            }
        }
    }

    private fun publish(groups: List<OfflineGroup>, episodes: List<OfflineEpisode>) {
        _loading.value = false
        if (groups.isEmpty()) {
            _cards.value = emptyList()
            return
        }
        val live = _live.value
        val cachedNames: HashMap<String, String> = KV.get(KVKeys.SOURCE_NAME_CACHE, HashMap<String, String>())
        // 组内「实时字节」按集聚合；注意 group.totalBytes 已含库里的 downloadedBytes，
        // 这里只取 live 比库里多出来的增量，否则会重复计数。
        val liveByGroup = HashMap<String, OfflineLive>()
        for (episode in episodes) {
            val key = episode.groupKey()
            val item = live[episode.id] ?: continue
            val previous = liveByGroup[key]
            liveByGroup[key] = if (previous == null) {
                item
            } else {
                OfflineLive(
                    downloadedBytes = previous.downloadedBytes + item.downloadedBytes,
                    totalBytes = previous.totalBytes + item.totalBytes,
                    segmentsDone = previous.segmentsDone + item.segmentsDone,
                    segmentsTotal = previous.segmentsTotal + item.segmentsTotal,
                )
            }
        }
        val cards = groups.map { group ->
            val bean = ApiConfig.get().getSource(group.sourceKey)
            val sourceName = bean?.name?.takeIf { it.isNotEmpty() }
                ?: cachedNames[group.sourceKey]?.takeIf { it.isNotEmpty() }
                ?: group.sourceKey
            val progress = liveByGroup[group.groupKey]
            // 卡片总占用 = 库里已统计的值 + 正在下载的集的实时增量（live 值 - 库里已落库值）
            val liveDelta = episodes.sumOf { episode ->
                if (episode.groupKey() != group.groupKey) return@sumOf 0L
                val item = live[episode.id] ?: return@sumOf 0L
                if (episode.status == OfflineEpisode.STATUS_DONE) return@sumOf 0L
                (item.downloadedBytes - episode.downloadedBytes).coerceAtLeast(0L)
            }
            val fraction = when {
                progress != null && progress.segmentsTotal > 0 -> progress.segmentsDone.toFloat() / progress.segmentsTotal
                progress != null && progress.totalBytes > 0 -> progress.downloadedBytes.toFloat() / progress.totalBytes
                group.episodeCount > 0 -> group.progressFraction
                else -> 0f
            }
            // 有集在下载、但拿不到任何总量、且组内还没有已完成集：
            // 除了「不确定进度」没有别的可用信息（不能拿已下载量当总量，那会直接 100%）
            val downloading = episodes.any {
                it.groupKey() == group.groupKey &&
                    (it.status == OfflineEpisode.STATUS_DOWNLOADING || it.status == OfflineEpisode.STATUS_RESOLVING)
            }
            val indeterminate = downloading && group.doneCount <= 0 && progress != null &&
                progress.totalBytes <= 0 && progress.segmentsTotal <= 0
            OfflineCard(
                group = group,
                sourceName = sourceName,
                doneCount = group.doneCount,
                episodeCount = group.episodeCount,
                totalBytes = group.totalBytes + liveDelta,
                fraction = fraction.coerceIn(0f, 1f),
                active = group.active,
                failed = group.failed,
                state = group.state,
                indeterminate = indeterminate,
            )
        }
        _cards.value = cards
    }

    fun enterEdit() {
        _editMode.value = true
    }

    fun exitEdit() {
        _editMode.value = false
        _selected.value = emptySet()
    }

    fun toggleSelected(groupKey: String) {
        _selected.value = if (groupKey in _selected.value) {
            _selected.value - groupKey
        } else {
            _selected.value + groupKey
        }
    }

    fun pruneSelection(keys: Set<String>) {
        val pruned = _selected.value.intersect(keys)
        if (pruned.size != _selected.value.size) _selected.value = pruned
        if (keys.isEmpty()) _editMode.value = false
    }

    fun deleteGroups(groupKeys: Collection<String>) {
        if (groupKeys.isEmpty()) return
        _placementAnim.value = true
        for (groupKey in groupKeys.toList()) {
            OfflineTaskManager.deleteGroup(groupKey)
        }
    }

    fun deleteAll() {
        _placementAnim.value = false
        OfflineTaskManager.deleteAll()
    }
}
