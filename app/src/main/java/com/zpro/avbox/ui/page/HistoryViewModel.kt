package com.zpro.avbox.ui.page

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zpro.avbox.api.AppBootstrap
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.api.TmdbPoster
import com.zpro.avbox.bean.TmdbPosterCache
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.event.UiChange
import com.zpro.avbox.event.UiEvents
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.CurrentSubscription
import com.zpro.avbox.data.EpisodeTotals
import com.zpro.avbox.data.HistoryRepository
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.data.PlaybackProgress
import com.zpro.avbox.data.WatchProgressStore
import com.zpro.avbox.ui.settings.UiSettingsState
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.KVKeys
import com.zpro.avbox.util.HistoryHelper
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.SearchSettingsState
import com.zpro.avbox.util.TrackMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HistoryViewModel(
    private val history: HistoryRepository = AppGraph.historyRepository,
) : ViewModel(), TmdbPosterCache {

    override fun tmdbCachedPoster(name: String?, year: Int, altName: String?): String? =
        TmdbPoster.cachedPoster(name, year, altName)

    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()
    private val _items = MutableStateFlow<List<VodInfo>>(emptyList())
    val items = _items.asStateFlow()
    private val _episodeTotals = MutableStateFlow<Map<String, Int>>(emptyMap())
    val episodeTotals = _episodeTotals.asStateFlow()
    private val _playedPercents = MutableStateFlow<Map<String, Int>>(emptyMap())
    val playedPercents = _playedPercents.asStateFlow()

    private val _incognito = MutableStateFlow(HistoryHelper.isIncognito())
    val incognito = _incognito.asStateFlow()

    /**
     * 已缓存过的片（`sourceKey|vodId`）：历史卡片封面右上角据此打「缓存」角标。
     *
     * 忽略线路（flag）：同一部剧任一线路缓存过就算；只要有一集 `DONE` 即算。
     */
    private val _cachedTitles = MutableStateFlow<Set<String>>(emptySet())
    val cachedTitles = _cachedTitles.asStateFlow()

    private fun observeCachedTitles() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                AppGraph.offlineRepository.observeAllEpisodes().collect { episodes ->
                    val keys = episodes
                        .asSequence()
                        .filter { it.status == OfflineEpisode.STATUS_DONE }
                        .map { cachedKey(it.sourceKey, it.vodId) }
                        .toSet()
                    withContext(Dispatchers.Main) {
                        if (keys != _cachedTitles.value) _cachedTitles.value = keys
                    }
                }
            } catch (th: Throwable) {
                AppLog.e("HistoryViewModel", th)
            }
        }
    }

    private fun cachedKey(sourceKey: String?, vodId: String?): String =
        sourceKey.orEmpty() + "|" + vodId.orEmpty()

    init {
        observeCachedTitles()
        observeUiEvents()
        viewModelScope.launch(Dispatchers.IO) {
            // 升级后首次进入历史页：把「同一部剧的在线 + 离线双行」并成一行。
            // 放这里而不是迁移里 —— 数据库文件按版本号命名（`tvbox.v4.db`），
            // 升 version 会打开一个全新的空库，老用户历史会整体丢失。
            runCatching { history.collapseDuplicates() }
                .onFailure { AppLog.e("HistoryViewModel", "collapseDuplicates failed", it) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            combine(
                AppBootstrap.subscriptionCid.flatMapLatest { cid ->
                    snapshotFlow { HistoryHelper.getHisNum(SearchSettingsState.config.historyNumIndex) }
                        .distinctUntilChanged()
                        .flatMapLatest { limit -> history.observeVodRecords(cid, limit) }
                },
                snapshotFlow { UiSettingsState.config.incognito }.distinctUntilChanged(),
            ) { list, hidden -> list to hidden }
                .collect { (list, hidden) ->
                    _incognito.value = hidden
                    _items.value = if (hidden) emptyList() else list
                    _episodeTotals.value = if (hidden) emptyMap() else EpisodeTotals.snapshot()
                    resolveSourceNames()
                    _loading.value = false
                }
        }
        viewModelScope.launch {
            PlaybackProgress.percents.collect { map ->
                _playedPercents.value = if (HistoryHelper.isIncognito()) emptyMap() else map
            }
        }
        viewModelScope.launch {
            AppBootstrap.state.collect { boot ->
                if (boot is AppBootstrap.Boot.Ready) {
                    _episodeTotals.value = EpisodeTotals.snapshot()
                    resolveSourceNames()
                }
            }
        }
    }

    private val _scrollSignal = MutableStateFlow(0)
    val scrollSignal = _scrollSignal.asStateFlow()

    private val _placementAnim = MutableStateFlow(false)
    val placementAnim = _placementAnim.asStateFlow()

    private fun observeUiEvents() {
        viewModelScope.launch {
            UiEvents.changes.collect { change ->
                if (change !is UiChange.HistoryChanged) return@collect
                _placementAnim.value = false
                _scrollSignal.value++
                viewModelScope.launch(Dispatchers.IO) {
                    history.sweepDuplicates()
                }
            }
        }
    }

    private var resolveJob: Job? = null

    fun resolveSourceNames() {
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch(Dispatchers.IO) {
            val list = _items.value
            if (list.isEmpty()) return@launch
            if (AppBootstrap.state.value !is AppBootstrap.Boot.Ready) return@launch
            val cache = KV.get(KVKeys.SOURCE_NAME_CACHE, HashMap<String, String>())
            var cacheChanged = false
            var listChanged = false
            val resolvedItems = list.mapIndexed { position, info ->
                val key = info.sourceKey
                val bean = if (key.isNullOrEmpty()) null else ApiConfig.get().getSource(key)
                val resolved = if (key.isNullOrEmpty()) {
                    ""
                } else {
                    val current = bean?.name
                    if (!current.isNullOrEmpty()) {
                        if (cache[key] != current) {
                            cache[key] = current
                            cacheChanged = true
                        }
                        current
                    } else {
                        cache[key] ?: key
                    }
                }
                val unavailable = !key.isNullOrEmpty() && bean == null
                if (info.sourceName == resolved && info.sourceUnavailable == unavailable) {
                    info
                } else {
                    listChanged = true
                    info.copy(sourceName = resolved, sourceUnavailable = unavailable)
                }
            }
            if (cacheChanged) KV.put(KVKeys.SOURCE_NAME_CACHE, cache)
            if (listChanged) _items.value = resolvedItems.toList()
        }
    }

    private val _editMode = MutableStateFlow(false)
    val editMode: StateFlow<Boolean> = _editMode.asStateFlow()
    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    fun enterEdit() {
        _editMode.value = true
    }

    fun exitEdit() {
        _editMode.value = false
        _selected.value = emptySet()
    }

    fun toggleSelected(key: String) {
        _selected.value = if (key in _selected.value) _selected.value - key else _selected.value + key
    }

    fun pruneSelection(keys: Set<String>) {
        val pruned = _selected.value.intersect(keys)
        if (pruned.size != _selected.value.size) _selected.value = pruned
        if (keys.isEmpty()) _editMode.value = false
    }

    fun deleteSelected(list: List<VodInfo>) {
        if (list.isEmpty()) return
        _placementAnim.value = true
        viewModelScope.launch(Dispatchers.IO) {
            list.forEach { item ->
                history.deleteVodRecord(item.sourceKey, item)
                WatchProgressStore.clearOwner(WatchProgressStore.ownerOf(item))
                TrackMemory.delete(TrackMemory.contentKey(item.sourceKey, item.id))
            }
        }
    }

    fun deleteAll() {
        _placementAnim.value = false
        viewModelScope.launch(Dispatchers.IO) {
            val cid = CurrentSubscription.cid()
            val refs = runCatching { history.getVodRecordRefs(cid) }.getOrDefault(emptyList())
            history.deleteVodRecordAll()
            WatchProgressStore.clearOwners(refs.map { WatchProgressStore.ownerOf(it.sourceKey, it.vodId) })
            refs.forEach { ref ->
                TrackMemory.delete(TrackMemory.contentKey(ref.sourceKey, ref.vodId))
            }
        }
    }

    companion object {
        /**
         * 列表项稳定键：**一部剧一个键**（不含入口维度）。
         *
         * 历史已按剧集维度一条化，同一部剧不会再出现两张卡片；
         * 键里若残留入口维度，反而会让「同一部剧」在数据合并的瞬间被当成两个 item。
         */
        fun key(item: VodInfo): String = item.sourceKey.orEmpty() + "|" + item.id.orEmpty()
    }
}
