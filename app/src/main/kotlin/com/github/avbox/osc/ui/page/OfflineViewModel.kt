package com.github.avbox.osc.ui.page

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.avbox.osc.api.ApiConfig
import com.github.avbox.osc.data.AppGraph
import com.github.avbox.osc.data.OfflineEpisode
import com.github.avbox.osc.data.OfflineGroup
import com.github.avbox.osc.data.OfflineGroupState
import com.github.avbox.osc.offline.OfflineLive
import com.github.avbox.osc.offline.OfflineTaskManager
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.KVKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class OfflineCard(
    val group: OfflineGroup,
    val sourceName: String,
    val totalBytes: Long,
    val fraction: Float,
    val indeterminate: Boolean,
    val running: Boolean,
    val waiting: Boolean,
    val sizeText: String,
)

class OfflineViewModel : ViewModel() {

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _cards = MutableStateFlow<List<OfflineCard>>(emptyList())
    val cards: StateFlow<List<OfflineCard>> = _cards.asStateFlow()

    private val _editMode = MutableStateFlow(false)
    val editMode: StateFlow<Boolean> = _editMode.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _placementAnim = MutableStateFlow(false)
    val placementAnim: StateFlow<Boolean> = _placementAnim.asStateFlow()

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
            OfflineTaskManager.live.collect { publish(OfflineGroup.groupAll(latestEpisodes), latestEpisodes) }
        }
    }

    private fun publish(groups: List<OfflineGroup>, episodes: List<OfflineEpisode>) {
        _loading.value = false
        if (groups.isEmpty()) {
            _cards.value = emptyList()
            return
        }
        val live = OfflineTaskManager.live.value
        val cachedNames: HashMap<String, String> = KV.get(KVKeys.SOURCE_NAME_CACHE, HashMap<String, String>())
        val cards = groups.map { group ->
            val bean = ApiConfig.get().getSource(group.sourceKey)
            val sourceName = bean?.name?.takeIf { it.isNotEmpty() }
                ?: cachedNames[group.sourceKey]?.takeIf { it.isNotEmpty() }
                ?: group.sourceKey
            var liveDelta = 0L
            var activeLive: OfflineLive? = null
            for (episode in episodes) {
                if (episode.groupKey() != group.groupKey) continue
                val item = live[episode.id] ?: continue
                if (episode.status != OfflineEpisode.STATUS_DONE) {
                    liveDelta += (item.downloadedBytes - episode.downloadedBytes).coerceAtLeast(0L)
                    activeLive = item
                }
            }
            val fraction = when {
                activeLive != null && activeLive.segmentsTotal > 0 ->
                    activeLive.segmentsDone.toFloat() / activeLive.segmentsTotal
                activeLive != null && activeLive.totalBytes > 0 ->
                    activeLive.downloadedBytes.toFloat() / activeLive.totalBytes
                group.episodeCount > 0 -> group.progressFraction
                else -> 0f
            }
            val downloading = group.state == OfflineGroupState.DOWNLOADING
            val indeterminate = downloading && group.doneCount <= 0 && activeLive != null &&
                activeLive.totalBytes <= 0 && activeLive.segmentsTotal <= 0
            OfflineCard(
                group = group,
                sourceName = sourceName,
                totalBytes = group.totalBytes + liveDelta,
                fraction = fraction.coerceIn(0f, 1f),
                indeterminate = indeterminate,
                running = downloading,
                waiting = group.state == OfflineGroupState.WAITING,
                sizeText = com.github.avbox.osc.offline.OfflineStorage.formatSize(group.totalBytes + liveDelta),
            )
        }
        _cards.value = cards
    }

    fun pauseGroup(groupKey: String) = OfflineTaskManager.pauseGroup(groupKey)

    fun resumeGroup(groupKey: String) = OfflineTaskManager.resumeGroup(groupKey)

    fun deleteGroup(groupKey: String) = OfflineTaskManager.deleteGroup(groupKey)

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
        for (key in groupKeys.toList()) OfflineTaskManager.deleteGroup(key)
    }

    fun deleteAll() {
        _placementAnim.value = false
        OfflineTaskManager.deleteAll()
    }
}
