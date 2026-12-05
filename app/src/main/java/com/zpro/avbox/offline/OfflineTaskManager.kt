package com.zpro.avbox.offline

import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.base.App
import com.zpro.avbox.sourcedata.OfflinePlayUrlResolver
import com.zpro.avbox.util.AppContextHolder
import com.zpro.avbox.util.AppLog
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** 单集实时进度（不落库，避免高频写库）。 */
data class OfflineLive(
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val segmentsDone: Int = 0,
    val segmentsTotal: Int = 0,
    /** 瞬时速度（字节/秒），0 表示还测不出或已停止 */
    val bytesPerSecond: Long = 0,
) {
    val fraction: Float
        get() = when {
            totalBytes > 0 -> (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
            segmentsTotal > 0 -> (segmentsDone.toFloat() / segmentsTotal).coerceIn(0f, 1f)
            else -> 0f
        }
}

/** 结构性变化事件（增删、完成、失败）；进度走 [OfflineTaskManager.live]。 */
sealed interface OfflineEvent {
    data object Changed : OfflineEvent

    data class Done(val episodeId: Int) : OfflineEvent

    data class Failed(val episodeId: Int, val failure: OfflineFailure) : OfflineEvent
}

/**
 * 应用内缓存（离线下载）总调度。
 *
 * - 队列：同时处理 1 集，集内 HLS 分片并发下载；
 * - 状态机：等待 → 解析中 → 下载中 →(合并)→ 完成 / 暂停 / 失败；
 * - 支持暂停 / 继续 / 取消 / 重试，断点续传精确到分片；
 * - 进度以 [StateFlow] 广播、结构变化以 [SharedFlow] 广播（**不用 EventBus**）。
 *
 * 线程模型：调度循环跑在独立单线程 [scheduler] 上（阻塞模型），
 * 数据库访问在调度线程内用 `runBlocking` 同步完成（DB 单线程队列，顺序确定）。
 */
object OfflineTaskManager {

    private const val MAX_AUTO_RETRY = 3

    /** 同一集被启动自检判坏的次数上限；超过就停在 FAILED，不再自动重下（防死循环） */
    private const val MAX_SANITIZE_STRIKES = 2

    /** 进程内的自检判定次数（episodeId -> 次数） */
    private val sanitizeStrikes = ConcurrentHashMap<Int, Int>()

    private const val RETRY_DELAY_MS = 5_000L

    private const val WIFI_WAIT_POLL_MS = 1_000L

    /** 下载途中把实时字节写库的最小间隔（进度条走 live，列表数字靠这个跟上） */
    private const val LIVE_PERSIST_INTERVAL_MS = 3_000L

    /** 算速度的最小采样间隔：太短会把抖动放大 */
    private const val SPEED_MIN_INTERVAL_MS = 400L

    /** 速度刷新周期：保证界面至少每秒更新一次（下载器回调可能很久才来） */
    private const val SPEED_TICK_MS = 1_000L

    private val scheduler: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "offline-download").apply { isDaemon = true }
    }

    /** 只用于「不阻塞调度循环」的 DB 写与删除（与调度线程的 runBlocking 读互不冲突） */
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val looping = AtomicBoolean(false)

    private val pauseIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    private val cancelIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    private val retryCounts = ConcurrentHashMap<Int, Int>()

    private val retryAt = ConcurrentHashMap<Int, Long>()

    /** 实时字节落库节流：episodeId -> 上次写入时间 */
    private val lastPersistAt = HashMap<Int, Long>()

    /** 网速采样：episodeId -> 上一次快照 */
    private val speedSamples = HashMap<Int, SpeedSample>()

    /** 最近一次算出的速度（间隔过短时沿用） */
    private val lastSpeeds = HashMap<Int, Long>()

    /** 正在跑的 1s 速度刷新任务（episodeId -> true） */
    private val speedTickers = ConcurrentHashMap<Int, Boolean>()

    @Volatile
    private var pausedAll = false

    private val _live = MutableStateFlow<Map<Int, OfflineLive>>(emptyMap())

    val live: StateFlow<Map<Int, OfflineLive>> = _live.asStateFlow()

    private val _events = MutableSharedFlow<OfflineEvent>(extraBufferCapacity = 64)

    val events: SharedFlow<OfflineEvent> = _events.asSharedFlow()

    private val _pausedAllFlow = MutableStateFlow(false)

    val pausedAllFlow: StateFlow<Boolean> = _pausedAllFlow.asStateFlow()

    @Volatile
    private var recovered = false

    /** App 启动时调用：上次异常退出的「下载中」打回暂停，并续跑遗留等待队列。 */
    fun recoverOnStart() {
        if (recovered) return
        recovered = true
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes()
                val now = System.currentTimeMillis()
                for (episode in all) {
                    if (episode.status == OfflineEpisode.STATUS_DOWNLOADING ||
                        episode.status == OfflineEpisode.STATUS_RESOLVING
                    ) {
                        episode.status = OfflineEpisode.STATUS_PAUSED
                        episode.updateTime = now
                        AppGraph.offlineRepository.update(episode)
                    }
                }
                // 已标记完成的条目要回头验一次产物：旧版本按轨道顺序写 MP4 会产出
                // 「有体积但打不开」的文件，且状态已是 DONE 永远不会重下。
                val repaired = sanitizeDoneEpisodes(all)
                postChanged()
                if (repaired > 0) AppLog.i("echo-offline-task: sanitize reset=" + repaired)
                val hasWaiting = all.any { it.status == OfflineEpisode.STATUS_WAITING }
                if (hasWaiting && !pausedAll) {
                    OfflineService.start(AppContextHolder.context())
                    kick()
                }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /**
     * 已完成条目自检：产物确认不是媒体（网页/占位图/空文件）就打回等待队列重新下载。
     *
     * 判据必须**按字节头正向认容器**，不能只靠平台 `MediaExtractor`：
     * 它支持的容器比播放内核（media3）窄，mkv/flv/MPEG-PS/部分 mp4 变体读不出轨道，
     * 用它当唯一判据会把能播的产物每次启动都删掉重下。
     *
     * 只抽查一次启动，代价是每集一次文件头读取；
     * 分片模式（本地 index.m3u8）不在这里验，交给播放器判。
     *
     * @return 被重置的条目数
     */
    private suspend fun sanitizeDoneEpisodes(all: List<OfflineEpisode>): Int {
        var fixed = 0
        val now = System.currentTimeMillis()
        for (episode in all) {
            if (episode.status != OfflineEpisode.STATUS_DONE) continue
            val path = episode.localFilePath
            if (path.isNullOrEmpty()) continue
            // 本地 m3u8 是降级模式的分片索引，不按单文件验
            if (path.endsWith(OfflineStorage.LOCAL_PLAYLIST, ignoreCase = true)) continue
            val file = File(path)
            val reason = productProblem(file)
            if (reason == null) {
                sanitizeStrikes.remove(episode.id)
                continue
            }
            // 同一集反复被判坏时不再自动重下：否则「删文件 → 重下 → 还是坏」会无限循环
            val strikes = (sanitizeStrikes[episode.id] ?: 0) + 1
            sanitizeStrikes[episode.id] = strikes
            AppLog.i("echo-offline-task: bad cache reset id=" + episode.id +
                " reason=" + reason + " strike=" + strikes + " file=" + path)
            file.delete()
            episode.status = OfflineEpisode.STATUS_WAITING
            episode.errMsg = if (strikes > MAX_SANITIZE_STRIKES) reason else null
            episode.totalBytes = 0
            episode.downloadedBytes = 0
            episode.localFilePath = null
            // 旧解析地址大概率已失效，强制重新解析
            episode.resolvedUrl = null
            episode.headersJson = null
            episode.updateTime = now
            if (strikes > MAX_SANITIZE_STRIKES) {
                // 熔断：同一集已连续多次产出坏文件，停下等用户处理，别把流量和电量耗在这
                episode.status = OfflineEpisode.STATUS_FAILED
                AppLog.i("echo-offline-task: sanitize give up id=" + episode.id + " strikes=" + strikes)
            }
            try {
                AppGraph.offlineRepository.update(episode)
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
            fixed++
        }
        return fixed
    }

    /**
     * 产物的「坏」判定：只在**确认不是媒体**时返回原因。
     *
     * 不能用平台 `MediaExtractor` 当唯一判据：它比播放内核（media3）支持的容器窄，
     * mkv/flv 等读不出轨道，会把能播的产物每次启动都删掉重下。
     * 唯一例外 = 旧版本由 `MediaMuxer` 合成的 `index.mp4`：那种文件有体积、头也正常，
     * 只有回读样本才能发现（历史坏缓存靠这条自愈）。合成链路已移除，这类文件只会越来越少。
     */
    private fun productProblem(file: File): String? {
        if (!file.exists()) return "file missing"
        if (file.length() <= 0) return "file empty"
        val head = OfflineContentSniff.sniff(file, 4096)
        if (head.isEmpty()) return "file empty"
        if (head.all { it == 0.toByte() }) return "all zero"
        if (OfflineContentSniff.isM3u8(head) || OfflineContentSniff.isHtml(head)) return "not media"
        // 旧版合成产物必须真读一遍样本：muxer 写坏的 mp4 能骗过轨道元数据
        if (file.name == LEGACY_MERGED_FILE) return OfflineMediaProbe.verifyThrough(file)
        val container = OfflineContentSniff.detectContainer(head)
        return when {
            container == null -> if (OfflineContentSniff.isImageHead(head)) {
                "image only"
            } else {
                OfflineMediaProbe.inspect(file)
            }
            // 播放内核（media3）不支持这些容器：留着也是「已缓存但放不了」
            !PLAYABLE_CONTAINERS.contains(container) -> "unsupported container: " + container
            // 其余交给播放器判，这里不拦（TS 的 seek 取样容易误判，不做）
            else -> null
        }
    }

    /** 入队（可多集）。已有同集条目会被重置为等待态。 */
    fun enqueue(episodes: List<OfflineEpisode>) {
        if (episodes.isEmpty()) return
        AppLog.i("echo-offline-task: enqueue count=" + episodes.size +
            " first=" + episodes.firstOrNull()?.episodeName)
        pausedAll = false
        _pausedAllFlow.value = false
        ioScope.launch {
            val now = System.currentTimeMillis()
            try {
                for (episode in episodes) {
                    val id = episode.id
                    if (id > 0) {
                        pauseIds.remove(id)
                        cancelIds.remove(id)
                        retryCounts.remove(id)
                        retryAt.remove(id)
                    }
                    episode.status = OfflineEpisode.STATUS_WAITING
                    if (episode.createTime <= 0) episode.createTime = now
                    episode.updateTime = now
                    if (episode.id > 0) {
                        AppGraph.offlineRepository.update(episode)
                    } else {
                        episode.id = AppGraph.offlineRepository.insert(episode).toInt()
                    }
                }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
            postChanged()
            OfflineService.start(AppContextHolder.context())
            kick()
        }
    }

    fun pause(episodeId: Int) {
        AppLog.i("echo-offline-task: pause id=" + episodeId)
        pauseIds.add(episodeId)
        // 立刻打断在途请求：阻塞中的连接可能长时间无响应
        OfflineHttp.cancelAll()
        // 等待中的条目还没进调度循环（`processTask` 不会跑到），只加 `pauseIds` 不会改库，
        // UI 读的仍是 WAITING ⇒ 点了暂停却毫无反馈。这里直接落 PAUSED。
        ioScope.launch {
            try {
                val episode = AppGraph.offlineRepository.episode(episodeId) ?: return@launch
                if (episode.status != OfflineEpisode.STATUS_WAITING) return@launch
                // `pauseIds` 里保留标记：条目若刚好被调度循环取走，`processTask` 会看到它并转 PAUSED
                episode.status = OfflineEpisode.STATUS_PAUSED
                episode.updateTime = System.currentTimeMillis()
                AppGraph.offlineRepository.update(episode)
                postChanged()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    fun resume(episodeId: Int) {
        pauseIds.remove(episodeId)
        cancelIds.remove(episodeId)
        retryCounts.remove(episodeId)
        retryAt.remove(episodeId)
        pausedAll = false
        _pausedAllFlow.value = false
        ioScope.launch {
            try {
                val episode = AppGraph.offlineRepository.episode(episodeId) ?: return@launch
                if (episode.status == OfflineEpisode.STATUS_PAUSED || episode.status == OfflineEpisode.STATUS_FAILED) {
                    if (episode.status == OfflineEpisode.STATUS_FAILED) {
                        // 失败集重新解析：缓存地址可能已失效（源站多节点轮换）
                        episode.resolvedUrl = null
                        episode.headersJson = null
                    }
                    episode.status = OfflineEpisode.STATUS_WAITING
                    episode.errMsg = null
                    episode.updateTime = System.currentTimeMillis()
                    AppGraph.offlineRepository.update(episode)
                    postChanged()
                    OfflineService.start(AppContextHolder.context())
                    kick()
                }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    fun cancel(episodeId: Int) {
        AppLog.i("echo-offline-task: cancel id=" + episodeId)
        cancelIds.add(episodeId)
        pauseIds.remove(episodeId)
        OfflineHttp.cancelAll()
        ioScope.launch {
            try {
                val episode = AppGraph.offlineRepository.episode(episodeId) ?: return@launch
                if (episode.status != OfflineEpisode.STATUS_DOWNLOADING &&
                    episode.status != OfflineEpisode.STATUS_RESOLVING
                ) {
                    removeEpisodeRow(episode)
                    postChanged()
                }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    fun pauseAll() {
        pausedAll = true
        _pausedAllFlow.value = true
        OfflineHttp.cancelAll()
        // 光设全局标志不够：等待中的条目还没进调度循环，不会被 `processTask` 观察到，
        // 状态会一直停在 WAITING —— UI（集数页 + 一级缓存卡片）读库自然毫无变化。
        // 这里按 `resumeAll` 的对称逻辑，把 WAITING / RESOLVING / DOWNLOADING 全部落库成 PAUSED。
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes()
                val now = System.currentTimeMillis()
                var changed = false
                for (episode in all) {
                    when (episode.status) {
                        OfflineEpisode.STATUS_WAITING,
                        OfflineEpisode.STATUS_RESOLVING,
                        OfflineEpisode.STATUS_DOWNLOADING,
                        -> {
                            pauseIds.add(episode.id)
                            episode.status = OfflineEpisode.STATUS_PAUSED
                            episode.updateTime = now
                            AppGraph.offlineRepository.update(episode)
                            changed = true
                        }
                    }
                }
                if (changed) {
                    clearAllLive()
                    postChanged()
                }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /** 暂停全部时清掉实时进度：否则一级卡片会留着「下载中」的网速/进度残值。 */
    private fun clearAllLive() {
        _live.update { emptyMap() }
        synchronized(speedSamples) { speedSamples.clear() }
        synchronized(lastSpeeds) { lastSpeeds.clear() }
        speedTickers.clear()
    }

    fun resumeAll() {
        pausedAll = false
        _pausedAllFlow.value = false
        // 全量恢复时清掉逐个暂停的标记：否则 `processTask` 仍会看到它并立刻再转 PAUSED
        pauseIds.clear()
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes()
                val now = System.currentTimeMillis()
                var hasWaiting = false
                for (episode in all) {
                    if (episode.status == OfflineEpisode.STATUS_PAUSED || episode.status == OfflineEpisode.STATUS_FAILED) {
                        retryCounts.remove(episode.id)
                        retryAt.remove(episode.id)
                        if (episode.status == OfflineEpisode.STATUS_FAILED) {
                            episode.resolvedUrl = null
                            episode.headersJson = null
                        }
                        episode.status = OfflineEpisode.STATUS_WAITING
                        episode.updateTime = now
                        AppGraph.offlineRepository.update(episode)
                    }
                    if (episode.status == OfflineEpisode.STATUS_WAITING) hasWaiting = true
                }
                postChanged()
                if (hasWaiting) {
                    OfflineService.start(AppContextHolder.context())
                    kick()
                }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    fun isPausedAll(): Boolean = pausedAll

    /** 删除整组（含磁盘文件）。 */
    fun deleteGroup(groupKey: String) {
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes().filter { it.groupKey() == groupKey }
                for (episode in all) {
                    cancelIds.add(episode.id)
                    pauseIds.remove(episode.id)
                }
                OfflineHttp.cancelAll()
                for (episode in all) removeEpisodeRow(episode)
                postChanged()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /** 删除全部（含磁盘文件）。 */
    fun deleteAll() {
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes()
                for (episode in all) cancelIds.add(episode.id)
                OfflineHttp.cancelAll()
                for (episode in all) removeEpisodeRow(episode)
                postChanged()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /** 删除单集（含磁盘文件）。 */
    fun deleteEpisode(episodeId: Int) {
        ioScope.launch {
            try {
                val episode = AppGraph.offlineRepository.episode(episodeId) ?: return@launch
                cancelIds.add(episodeId)
                pauseIds.remove(episodeId)
                OfflineHttp.cancelAll()
                removeEpisodeRow(episode)
                postChanged()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    private suspend fun removeEpisodeRow(episode: OfflineEpisode) {
        AppLog.i("echo-offline-task: remove id=" + episode.id + " dir=" + episode.localDir)
        try {
            val dir = episode.localDir?.let { File(it) }
            if (dir != null) {
                OfflineStorage.deleteRecursive(dir)
                OfflineStorage.cleanEmptyParents(dir.parentFile)
            }
            AppGraph.offlineRepository.delete(episode)
        } catch (th: Throwable) {
            AppLog.e("echo-offline-task", th)
        } finally {
            _live.update { it - episode.id }
        }
    }

    private fun kick() {
        if (looping.compareAndSet(false, true)) {
            scheduler.execute {
                try {
                    runLoop()
                } finally {
                    looping.set(false)
                }
                // 防竞态：循环退出瞬间又入了新任务
                if (!pausedAll) {
                    val hasWaiting = try {
                        pendingWaiting()
                    } catch (th: Throwable) {
                        false
                    }
                    if (hasWaiting) kick()
                }
            }
        }
    }

    private fun pendingWaiting(): Boolean =
        runBlocking { AppGraph.offlineRepository.allEpisodes().any { it.status == OfflineEpisode.STATUS_WAITING } }

    private fun runLoop() {
        while (!pausedAll) {
            val episode = nextWaiting()
            if (episode == null) break
            if (cancelIds.contains(episode.id)) {
                runBlocking { removeEpisodeRow(episode) }
                postChanged()
                continue
            }
            if (OfflineNotice.wifiOnly() && !OfflineNetwork.isWifiConnected(AppContextHolder.context())) {
                // 仅 Wi-Fi 下载模式下等待网络：切回 Wi-Fi 自动继续（不放弃队列）
                sleep(WIFI_WAIT_POLL_MS)
                continue
            }
            try {
                processTask(episode)
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
                failTask(episode, OfflineFailure.UNKNOWN)
            }
        }
        // 队列暂时空了（如失败退避等待）：确认真的没有可跑的等待项后再让服务自停
        if (!pausedAll && !hasRetryPending() && nextWaiting() == null) {
            OfflineService.stop(App.getInstance())
        }
    }

    private fun hasRetryPending(): Boolean {
        val now = System.currentTimeMillis()
        return synchronized(retryAt) { retryAt.values.any { it > now } }
    }

    private fun nextWaiting(): OfflineEpisode? {
        val all = try {
            runBlocking { AppGraph.offlineRepository.allEpisodes() }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-task", th)
            return null
        }
        val now = System.currentTimeMillis()
        var first: OfflineEpisode? = null
        for (episode in all) {
            if (episode.status != OfflineEpisode.STATUS_WAITING) continue
            val until = retryAt[episode.id]
            if (until != null && until > now) continue
            val current = first
            if (current == null || comesFirst(episode, current)) first = episode
        }
        return first
    }

    /**
     * 队列顺序：先按入库时间（先进先出），**同一批入队时按集号升序**。
     *
     * 批量入队的 `createTime` 常在同一毫秒内，只比时间会导致顺序不稳定（真机上出现过
     * 先下最后一集）；补一个集号比较，保证「第 1 集先下」符合直觉。
     */
    private fun comesFirst(candidate: OfflineEpisode, current: OfflineEpisode): Boolean {
        if (candidate.createTime != current.createTime) {
            return candidate.createTime < current.createTime
        }
        return candidate.episodeIndex < current.episodeIndex
    }

    private fun persist(episode: OfflineEpisode) {
        try {
            runBlocking { AppGraph.offlineRepository.update(episode) }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-task", th)
        }
    }

    private fun postChanged() {
        _events.tryEmit(OfflineEvent.Changed)
    }

    private fun processTask(task: OfflineEpisode) {
        val id = task.id
        if (pauseIds.contains(id) || pausedAll) {
            pauseIds.remove(id)
            task.status = OfflineEpisode.STATUS_PAUSED
            task.updateTime = System.currentTimeMillis()
            persist(task)
            postChanged()
            return
        }
        if (cancelIds.contains(id)) {
            runBlocking { removeEpisodeRow(task) }
            postChanged()
            return
        }
        task.status = OfflineEpisode.STATUS_RESOLVING
        task.errMsg = null
        task.updateTime = System.currentTimeMillis()
        persist(task)
        postChanged()
        AppLog.i("echo-offline-task: resolve start id=" + id + " " + task.episodeName)

        // 1. 解析真实地址（本地代理地址依赖 spider 内存态，进程重启后必失效 → 每次重解析）
        val cachedUrl = task.resolvedUrl
        if (cachedUrl.isNullOrEmpty() || isSessionProxyUrl(cachedUrl)) {
            val resolved = OfflinePlayUrlResolver.resolve(task.sourceKey, task.flag, task.rawUrl)
            if (cancelIds.contains(id)) {
                runBlocking { removeEpisodeRow(task) }
                postChanged()
                return
            }
            if (pauseIds.contains(id) || pausedAll) {
                pauseIds.remove(id)
                task.status = OfflineEpisode.STATUS_PAUSED
                task.updateTime = System.currentTimeMillis()
                persist(task)
                postChanged()
                return
            }
            if (!resolved.ok || resolved.url.isNullOrEmpty()) {
                AppLog.i("echo-offline-task: resolve failed id=" + id +
                    " reason=" + (resolved.failure ?: OfflineFailure.RESOLVE_ERROR).name)
                failTask(task, resolved.failure ?: OfflineFailure.RESOLVE_ERROR)
                return
            }
            AppLog.i("echo-offline-task: resolve ok id=" + id + " url=" + resolved.url)
            task.resolvedUrl = resolved.url
            task.headersJson = headersToJson(resolved.headers)
            persist(task)
        }
        val finalUrl = task.resolvedUrl
        if (finalUrl.isNullOrEmpty()) {
            failTask(task, OfflineFailure.RESOLVE_ERROR)
            return
        }
        task.mediaType = if (finalUrl.contains(".m3u8", ignoreCase = true)) {
            OfflineEpisode.TYPE_HLS
        } else {
            OfflineEpisode.TYPE_PROGRESSIVE
        }

        // 2. 准备目录
        val dir = try {
            OfflineStorage.episodeDir(
                task.vodId,
                task.vodName,
                task.flag,
                task.episodeIndex,
                task.episodeName,
            )
        } catch (th: Throwable) {
            failTask(task, OfflineFailure.STORAGE_UNAVAILABLE)
            return
        }
        task.localDir = dir.absolutePath

        // 3. 下载
        AppLog.i("echo-offline-task: download start id=" + id +
            " type=" + (if (task.mediaType == OfflineEpisode.TYPE_HLS) "hls" else "progressive") +
            " dir=" + dir.absolutePath)
        task.status = OfflineEpisode.STATUS_DOWNLOADING
        task.updateTime = System.currentTimeMillis()
        persist(task)
        postChanged()

        val headers = headersFromJson(task.headersJson)
        if (task.mediaType == OfflineEpisode.TYPE_HLS) {
            runHls(task, dir, headers)
        } else {
            runProgressive(task, dir, headers)
        }
    }

    private fun runProgressive(task: OfflineEpisode, dir: File, headers: Map<String, String>?) {
        val id = task.id
        val ext = OfflineStorage.guessExt(task.resolvedUrl, "mp4")
        // 续传必须落在**同一个文件**上：resolve 每次返回的 URL 后缀可能变
        // （代理改写 / 重定向 / 加了不同 query），按后缀生成文件名会让上次下的一半
        // 变成孤儿文件、进度归零重下。固定用 source.bin 承载「正在下」的文件，
        // 下载完成后再按真实容器改名。
        val target = File(dir, SOURCE_FILE_PREFIX + DOWNLOADING_EXT)
        adoptExistingProduct(dir, target)
        val abort = OfflineProgressiveDownloader.AbortChecker {
            pausedAll || pauseIds.contains(id) || cancelIds.contains(id)
        }
        val result = OfflineProgressiveDownloader.download(
            task.resolvedUrl.orEmpty(),
            headers,
            target,
            abort,
        ) { bytes, total ->
            publishLive(id, OfflineLive(downloadedBytes = bytes, totalBytes = total))
        }
        if (cancelIds.contains(id)) {
            runBlocking { removeEpisodeRow(task) }
            postChanged()
            return
        }
        if (result.paused || pauseIds.contains(id) || pausedAll) {
            pauseIds.remove(id)
            task.status = OfflineEpisode.STATUS_PAUSED
            task.downloadedBytes = if (target.exists()) target.length() else 0
            // 总量未知（0）时保留库里原值：清成 0 会让「已下载 x / 总量」退化成「已下载 x」
            if (result.totalBytes > 0) task.totalBytes = result.totalBytes
            task.updateTime = System.currentTimeMillis()
            persist(task)
            // 暂停后速度归零并丢掉采样点：继续时从头采样，不会算出跨暂停的假速度
            clearSpeed(id)
            _live.update { current ->
                val previous = current[id]
                if (previous == null) {
                    current
                } else {
                    current + (id to previous.copy(bytesPerSecond = 0))
                }
            }
            postChanged()
            return
        }
        if (result.playlistContent) {
            // 「直链」实际返回 m3u8 播放列表：删掉误存文件，转 HLS 流水线
            target.delete()
            task.mediaType = OfflineEpisode.TYPE_HLS
            persist(task)
            runHls(task, dir, headers)
            return
        }
        if (!result.success) {
            failTask(task, result.failure ?: OfflineFailure.HTTP_FAILED)
            return
        }
        // 先剥防盗链伪装（部分源把真视频包成「占位图头 + 视频负载」）
        if (OfflineContentSniff.stripImageWrapper(target) < 0) {
            target.delete()
            failTask(task, OfflineFailure.CONTENT_INVALID)
            return
        }
        // 源站可能无视 Accept-Encoding: identity 仍回 gzip，OkHttp 只解压它自己请求的压缩
        // ⇒ 视频被按压缩字节落盘（体积对得上，但所有解封装器都读不了）。这里就地解压。
        if (OfflineContentSniff.expandGzipIfNeeded(target)) {
            AppLog.i("echo-offline-task: expanded gzip id=" + id + " bytes=" + target.length())
        }
        // 按字节头认容器，**不再转封装**：
        // ① 合成（MediaMuxer 转封装）只是换容器，遇到平台不支持的组合必然失败，
        //    还会把已经下好的原文件删掉 —— 用户看到的就是「目录里有 mp4 却打不开」；
        // ② 平台 MediaExtractor 支持的容器比播放内核（media3）窄，拿它当判据会把能播的判死。
        val container = OfflineContentSniff.detectContainer(OfflineContentSniff.sniff(target, 4096))
        if (container == null) {
            // 认不出容器 = 多半是**缺头残片**（续传起了错偏移）或非媒体内容。
            // 真机证据：`head=isomiso2avc1mp41...` = 完好的 MP4 但丢了开头 8 字节的 ftyp box。
            // 这类文件确定性损坏，交出去只会让用户在播放器里再失败一次，且占着空间。
            AppLog.i("echo-offline-task: content unusable id=" + id +
                " size=" + target.length() + " head=" + headHex(target))
            target.delete()
            failTask(task, OfflineFailure.CONTENT_INVALID)
            return
        }
        if (!PLAYABLE_CONTAINERS.contains(container)) {
            AppLog.i("echo-offline-task: content unusable id=" + id + " reason=unsupported container: " + container)
            target.delete()
            failTask(task, OfflineFailure.CONTENT_INVALID)
            return
        }
        // 扩展名不可信（源站常把 TS/fMP4 伪装成 .mp4）：按真实容器改名后再落库，
        // 否则用户在文件管理器里看到「mp4」却放不了
        val product = renameToContainer(target, dir, container)
        task.localFilePath = product.absolutePath
        task.totalBytes = product.length()
        task.downloadedBytes = task.totalBytes
        finishTask(task)
    }

    /** 前 32 字节的十六进制，仅在容器认不出时打印，用来定位「下完了却认不出」的源。 */
    private fun headHex(file: File): String {
        val head = OfflineContentSniff.sniff(file, 32)
        if (head.isEmpty()) return "empty"
        val builder = StringBuilder(head.size * 3)
        for (byte in head) {
            val value = byte.toInt() and 0xFF
            if (builder.isNotEmpty()) builder.append(' ')
            builder.append(HEX_UPPER[(value shr 4) and 0x0F]).append(HEX_UPPER[value and 0x0F])
        }
        return builder.toString()
    }

    private val HEX_UPPER = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'A', 'B', 'C', 'D', 'E', 'F')

    /**
     * 续传前把「上次已完成改名」的产物认回来。
     *
     * 旧版本按 URL 后缀命名（`source.mp4`/`source.ts`…），改名后再次 resume 时
     * 如果只看 `source.bin`，就会从 0 重下已经下完的部分。这里把同目录下唯一的、
     * **文件头能识别出容器**的 `source.*` 认成下载中的文件。
     *
     * 缺头的残片一律不认：那些文件本身已经损坏，继续续传只会把错误偏移固化下来。
     */
    private fun adoptExistingProduct(dir: File, downloading: File) {
        if (downloading.exists() && downloading.length() > 0) return
        val candidates = dir.listFiles { file ->
            file.isFile && file.name.startsWith(SOURCE_FILE_PREFIX) &&
                file.name != downloading.name && file.length() > 0 &&
                OfflineContentSniff.detectContainer(OfflineContentSniff.sniff(file, 4096)) != null
        }
        if (candidates == null || candidates.size != 1) return
        val previous = candidates[0]
        val size = previous.length()
        if (previous.renameTo(downloading)) {
            AppLog.i("echo-offline-task: adopt previous " + previous.name + " (" + size + ")")
        }
    }

    /**
     * 把下载产物改名为「真实容器」后缀。
     *
     * @param container 字节头判出的容器短名；null 表示无法识别（保留原文件名）
     */
    private fun renameToContainer(target: File, dir: File, container: String?): File {
        if (container.isNullOrEmpty()) return target
        val renamed = File(dir, SOURCE_FILE_PREFIX + container)
        if (renamed.absolutePath == target.absolutePath) return target
        if (renamed.exists()) renamed.delete()
        return if (target.renameTo(renamed)) {
            AppLog.i("echo-offline-task: rename " + target.name + " -> " + renamed.name)
            renamed
        } else {
            target
        }
    }

    private fun runHls(task: OfflineEpisode, dir: File, headers: Map<String, String>?) {
        val id = task.id
        val abort = OfflineHlsDownloader.AbortChecker {
            pausedAll || pauseIds.contains(id) || cancelIds.contains(id)
        }
        val refresher = OfflineHlsDownloader.PlaylistRefresher {
            val fresh = OfflinePlayUrlResolver.resolve(task.sourceKey, task.flag, task.rawUrl)
            if (!fresh.ok || fresh.url.isNullOrEmpty()) {
                null
            } else {
                task.resolvedUrl = fresh.url
                task.headersJson = headersToJson(fresh.headers)
                persist(task)
                OfflineHlsDownloader.Refreshed().also {
                    it.url = fresh.url.orEmpty()
                    it.headers = fresh.headers
                }
            }
        }
        val result = OfflineHlsDownloader.download(
            task.resolvedUrl.orEmpty(),
            headers,
            dir,
            abort,
            { done, total, bytes, totalBytes ->
                publishLive(
                    id,
                    OfflineLive(
                        downloadedBytes = bytes,
                        totalBytes = totalBytes,
                        segmentsDone = done,
                        segmentsTotal = total,
                    ),
                )
            },
            refresher,
        )
        if (cancelIds.contains(id)) {
            runBlocking { removeEpisodeRow(task) }
            postChanged()
            return
        }
        if (result.paused || pauseIds.contains(id) || pausedAll) {
            pauseIds.remove(id)
            task.status = OfflineEpisode.STATUS_PAUSED
            task.downloadedBytes = OfflineStorage.dirSize(dir)
            task.updateTime = System.currentTimeMillis()
            persist(task)
            clearSpeed(id)
            _live.update { current ->
                val previous = current[id]
                if (previous == null) {
                    current
                } else {
                    current + (id to previous.copy(bytesPerSecond = 0))
                }
            }
            postChanged()
            return
        }
        if (!result.success) {
            failTask(task, result.failure ?: OfflineFailure.SEGMENT_FAILED)
            return
        }
        // 分片已全部落盘（parts + 本地 index.m3u8），这就是可离线播放的完整产物
        // （`HlsMediaSource` 直接可播，与在线播放同一条解封装路径）。
        //
        // **不再做 MP4 合成**：`MediaMuxer` 的样本表不校验，转封装是「有体积、不报错、
        // 打不开」的主要来源；而分片模式本身就能播，合成只是可选项，收益不抵风险。
        val playlistFile = result.localPlaylistPath?.let { File(it) }
        if (playlistFile == null || !playlistFile.exists()) {
            failTask(task, OfflineFailure.CONCAT_FAILED)
            return
        }
        // 清掉旧版本留下的合成产物：它们要么是写坏的 mp4（用户点开会失败），
        // 要么是拼接用的临时整文件（双倍占盘），现在统一以分片模式为准
        deleteLegacyMergeFiles(dir)
        task.localFilePath = playlistFile.absolutePath
        task.totalBytes = OfflineStorage.dirSize(dir)
        task.downloadedBytes = task.totalBytes
        finishTask(task)
    }

    /** 删除旧版本「合成 MP4」链路留下的产物（`index.mp4` 与 `parts/concat.*`）。 */
    private fun deleteLegacyMergeFiles(dir: File) {
        File(dir, LEGACY_MERGED_FILE).takeIf { it.exists() }?.delete()
        val parts = File(dir, OfflineStorage.PARTS_DIR_NAME)
        if (parts.isDirectory) {
            for (name in LEGACY_CONCAT_FILES) {
                File(parts, name).takeIf { it.exists() }?.delete()
            }
        }
    }

    private fun finishTask(task: OfflineEpisode) {
        AppLog.i("echo-offline-task: done id=" + task.id +
            " bytes=" + task.totalBytes + " file=" + task.localFilePath)
        task.status = OfflineEpisode.STATUS_DONE
        task.errMsg = null
        task.updateTime = System.currentTimeMillis()
        persist(task)
        _live.update { it - task.id }
        synchronized(lastPersistAt) { lastPersistAt.remove(task.id) }
        clearSpeed(task.id)
        _events.tryEmit(OfflineEvent.Done(task.id))
        postChanged()
    }

    private fun failTask(task: OfflineEpisode, failure: OfflineFailure) {
        val retry = retryCounts[task.id] ?: 0
        if (retry < MAX_AUTO_RETRY) {
            retryCounts[task.id] = retry + 1
            retryAt[task.id] = System.currentTimeMillis() + RETRY_DELAY_MS
            task.status = OfflineEpisode.STATUS_WAITING
            task.errMsg = failure.name
            task.updateTime = System.currentTimeMillis()
            persist(task)
            postChanged()
            AppLog.i("echo-offline-task: " + "retry " + (retry + 1) + " failure=" + failure.name)
            return
        }
        retryCounts.remove(task.id)
        retryAt.remove(task.id)
        AppLog.i("echo-offline-task: failed id=" + task.id + " reason=" + failure.name)
        task.status = OfflineEpisode.STATUS_FAILED
        task.errMsg = failure.name
        task.updateTime = System.currentTimeMillis()
        persist(task)
        _live.update { it - task.id }
        synchronized(lastPersistAt) { lastPersistAt.remove(task.id) }
        clearSpeed(task.id)
        _events.tryEmit(OfflineEvent.Failed(task.id, failure))
        postChanged()
    }

    private fun clearSpeed(id: Int) {
        speedSamples.remove(id)
        lastSpeeds.remove(id)
    }

    private fun publishLive(id: Int, value: OfflineLive) {
        val measured = withSpeed(id, value)
        _live.update { it + (id to measured) }
        persistLiveBytes(id, measured)
        ensureSpeedTicker(id)
    }

    /**
     * 保底每秒刷一次速度。
     *
     * 下载器的进度回调频率取决于它的实现（HLS 只在**分片完成**时回调，大分片可能几秒才跳一次），
     * 只靠回调算速度会让界面上的读数长时间不动。这里用 1s 定时器按**最近一次累计字节**
     * 重算并在数值变化时推一帧，保证「一秒至少更新一次」。
     */
    private fun ensureSpeedTicker(id: Int) {
        if (speedTickers[id] == true) return
        speedTickers[id] = true
        ioScope.launch {
            try {
                while (true) {
                    delay(SPEED_TICK_MS)
                    val current = _live.value[id] ?: break
                    if (!isStillActive(id)) break
                    // 用当前累计字节对「上一秒」再算一次：回调没来也能反映真实速率
                    val previous = speedSamples[id] ?: break
                    val now = System.currentTimeMillis()
                    val elapsed = now - previous.atMs
                    if (elapsed < SPEED_MIN_INTERVAL_MS) continue
                    val delta = current.downloadedBytes - previous.bytes
                    // 同上：没有增量时沿用上一次的非零值，避免读数闪没
                    val speed = if (delta <= 0) (lastSpeeds[id] ?: 0L) else (delta * 1000L / elapsed)
                    speedSamples[id] = SpeedSample(now, current.downloadedBytes)
                    lastSpeeds[id] = speed
                    if (speed != current.bytesPerSecond) {
                        _live.update { it + (id to current.copy(bytesPerSecond = speed)) }
                    }
                }
            } catch (ignored: Throwable) {
            } finally {
                speedTickers.remove(id)
            }
        }
    }

    private fun isStillActive(id: Int): Boolean = _live.value[id] != null

    /**
     * 由相邻两次进度快照算瞬时速度。
     *
     * 下载器只上报累计字节（HLS 按分片、直链按流），速度在这里统一算，
     * 避免每个下载器各维护一份计时逻辑。
     *
     * ⚠️ **这一拍算不出非零值时沿用上一次的非零值**：HLS 分片之间没有字节增量、
     * 直链的 500ms 回调也可能刚好落在两次 read 之间，若老老实实报 0，界面上的
     * 「x MB/s」就会一下消失一下出现。真正停下（暂停/完成）由 `clearSpeed` 清空。
     */
    private fun withSpeed(id: Int, value: OfflineLive): OfflineLive {
        val now = System.currentTimeMillis()
        val previous = speedSamples[id]
        speedSamples[id] = SpeedSample(now, value.downloadedBytes)
        if (previous == null) return value.copy(bytesPerSecond = 0)
        val elapsed = now - previous.atMs
        if (elapsed < SPEED_MIN_INTERVAL_MS) {
            // 间隔太短会把抖动放大，保留上一拍的估算值
            return value.copy(bytesPerSecond = lastSpeeds[id] ?: 0)
        }
        val delta = value.downloadedBytes - previous.bytes
        val speed = if (delta <= 0) (lastSpeeds[id] ?: 0L) else (delta * 1000L / elapsed)
        lastSpeeds[id] = speed
        return value.copy(bytesPerSecond = speed)
    }

    private class SpeedSample(val atMs: Long, val bytes: Long)

    /**
     * 「已下载字节」节流落库。
     *
     * 库里的 `downloadedBytes` 原本只在暂停/完成时写，下载途中恒为 0，
     * 于是缓存列表卡片与缓存集数页的「占用 / 已下载大小」全程不动（只有进度条（实时流）在走）。
     * 这里按 [LIVE_PERSIST_INTERVAL_MS] 节流写入，退出页面再进来也能看到进度。
     */
    private fun persistLiveBytes(id: Int, value: OfflineLive) {
        val now = System.currentTimeMillis()
        synchronized(lastPersistAt) {
            val previous = lastPersistAt[id] ?: 0L
            if (now - previous < LIVE_PERSIST_INTERVAL_MS) return
            lastPersistAt[id] = now
        }
        ioScope.launch {
            try {
                val episode = AppGraph.offlineRepository.episode(id) ?: return@launch
                if (episode.status != OfflineEpisode.STATUS_DOWNLOADING) return@launch
                episode.downloadedBytes = value.downloadedBytes
                if (value.totalBytes > 0) episode.totalBytes = value.totalBytes
                episode.updateTime = now
                AppGraph.offlineRepository.update(episode)
            } catch (th: Throwable) {
                AppLog.d("echo-offline-task", "persist live bytes failed")
            }
        }
    }

    private fun isSessionProxyUrl(url: String): Boolean =
        url.startsWith("http://127.0.0.1") || url.startsWith("https://127.0.0.1") ||
            url.startsWith("http://localhost") || url.startsWith("https://localhost")

    private fun headersToJson(headers: Map<String, String>?): String? {
        if (headers == null || headers.isEmpty()) return null
        return try {
            val json = JSONObject()
            for ((key, value) in headers) json.put(key, value)
            json.toString()
        } catch (th: Throwable) {
            null
        }
    }

    private fun headersFromJson(raw: String?): HashMap<String, String>? {
        if (raw.isNullOrEmpty()) return null
        return try {
            val json = JSONObject(raw)
            val map = HashMap<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                map[key] = json.optString(key, "")
            }
            if (map.isEmpty()) null else map
        } catch (th: Throwable) {
            null
        }
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    // i18n: keep —— 落盘文件名前缀
    private const val SOURCE_FILE_PREFIX = "source."

    // i18n: keep —— 下载中的临时扩展名（完成后按真实容器改名）
    private const val DOWNLOADING_EXT = "bin"

    // i18n: keep —— 旧版本「合成 MP4」产物的文件名（只为清理）
    private const val LEGACY_MERGED_FILE = "index.mp4"

    // i18n: keep
    private val LEGACY_CONCAT_FILES = listOf("concat.mp4", "concat.ts")

    /** 播放内核（media3 平台解封装+内置解码）确实能播的容器；其余下载成功也标失败。 */
    private val PLAYABLE_CONTAINERS = setOf("mp4", "ts", "mkv", "flv", "ogg", "flac", "mp3", "aac", "wav")
}
