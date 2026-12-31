package com.github.avbox.osc.ui.page

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.avbox.osc.api.ApiConfig
import com.github.avbox.osc.data.AppGraph
import com.github.avbox.osc.data.EpisodeProgress
import com.github.avbox.osc.data.settings.UiSettingsStore
import com.github.avbox.osc.data.OfflineEpisode
import com.github.avbox.osc.offline.OfflineEpisodeOrder
import com.github.avbox.osc.offline.OfflineLive
import com.github.avbox.osc.offline.OfflineTaskManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class OfflineEpisodeRow(
    val episode: OfflineEpisode,
    val live: OfflineLive?,
    val hasSlot: Boolean = false,
    val watchedPercent: Int? = null,
) {
    val displayStatus: Int
        get() = if (hasSlot && episode.status == OfflineEpisode.STATUS_WAITING) {
            OfflineEpisode.STATUS_RESOLVING
        } else {
            episode.status
        }

    val running: Boolean
        get() = displayStatus == OfflineEpisode.STATUS_DOWNLOADING ||
            displayStatus == OfflineEpisode.STATUS_RESOLVING

    val liveBytes: Long
        get() = when {
            episode.status == OfflineEpisode.STATUS_DONE -> episode.totalBytes
            live != null && live.downloadedBytes > 0 -> live.downloadedBytes
            else -> episode.downloadedBytes
        }

    val liveTotal: Long
        get() = when {
            episode.status == OfflineEpisode.STATUS_DONE -> episode.totalBytes
            live != null && live.totalBytes > 0 -> live.totalBytes
            else -> episode.totalBytes
        }

    val speed: Long
        get() = if (displayStatus == OfflineEpisode.STATUS_DOWNLOADING) live?.bytesPerSecond ?: 0L else 0L

    val progress: Float
        get() = when {
            episode.status == OfflineEpisode.STATUS_DONE -> 1f
            live != null && live.segmentsTotal > 0 -> live.segmentsDone.toFloat() / live.segmentsTotal
            live != null && live.totalBytes > 0 -> live.downloadedBytes.toFloat() / live.totalBytes
            episode.totalBytes > 0 -> episode.downloadedBytes.toFloat() / episode.totalBytes
            else -> 0f
        }.coerceIn(0f, 1f)

    val indeterminate: Boolean
        get() = displayStatus == OfflineEpisode.STATUS_DOWNLOADING &&
            liveTotal <= 0 && (live == null || live.segmentsTotal <= 0)

    val episodeId: Int get() = episode.id

    val displayName: String
        get() = episode.episodeNameRaw?.takeIf { it.isNotBlank() }
            ?: episode.episodeName?.takeIf { it.isNotBlank() }
            ?: (episode.episodeIndex + 1).toString()

    val status: Int get() = episode.status

    val done: Boolean get() = episode.status == OfflineEpisode.STATUS_DONE

    val waiting: Boolean get() = displayStatus == OfflineEpisode.STATUS_WAITING

    val resumable: Boolean get() = episode.status == OfflineEpisode.STATUS_PAUSED ||
        episode.status == OfflineEpisode.STATUS_FAILED

    val sizeText: String get() = com.github.avbox.osc.offline.OfflineStorage.formatSize(episode.totalBytes)

    val liveBytesText: String get() = com.github.avbox.osc.offline.OfflineStorage.formatSize(liveBytes)

    val liveTotalText: String get() = com.github.avbox.osc.offline.OfflineStorage.formatSize(liveTotal)

    val speedText: String get() = com.github.avbox.osc.offline.OfflineStorage.formatSize(speed) + "/s"

    val showsProgressBar: Boolean get() = episode.status != OfflineEpisode.STATUS_DONE

    val resolving: Boolean get() = displayStatus == OfflineEpisode.STATUS_RESOLVING

    val paused: Boolean get() = episode.status == OfflineEpisode.STATUS_PAUSED

    val failed: Boolean get() = episode.status == OfflineEpisode.STATUS_FAILED

    val errorReason: String? get() = episode.errMsg
}

class OfflineSeriesViewModel : ViewModel() {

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

    private val _selectedMode = MutableStateFlow(false)
    val selectedMode: StateFlow<Boolean> = _selectedMode.asStateFlow()

    private val _selected = MutableStateFlow<Set<Int>>(emptySet())
    val selected: StateFlow<Set<Int>> = _selected.asStateFlow()

    private var latest: List<OfflineEpisode> = emptyList()
    private var groupKey: String = ""
    private var customOrder: List<Int>? = null
    private var watched: Map<String, Int> = emptyMap()

    var onEmpty: (() -> Unit)? = null

    fun bind(groupKey: String, fallbackTitle: String) {
        if (this.groupKey == groupKey) return
        this.groupKey = groupKey
        _title.value = fallbackTitle
        customOrder = OfflineEpisodeOrder.load(groupKey)
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.offlineRepository.observeEpisodes(groupKey).collect { episodes ->
                latest = episodes
                withContext(Dispatchers.Main) {
                    publish()
                    if (episodes.isEmpty()) onEmpty?.invoke()
                }
            }
        }
        viewModelScope.launch { OfflineTaskManager.live.collect { publish() } }
        viewModelScope.launch { OfflineTaskManager.runningIds.collect { publish() } }
        viewModelScope.launch(Dispatchers.IO) {
            EpisodeProgress.percents.collect { map ->
                watched = if (UiSettingsStore.current.incognito) emptyMap() else map
                withContext(Dispatchers.Main) { publish() }
            }
        }
    }

    private fun publish() {
        val live = OfflineTaskManager.live.value
        val running = OfflineTaskManager.runningIds.value
        if (latest.isNotEmpty()) {
            val first = latest.first()
            _title.value = first.vodName.orEmpty().ifEmpty { _title.value }
            val bean = ApiConfig.get().getSource(first.sourceKey)
            _sourceName.value = bean?.name?.takeIf { it.isNotEmpty() } ?: first.sourceKey.orEmpty()
        }
        val ordered = OfflineEpisodeOrder.apply(latest, customOrder)
        val rows = ordered.map { episode ->
            OfflineEpisodeRow(
                episode = episode,
                live = live[episode.id],
                hasSlot = episode.id in running,
                watchedPercent = watchedPercentOf(episode),
            )
        }
        _doneCount.value = latest.count { it.status == OfflineEpisode.STATUS_DONE }
        _totalBytes.value = rows.sumOf { it.liveBytes }
        _rows.value = rows
    }

    fun pauseAll() {
        if (groupKey.isEmpty()) return
        OfflineTaskManager.pauseGroup(groupKey)
    }

    fun resumeAll() {
        if (groupKey.isEmpty()) return
        OfflineTaskManager.resumeGroup(groupKey)
    }

    fun pause(episodeId: Int) = OfflineTaskManager.pause(episodeId)

    fun resume(episodeId: Int) = OfflineTaskManager.resume(episodeId)

    fun delete(episodeId: Int) = OfflineTaskManager.deleteEpisode(episodeId)

    fun deleteGroup() {
        if (groupKey.isEmpty()) return
        OfflineTaskManager.deleteGroup(groupKey)
    }

    fun enterSelect() {
        _selectedMode.value = true
        _selected.value = emptySet()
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

    fun deleteSelected(ids: Collection<Int>) {
        if (ids.isEmpty()) return
        for (id in ids.toList()) OfflineTaskManager.deleteEpisode(id)
        exitSelect()
    }

    private fun watchedPercentOf(episode: OfflineEpisode): Int? {
        if (watched.isEmpty()) return null
        val owner = EpisodeProgress.owner(episode.sourceKey, episode.vodId)
        val byNumber = EpisodeProgress.token(episode.episodeNameRaw ?: episode.episodeName)
        if (byNumber.isNotEmpty()) {
            watched[EpisodeProgress.key(owner, byNumber)]?.let { return it }
        }
        val name = episode.episodeName?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (name.isEmpty()) return null
        return watched[EpisodeProgress.key(owner, "n:" + name)]
    }

    fun moveEpisode(from: Int, to: Int) {
        val current = _rows.value.map { it.episode.episodeIndex }.toMutableList()
        if (from !in current.indices || to !in current.indices || from == to) return
        val moved = current.removeAt(from)
        current.add(to.coerceIn(0, current.size), moved)
        customOrder = current
        OfflineEpisodeOrder.save(groupKey, current)
        publish()
    }

    fun reverseOrder() {
        val current = _rows.value.map { it.episode.episodeIndex }
        if (current.size < 2) return
        customOrder = current.reversed()
        OfflineEpisodeOrder.save(groupKey, customOrder.orEmpty())
        publish()
    }
}
