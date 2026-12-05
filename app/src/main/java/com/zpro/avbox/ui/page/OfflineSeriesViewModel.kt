package com.zpro.avbox.ui.page

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.api.TmdbPoster
import com.zpro.avbox.bean.TmdbPosterCache
import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.offline.OfflineLive
import com.zpro.avbox.offline.OfflineTaskManager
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

    /** 全局暂停态：头部按钮据此在「全部开始 / 全部暂停」之间切换 */
    val pausedAll: StateFlow<Boolean> = OfflineTaskManager.pausedAllFlow

    fun pauseAll() = OfflineTaskManager.pauseAll()

    fun resumeAll() = OfflineTaskManager.resumeAll()

    private var latest: List<OfflineEpisode> = emptyList()

    private var groupKey: String = ""

    /** 整组被删除（或无任何缓存条目）时回调，宿主用来关闭页面。 */
    var onEmpty: (() -> Unit)? = null

    fun bind(groupKey: String, fallbackTitle: String) {
        if (this.groupKey == groupKey) return
        this.groupKey = groupKey
        _title.value = fallbackTitle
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
            OfflineTaskManager.events.collect {
                viewModelScope.launch(Dispatchers.IO) {
                    latest = AppGraph.offlineRepository.allEpisodes()
                        .filter { it.groupKey() == groupKey }
                    withContext(Dispatchers.Main) { publish() }
                }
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
        val rows = episodes.sortedBy { it.episodeIndex }.map { episode ->
            OfflineEpisodeRow(episode, live[episode.id])
        }
        _doneCount.value = episodes.count { it.status == OfflineEpisode.STATUS_DONE }
        _totalBytes.value = rows.sumOf { it.liveBytes }
        _rows.value = rows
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
