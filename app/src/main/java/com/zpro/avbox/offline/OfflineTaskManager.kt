package com.zpro.avbox.offline

import com.zpro.avbox.data.AppGraph
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.base.App
import com.zpro.avbox.sourcedata.OfflinePlayUrlResolver
import com.zpro.avbox.util.AppContextHolder
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.HostProxyPort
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
    /**
     * 完成比例（0~1）。
     *
     * ⚠️ **分片优先于字节**。HLS 没有整集总长，`totalBytes` 只能填「已完成分片的
     * 长度之和」（[OfflineHlsDownloader] 的 `declaredBytes`），它随下载单调增长；
     * 若按 `downloadedBytes / totalBytes` 算，分子分母一起涨 ⇒ 比例恒在 100% 附近
     * 抖动（真机症状：通知进度条一开始就快满、随后来回弹）。
     * 分片数才是 HLS 的真实进度口径，所以有分片计数时一律用它。
     */
    val fraction: Float
        get() = when {
            segmentsTotal > 0 -> (segmentsDone.toFloat() / segmentsTotal).coerceIn(0f, 1f)
            totalBytes > 0 -> (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
            else -> 0f
        }
}

/** 结构性变化事件（增删、完成、失败）；进度走 [OfflineTaskManager.live]。 */
sealed interface OfflineEvent {
    data object Changed : OfflineEvent

    data class Done(
        val episodeId: Int,
        /** 剧名（完成通知用） */
        val title: String = "",
        /** 集名（完成通知用） */
        val episodeName: String = "",
    ) : OfflineEvent

    data class Failed(val episodeId: Int, val failure: OfflineFailure) : OfflineEvent
}

/**
 * 应用内缓存（离线下载）总调度。
 *
 * - 队列：**全局同时只跑 1 集**（[MAX_CONCURRENT_SLOTS]）。原因见 [OfflineProxyGate]：
 *   部分爬虫 jar 在进程内自起的代理服务只有一份「当前资源」游标，并发请求会互相串流，
 *   表现为「下 3 集得到 3 份相同内容」。这个串行是**正确性要求**，不是性能取舍；
 * - 状态机：等待 → 解析中 → 下载中 → 完成 / 暂停 / 失败；
 * - 支持暂停 / 继续 / 取消 / 重试，断点续传精确到分片；
 * - **暂停/恢复按剧集（[pauseGroup]/[resumeGroup]）**：A 剧暂停不影响 B 剧，且被暂停的
 *   剧会让出槽位给别的剧；恢复的任务重新排队（排到现有等待之后）；
 * - 进度以 [StateFlow] 广播、结构变化以 [SharedFlow] 广播（**不用 EventBus**）。
 *
 * 线程模型：调度走 [scheduler]；[pump] 负责「补满槽位」，可被任意线程重入
 * （[pumping] 兜底）。数据库访问在调度线程内用 `runBlocking` 同步完成（DB 单线程队列，顺序确定）。
 */
object OfflineTaskManager {

    /**
     * 全局同时下载的集数上限。
     *
     * **必须是 1**：目标源走的是爬虫 jar 在进程内自起的代理，那条链路多请求并发会串流
     * （设备实测：三个并发请求返回的首 2MB 与 `Content-Range` 完全一致，串行则各不相同）。
     * 调大只会让「多集下载成同一份内容」复现。
     */
    private const val MAX_CONCURRENT_SLOTS = 2

    private const val MAX_AUTO_RETRY = 3

    /** 同一集被启动自检判坏的次数上限；超过就停在 FAILED，不再自动重下（防死循环） */
    private const val MAX_SANITIZE_STRIKES = 2

    /** 进程内的自检判定次数（episodeId -> 次数） */
    private val sanitizeStrikes = ConcurrentHashMap<Int, Int>()

    private const val RETRY_DELAY_MS = 5_000L

    /**
     * 配置未就绪时的重排间隔。
     *
     * 比普通重试略长：配置加载通常 1~3 秒完成，这段空转不能把 CPU 和 DB 打满，
     * 但也不能太长（用户热启动后盯着列表等数字动）。
     */
    private const val CONFIG_NOT_READY_DELAY_MS = 1_500L

    /**
     * 闸门占用超过这个时长就视为「下载线程卡死」，强制回收。
     *
     * 单集单片段的读超时是 30s（见 OfflineHttp），这里留足余量：正常任务不会碰到，
     * 只有 finally 没跑到的异常路径才会触发。
     */
    private const val GATE_STUCK_MS = 10 * 60 * 1000L

    /**
     * 产物字节数与服务端声明总长允许的偏差。
     *
     * 取 1MB：正常的 CDN 充其量差末尾几十字节，而「游标被改走」造成的偏差是
     * 两集体积之差（通常几十到几百 MB），两者数量级完全不同，不会误判。
     */
    private const val SIZE_TOLERANCE_BYTES = 1024L * 1024L

    /** 下载途中把实时字节写库的最小间隔（进度条走 live，列表数字靠这个跟上） */
    private const val LIVE_PERSIST_INTERVAL_MS = 3_000L

    /** 算速度的最小采样间隔：太短会把抖动放大 */
    private const val SPEED_MIN_INTERVAL_MS = 400L

    /** 通知分组快照重算的最小间隔（进度回调很密，别每次都打库） */
    private const val GROUPS_REFRESH_INTERVAL_MS = 900L

    /** 泵退出后补槽的延时（覆盖「判断瞬间有任务收尾」的竞态窗口） */
    private const val RETRY_PUMP_DELAY_MS = 120L

    /** 速度刷新周期：保证界面至少每秒更新一次（下载器回调可能很久才来） */
    private const val SPEED_TICK_MS = 1_000L

    private val scheduler: ExecutorService = Executors.newFixedThreadPool(MAX_CONCURRENT_SLOTS) { runnable ->
        Thread(runnable, "offline-download").apply { isDaemon = true }
    }

    /** 只用于「不阻塞调度循环」的 DB 写与删除（与调度线程的 runBlocking 读互不冲突） */
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 泵重入保护：任意线程（UI / 网络回调 / 下载线程收尾）都可能触发补槽 */
    private val pumping = AtomicBoolean(false)

    /** 「等配置就绪再补槽」的排程去重标志，避免同时堆出多个延时协程 */
    private val configRetryPending = AtomicBoolean(false)

    /** 闸门巡检的排程去重标志 */
    private val gateWatchdogPending = AtomicBoolean(false)

    /** 已占用下载槽位的集（内存态：避免刚 claim 还没落库时被重复取走） */
    private val activeIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    private val pauseIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    private val cancelIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    /**
     * 因网络门禁（仅 Wi-Fi 模式切到流量）被暂停的集。
     *
     * 与用户手动暂停分开记：切回 Wi-Fi 时**只**自动续跑这里面的集，
     * 用户自己点暂停的不会被"粘"起来。
     */
    private val networkPausedIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    private val retryCounts = ConcurrentHashMap<Int, Int>()

    private val retryAt = ConcurrentHashMap<Int, Long>()

    /** 内存排队序号：入队 / 恢复时打上当前时间，保证「后进来的排到后面」 */
    private val queueAt = ConcurrentHashMap<Int, Long>()

    /** 实时字节落库节流：episodeId -> 上次写入时间（3 个下载线程并发访问） */
    private val lastPersistAt = ConcurrentHashMap<Int, Long>()

    /** 网速采样：episodeId -> 上一次快照 */
    private val speedSamples = ConcurrentHashMap<Int, SpeedSample>()

    /** 最近一次算出的速度（间隔过短时沿用） */
    private val lastSpeeds = ConcurrentHashMap<Int, Long>()

    /** 正在跑的 1s 速度刷新任务（episodeId -> true） */
    private val speedTickers = ConcurrentHashMap<Int, Boolean>()

    private val _live = MutableStateFlow<Map<Int, OfflineLive>>(emptyMap())

    /**
     * 已领到下载槽位的集（实时暴露给 UI）。
     *
     * 与 [activeIds] 同步维护，但这里只调**一次** `_live` 更新：`resume()` 落库 WAITING 之后
     * 到调度线程改成 RESOLVING 之间存在一帧，UI 若只看 DB 状态就会先画出「等待中」的时钟图标
     * 再跳到「下载中」的箭头（暂停→继续时闪一下）。UI 用 [isRunning] 把这一帧纠正成下载中。
     */
    private val _runningIds = MutableStateFlow<Set<Int>>(emptySet())

    /** 已占用槽位的集；UI 判「这一帧是不是在跑」用。 */
    val runningIds: StateFlow<Set<Int>> = _runningIds.asStateFlow()

    private fun markRunning(id: Int, running: Boolean) {
        if (running) {
            if (activeIds.add(id)) _runningIds.value = activeIds.toSet()
        } else {
            if (activeIds.remove(id)) _runningIds.value = activeIds.toSet()
        }
    }

    /**
     * 正在跑的集的 groupKey（episodeId -> groupKey）。
     *
     * 用来推导「哪些组已经占着名额」：同一组同时只允许跑一集（见 [OfflineQueue.claimableByGroup]），
     * 否则同组的多个任务会并发打同一个有状态中转地址，互相串流。
     * 在 claim / 收尾两处配对维护，[markRunning] 之外单独记是为了不改它的既有语义。
     */
    private val runningGroups = ConcurrentHashMap<Int, String>()

    private val safeConcurrentIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    private fun busyGroupKeys(): Set<String> = OfflineQueue.busyGroupsOf(runningGroups, safeConcurrentIds)

    val live: StateFlow<Map<Int, OfflineLive>> = _live.asStateFlow()

    private val _events = MutableSharedFlow<OfflineEvent>(extraBufferCapacity = 64)

    val events: SharedFlow<OfflineEvent> = _events.asSharedFlow()

    @Volatile
    private var recovered = false

    /**
     * App 启动时调用：上次异常退出残留的「下载中 / 解析中 / 等待中」一律打回暂停。
     *
     * 重启后不自动续跑 —— 未完成任务全部停在 PAUSED，缓存集数页头部因此显示「全部开始」，
     * 由用户手动继续（也避免启动瞬间配置未就绪时 `pump()` 被打回而永久卡在 WAITING）。
     */
    fun recoverOnStart() {
        if (recovered) return
        recovered = true
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes()
                val now = System.currentTimeMillis()
                for (episode in all) {
                    if (episode.status == OfflineEpisode.STATUS_DOWNLOADING ||
                        episode.status == OfflineEpisode.STATUS_RESOLVING ||
                        episode.status == OfflineEpisode.STATUS_WAITING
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
                // 仅 Wi-Fi 模式且当前是流量：不自动续跑（等网络回调触发）
                if (hasWaiting && canStartNow()) {
                    OfflineService.start(AppContextHolder.context())
                    pump()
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
        val stamps = OfflineDoneStampStore.load()
        var stampsChanged = false
        val doneIds = HashSet<Int>()
        for (episode in all) {
            if (episode.status != OfflineEpisode.STATUS_DONE) continue
            val path = episode.localFilePath
            if (path.isNullOrEmpty()) continue
            // 本地 m3u8 是降级模式的分片索引，不按单文件验
            if (path.endsWith(OfflineStorage.LOCAL_PLAYLIST, ignoreCase = true)) continue
            val file = File(path)
            val signature = OfflineDoneStampStore.signature(file)
            if (stamps[episode.id] == signature) {
                sanitizeStrikes.remove(episode.id)
                doneIds.add(episode.id)
                continue
            }
            val reason = productProblem(file)
            if (reason == null) {
                sanitizeStrikes.remove(episode.id)
                stamps[episode.id] = signature
                stampsChanged = true
                doneIds.add(episode.id)
                continue
            }
            if (stamps.remove(episode.id) != null) stampsChanged = true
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
        if (stamps.keys.retainAll(doneIds)) stampsChanged = true
        if (stampsChanged) OfflineDoneStampStore.save(stamps)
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

    /**
     * 入队（可多集）。已有同集条目会被重置为等待态并排到队尾。
     *
     * ⚠️ **同一批内按传入顺序分配排队序号**（`now + i`），不要全用同一个 `now`：
     * `OfflineQueue.pickNext` 在序号相同时按集号升序取下一个，于是「倒序下载」
     * 会悄悄退回正序执行 —— 用户勾的是倒序，缓存页也是倒序，只有下载先后不对。
     * 这里让序号随列表位置递增，`pickNext` 就会严格按调用方给的顺序跑。
     */
    fun enqueue(episodes: List<OfflineEpisode>) {
        if (episodes.isEmpty()) return
        AppLog.i("echo-offline-task: enqueue count=" + episodes.size +
            " first=" + episodes.firstOrNull()?.episodeName)
        ioScope.launch {
            val now = System.currentTimeMillis()
            try {
                episodes.forEachIndexed { position, episode ->
                    val id = episode.id
                    if (id > 0) {
                        pauseIds.remove(id)
                        networkPausedIds.remove(id)
                        cancelIds.remove(id)
                        retryCounts.remove(id)
                        retryAt.remove(id)
                    }
                    episode.status = OfflineEpisode.STATUS_WAITING
                    if (episode.createTime <= 0) episode.createTime = now + position
                    episode.updateTime = now
                    if (episode.id > 0) {
                        AppGraph.offlineRepository.update(episode)
                    } else {
                        episode.id = AppGraph.offlineRepository.insert(episode).toInt()
                    }
                    // 进程重启后只有库里的 createTime 可用，所以两者都按位置递增。
                    queueAt[episode.id] = now + position
                }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
            postChanged()
            OfflineService.start(AppContextHolder.context())
            pump()
        }
    }

    fun pause(episodeId: Int) {
        AppLog.i("echo-offline-task: pause id=" + episodeId)
        pauseIds.add(episodeId)
        networkPausedIds.remove(episodeId)
        // 立刻打断**本集**的在途请求：多集并发时不能连累别的剧/别的集
        OfflineHttp.cancelEpisode(episodeId)
        // 等待中的条目还没进调度槽位（`processTask` 不会跑到），只加 `pauseIds` 不会改库，
        // UI 读的仍是 WAITING ⇒ 点了暂停却毫无反馈。这里直接落 PAUSED。
        ioScope.launch {
            try {
                val episode = AppGraph.offlineRepository.episode(episodeId) ?: return@launch
                if (episode.status != OfflineEpisode.STATUS_WAITING) return@launch
                // `pauseIds` 里保留标记：条目若刚好被调度线程取走，`processTask` 会看到它并转 PAUSED
                episode.status = OfflineEpisode.STATUS_PAUSED
                episode.updateTime = System.currentTimeMillis()
                AppGraph.offlineRepository.update(episode)
                postChanged()
                maybeStopService()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    fun resume(episodeId: Int) {
        pauseIds.remove(episodeId)
        // 手动继续视为用户接管：清掉网络暂停标记，之后网络恢复不再重复拉它
        networkPausedIds.remove(episodeId)
        cancelIds.remove(episodeId)
        retryCounts.remove(episodeId)
        retryAt.remove(episodeId)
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
                    // 单集继续也排到队尾：插到正在排队/下载的任务前面会打乱全局顺序
                    queueAt[episode.id] = System.currentTimeMillis()
                    OfflineService.start(AppContextHolder.context())
                    // 同 resumeGroup：先占槽再刷新，避免闪一帧等待图标
                    pump()
                    postChanged()
                }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /**
     * 暂停**一整部剧**（缓存集数页的「全部暂停」）。
     *
     * 只影响本组在途请求与条目；别的剧继续跑（腾出的槽位由 [pump] 补上）。
     */
    fun pauseGroup(groupKey: String) {
        AppLog.i("echo-offline-task: pauseGroup key=" + groupKey)
        // 立刻打断本组在途连接（阻塞中的连接可能长时间无响应）
        OfflineHttp.cancelGroup(groupKey)
        ioScope.launch {
            try {
                val now = System.currentTimeMillis()
                val group = AppGraph.offlineRepository.allEpisodes().filter { it.groupKey() == groupKey }
                var changed = false
                for (episode in group) {
                    networkPausedIds.remove(episode.id)
                    pauseIds.add(episode.id)
                    when (episode.status) {
                        OfflineEpisode.STATUS_WAITING,
                        OfflineEpisode.STATUS_RESOLVING,
                        OfflineEpisode.STATUS_DOWNLOADING,
                        -> {
                            // 同 pauseAll：先落库再清 live，否则 HLS 的进度会归零
                            persistLiveProgress(episode)
                            episode.status = OfflineEpisode.STATUS_PAUSED
                            episode.updateTime = now
                            AppGraph.offlineRepository.update(episode)
                            changed = true
                        }
                    }
                }
                if (changed) {
                    clearGroupLive(groupKey)
                    postChanged()
                }
                maybeStopService()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /**
     * 恢复**一整部剧**（缓存集数页的「全部开始」）。
     *
     * 恢复的集会被重新排队（[queueAt] = 当前时间）⇒ 排到所有现有等待项之后；
     * 前面没有任务时自然轮到它下载。
     */
    fun resumeGroup(groupKey: String) {
        AppLog.i("echo-offline-task: resumeGroup key=" + groupKey)
        ioScope.launch {
            try {
                val now = System.currentTimeMillis()
                val group = AppGraph.offlineRepository.allEpisodes().filter { it.groupKey() == groupKey }
                var hasWaiting = false
                for (episode in group) {
                    retryCounts.remove(episode.id)
                    retryAt.remove(episode.id)
                    networkPausedIds.remove(episode.id)
                    pauseIds.remove(episode.id)
                    if (episode.status == OfflineEpisode.STATUS_PAUSED ||
                        episode.status == OfflineEpisode.STATUS_FAILED
                    ) {
                        if (episode.status == OfflineEpisode.STATUS_FAILED) {
                            episode.resolvedUrl = null
                            episode.headersJson = null
                        }
                        episode.status = OfflineEpisode.STATUS_WAITING
                        episode.errMsg = null
                        episode.updateTime = now
                        AppGraph.offlineRepository.update(episode)
                        queueAt[episode.id] = now
                        hasWaiting = true
                    }
                }
                if (hasWaiting) {
                    OfflineService.start(AppContextHolder.context())
                    // ⚠️ 必须先 pump（同步占槽）再 postChanged：
                    // 若先通知 UI 再补槽，前 N 集此刻在库里还是 WAITING 且无槽位
                    // ⇒ UI 先画一帧「等待中」时钟图标，随后才跳成下载中（真机看到的闪一下）。
                    pump()
                }
                postChanged()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /**
     * 把「实时进度」写进**已从库里读出的实体**（不自己再查库、不自己提交）。
     *
     * 为什么暂停前必须先做这一步：暂停收尾会 [clearAllLive] / [clearGroupLive] 清掉实时流，
     * 而 UI 在实时流缺失时回退读 `OfflineEpisode.downloadedBytes`；这个字段只在暂停
     * **收尾函数**里写，而收尾函数跑在下载线程上、要等它察觉 `pauseIds` 才执行 ——
     * `pauseAll` 清 live 的时刻往往比它早（真机表现：点「全部暂停」进度条立刻归零，
     * 单集暂停因为只清自己那一条、且收尾紧跟其后，看着是好的）。
     *
     * 调用方随后会 `update(entity)`，所以这里只改字段，不落库。
     */
    /**
     * 把「当前进度」写进**已从库里读出的实体**（不自己再查库、不自己提交）。
     *
     * 为什么暂停前必须先做这一步：暂停收尾会 [clearAllLive] / [clearGroupLive] 清掉实时流，
     * 而 UI 在实时流缺失时回退读 `OfflineEpisode.downloadedBytes`。那个字段原本只在
     * 下载**收尾函数**里写，而收尾跑在下载线程上、要等它察觉 `pauseIds` 才执行，
     * `pauseAll` 清 live 的时刻往往更早 ⇒ 中间窗口里进度条归零。
     *
     * ## 三种数据源，优先级从高到低
     *
     * 1. **磁盘实际占用**（[OfflineStorage.dirSize]）——最可信。HLS 的分片已经落盘，
     *    即使 `_live` 里还没有任何一条进度（刚开始下载）也能算出真实值；
     * 2. `_live` 的实时字节——次之，用于直链那种「单文件写到一半」的场景；
     * 3. 保守起见不回退到 0：两者都拿不到时保留库里原值（宁可显示旧值也不显示 0）。
     *
     * 调用方随后会 `update(entity)`，所以这里只改字段，不落库。
     */
    private fun persistLiveProgress(episode: OfflineEpisode) {
        val id = episode.id
        val dir = episode.localDir?.takeIf { it.isNotEmpty() }?.let { File(it) }
        val onDisk = if (dir != null) OfflineStorage.dirSize(dir) else 0L
        val value = _live.value[id]
        val liveBytes = value?.downloadedBytes ?: 0L
        val best = maxOf(onDisk, liveBytes)
        if (best > 0L) episode.downloadedBytes = best
        // 分母同样要保住：HLS 的分片总字节在收尾前就可能已经知道
        val liveTotal = value?.totalBytes ?: 0L
        if (liveTotal > episode.totalBytes) episode.totalBytes = liveTotal
        val estimate = estimatedTotals[id] ?: 0L
        if (episode.totalBytes <= 0L && estimate > 0L) {
            episode.totalBytes = maxOf(estimate, episode.downloadedBytes)
        }
    }

    /** 暂停全部（通知栏汇总条的「暂停全部」，语义跨所有剧集）。 */
    fun pauseAll() {
        AppLog.i("echo-offline-task: pauseAll")
        OfflineHttp.cancelAll()
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes()
                val now = System.currentTimeMillis()
                var changed = false
                for (episode in all) {
                    networkPausedIds.remove(episode.id)
                    when (episode.status) {
                        OfflineEpisode.STATUS_WAITING,
                        OfflineEpisode.STATUS_RESOLVING,
                        OfflineEpisode.STATUS_DOWNLOADING,
                        -> {
                            pauseIds.add(episode.id)
                            // 先把实时进度落库再清 live：否则清空实时流后 UI 只能读库里的
                            // `downloadedBytes`，而 HLS 途中从不写它 ⇒ 进度条归零。
                            persistLiveProgress(episode)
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
                maybeStopService()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /**
     * 暂停/完成后清掉该组的实时进度：否则卡片会留着「下载中」的网速/进度残值。
     *
     * ⚠️ **只清速度，不清进度**。早先这里是整条移除（`_live - ids`），于是暂停瞬间
     * UI 从「有 live」跳到「无 live」，只能回退读库里的 `downloadedBytes`；而
     * `resumeGroup` 把状态改回 WAITING 时并不会重建 live，要等下载线程重新上报第一个
     * 分片才恢复 ⇒ 这中间进度条读的是 0/陈旧值（真机症状：暂停后归零，继续也不回来，
     * 必须重新解析才「恢复」）。
     *
     * 现在保留 `downloadedBytes` / `totalBytes`，只把速度归零，进度条数值原地不动。
     * 真正的清理交给下一次任务开始时的新快照（`publishLive` 会整体替换该条目）。
     */
    private fun clearGroupLive(groupKey: String) {
        ioScope.launch {
            try {
                val ids = AppGraph.offlineRepository.allEpisodes()
                    .filter { it.groupKey() == groupKey }
                    .map { it.id }
                    .toSet()
                if (ids.isEmpty()) return@launch
                zeroSpeed(ids)
            } catch (th: Throwable) {
                AppLog.d("echo-offline-task", "clear group live failed")
            }
        }
    }

    /** 暂停全部时清速度（进度值保留，理由见 [clearGroupLive]）。 */
    private fun clearAllLive() {
        zeroSpeed(_live.value.keys.toList())
    }

    /** 把指定集的实时速度归零，**保留已下载/总字节**。 */
    private fun zeroSpeed(ids: Collection<Int>) {
        if (ids.isEmpty()) return
        val targets = ids.toHashSet()
        _live.update { current ->
            if (current.isEmpty()) return@update current
            val next = HashMap<Int, OfflineLive>(current.size)
            for ((key, item) in current) {
                next[key] = if (targets.contains(key)) item.copy(bytesPerSecond = 0L) else item
            }
            next
        }
        for (id in targets) {
            speedSamples.remove(id)
            lastSpeeds.remove(id)
            speedTickers.remove(id)
        }
    }

    /** 全部开始（通知栏汇总条的「继续」）：跨所有剧集，且全部重新排队到队尾。 */
    fun resumeAll() {
        pauseIds.clear()
        networkPausedIds.clear()
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes()
                val now = System.currentTimeMillis()
                var hasWaiting = false
                for (episode in all) {
                    retryCounts.remove(episode.id)
                    retryAt.remove(episode.id)
                    if (episode.status == OfflineEpisode.STATUS_PAUSED ||
                        episode.status == OfflineEpisode.STATUS_FAILED
                    ) {
                        if (episode.status == OfflineEpisode.STATUS_FAILED) {
                            episode.resolvedUrl = null
                            episode.headersJson = null
                        }
                        episode.status = OfflineEpisode.STATUS_WAITING
                        episode.updateTime = now
                        AppGraph.offlineRepository.update(episode)
                        queueAt[episode.id] = now
                    }
                    if (episode.status == OfflineEpisode.STATUS_WAITING) hasWaiting = true
                }
                if (hasWaiting) {
                    OfflineService.start(AppContextHolder.context())
                    pump()
                }
                postChanged()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /**
     * 网络变化（由 [OfflineService] 的 `NetworkCallback` 驱动）。
     *
     * 需求 6：仅 Wi-Fi 模式下**下载途中切成流量必须立刻停**，而不是等下一个分片/轮询才发现。
     * - 切到流量：把在跑/排队的集落 PAUSED，并记进 [networkPausedIds]（与用户手动暂停分开）；
     * - 切回 Wi-Fi：只自动续跑 [networkPausedIds] 里的集，且重新排队到队尾。
     */
    fun onNetworkChanged(wifi: Boolean) {
        if (wifi) {
            resumeNetworkPaused()
        } else {
            pauseForNetwork()
        }
    }

    private fun pauseForNetwork() {
        if (!OfflineNotice.wifiOnly()) return
        if (OfflineNetwork.isWifiConnected(AppContextHolder.context())) return
        AppLog.i("echo-offline-task: network -> cellular, pause all")
        OfflineHttp.cancelAll()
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
                            networkPausedIds.add(episode.id)
                            pauseIds.add(episode.id)
                            episode.status = OfflineEpisode.STATUS_PAUSED
                            // 提示原因：否则用户看到「自己停了」不知为何
                            episode.errMsg = OfflineFailure.WIFI_REQUIRED.name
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
                // 全部暂停后没有任何可跑的任务 ⇒ 让前台服务自停，
                // 否则通知栏会一直挂着一条「正在缓存视频」（需求 2）。
                maybeStopService()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /**
     * 切回 Wi-Fi：自动续跑**被网络暂停**的集。
     *
     * 判据以数据库为准（`PAUSED` + `errMsg == WIFI_REQUIRED`），不完全依赖内存标记：
     * `networkPausedIds` 会因用户手动暂停/继续、删除、进程重启而变陈旧 —— 用它做白名单，
     * 会出现「手动继续某一集后，下一次网络事件把整部剧都拉起来」的串味。
     */
    private fun resumeNetworkPaused() {
        if (OfflineNotice.wifiOnly() && !OfflineNetwork.isWifiConnected(AppContextHolder.context())) return
        AppLog.i("echo-offline-task: network -> wifi, resume " + networkPausedIds.size)
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes()
                val now = System.currentTimeMillis()
                var hasWaiting = false
                for (episode in all) {
                    if (episode.status != OfflineEpisode.STATUS_PAUSED) continue
                    val byNetwork = episode.errMsg == OfflineFailure.WIFI_REQUIRED.name
                    if (!byNetwork && !networkPausedIds.contains(episode.id)) continue
                    networkPausedIds.remove(episode.id)
                    pauseIds.remove(episode.id)
                    episode.status = OfflineEpisode.STATUS_WAITING
                    episode.errMsg = null
                    episode.updateTime = now
                    AppGraph.offlineRepository.update(episode)
                    queueAt[episode.id] = now
                    hasWaiting = true
                }
                if (hasWaiting) {
                    OfflineService.start(AppContextHolder.context())
                    pump()
                }
                postChanged()
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            }
        }
    }

    /** 删除整组（含磁盘文件）。 */
    fun deleteGroup(groupKey: String) {
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes().filter { it.groupKey() == groupKey }
                for (episode in all) {
                    cancelIds.add(episode.id)
                    pauseIds.remove(episode.id)
                    networkPausedIds.remove(episode.id)
                    activeIds.remove(episode.id)
                    runningGroups.remove(episode.id)
                }
                queueAt.keys.removeAll { id -> all.any { it.id == id } }
                OfflineHttp.cancelGroup(groupKey)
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
                for (episode in all) {
                    cancelIds.add(episode.id)
                    networkPausedIds.remove(episode.id)
                }
                activeIds.clear()
                runningGroups.clear()
                safeConcurrentIds.clear()
                _runningIds.value = emptySet()
                queueAt.clear()
                OfflineHttp.cancelAll()
                // 全部取消后闸门必须归位：被取消的任务会在 finally 里也还一次，
                // release() 幂等，多还一次不会放大许可数。
                OfflineProxyGate.release()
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
                networkPausedIds.remove(episodeId)
                markRunning(episodeId, false)
                queueAt.remove(episodeId)
                OfflineHttp.cancelEpisode(episodeId)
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

    /**
     * 补满下载槽位（幂等、可重入）。
     *
     * 任意线程都可能调用：入队、恢复、网络恢复、某个任务收尾。用 [pumping] 保证同一时刻
     * 只有一个线程在挑任务，避免同一集被两个槽位重复取走。
     */
    private fun pump() {
        if (!pumping.compareAndSet(false, true)) return
        var blockedByConfig = false
        var blockedByGate = false
        try {
            while (activeIds.size < MAX_CONCURRENT_SLOTS) {
                if (!OfflinePlayUrlResolver.isConfigReady()) {
                    // 配置未就绪时 task 还没起，这里退避重排；不能走 canStartNow 的 break，
                    // 否则 finally 的 120ms 补偿会变成高频空转，而配置要好几百毫秒才装好。
                    blockedByConfig = true
                    break
                }
                if (!canStartNow()) break
                // 进程内代理只有一份游标：必须独占访问，否则并发请求会串流（见 OfflineProxyGate）。
                // 先挑任务再抢闸：抢不到就直接退出本轮，由持有者收尾时再补槽。
                val next = nextWaiting() ?: break
                if (!OfflineProxyGate.tryAcquire(next.id)) {
                    blockedByGate = true
                    break
                }
                markRunning(next.id, true)
                runningGroups[next.id] = next.groupKey()
                scheduler.execute {
                    try {
                        processTask(next)
                    } catch (th: Throwable) {
                        AppLog.e("echo-offline-task", th)
                        failTask(next, OfflineFailure.UNKNOWN)
                    } finally {
                        markRunning(next.id, false)
                        runningGroups.remove(next.id)
                        safeConcurrentIds.remove(next.id)
                        queueAt.remove(next.id)
                        // 先放闸再补槽：pump 里会重新 tryAcquire，顺序反了会把自己挡在门外；
                        // 用带 tag 释放，避免提前让出闸门后误放另一集持有的闸门
                        OfflineProxyGate.releaseTagged(next.id)
                        pump()
                        maybeStopService()
                    }
                }
            }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-task", th)
        } finally {
            pumping.set(false)
            if (blockedByConfig) {
                scheduleConfigRetryPump()
            } else if (blockedByGate) {
                // 闸门被占用：持有者收尾时会自己 pump 一次，正常情况下不必再安排。
                // 但下载线程若因异常挂住（连接卡死、finally 没跑到），队列会永久停摆，
                // 所以这里补一个低频巡检：只在占用过久时才真正介入。
                scheduleGateWatchdog()
            } else if (activeIds.size < MAX_CONCURRENT_SLOTS) {
                // 释放后再复核一次：若刚才「槽位已满 / 无任务」判断的瞬间有任务收尾，
                // 它的 pump() 会被 CAS 挡回去 ⇒ 这里延时补一次，避免槽位长期空着。
                ioScope.launch {
                    delay(RETRY_PUMP_DELAY_MS)
                    pump()
                }
            }
        }
    }

    /** 配置未就绪时按 [CONFIG_NOT_READY_DELAY_MS] 重排；用独立标志位去重，避免堆积多个协程。 */
    private fun scheduleConfigRetryPump() {
        if (!configRetryPending.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                delay(CONFIG_NOT_READY_DELAY_MS)
                configRetryPending.set(false)
                pump()
            } catch (th: Throwable) {
                configRetryPending.set(false)
            }
        }
    }

    /**
     * 闸门巡检：占用超过 [GATE_STUCK_MS] 就回收并记一条日志。
     *
     * 正常下载不会触发（单集收尾无论如何都会先 release）。存在的意义是兜住
     * 「下载线程卡死 / finally 没跑到」这类异常，否则整个离线队列会永久停在原地，
     * 用户看到的就是「一直等待中，怎么点都不动」。
     */
    private fun scheduleGateWatchdog() {
        if (!gateWatchdogPending.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                delay(GATE_STUCK_MS)
                val busy = OfflineProxyGate.busyMillis()
                if (busy >= GATE_STUCK_MS) {
                    AppLog.i("echo-offline-task: gate stuck " + busy + "ms holder=" +
                        OfflineProxyGate.currentHolder())
                    OfflineProxyGate.release()
                    pump()
                }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-task", th)
            } finally {
                gateWatchdogPending.set(false)
            }
        }
    }

    /**
     * 仅 Wi-Fi 模式下当前是流量 ⇒ 暂不启动新任务（已在跑的由网络回调去暂停）。
     *
     * 配置未就绪（进程刚起 / 正在切源）同样不开新任务：此时 `getSource()` 必为空，
     * 解析只会拿到一堆假失败。
     */
    private fun canStartNow(): Boolean {
        if (!OfflinePlayUrlResolver.isConfigReady()) return false
        return !OfflineNotice.wifiOnly() || OfflineNetwork.isWifiConnected(AppContextHolder.context())
    }

    /** 没有可跑的任务、也没有退避中的重试时让前台服务自停。 */
    private fun maybeStopService() {
        ioScope.launch {
            try {
                if (hasWork()) {
                    // 还有活（尤其「因网络暂停等 Wi-Fi」）却不在前台时，把服务重新拉起：
                    // NetworkCallback 挂在服务里，服务没活就等于没人监听网络（切回 Wi-Fi 不会自动续跑）。
                    if (!OfflineService.running) OfflineService.start(AppContextHolder.context())
                    return@launch
                }
                OfflineService.stop(AppContextHolder.context())
            } catch (th: Throwable) {
                AppLog.d("echo-offline-task", "stop service check failed")
            }
        }
    }

    private fun hasWork(): Boolean {
        val now = System.currentTimeMillis()
        if (activeIds.isNotEmpty()) return true
        if (retryAt.values.any { it > now }) return true
        // ⚠️ 不要为「因网络暂停的集」保活服务：前台服务在前台就必然在通知栏占一条常驻通知，
        // 表现为「切到流量暂停后，通知栏留着一条 AVBox 缓存通知」。网络监听在
        // [OfflineNetworkMonitor]（进程级），服务停掉也照样能收到切回 Wi-Fi 的事件。
        return try {
            runBlocking { AppGraph.offlineRepository.allEpisodes() }
                .any { it.status == OfflineEpisode.STATUS_WAITING }
        } catch (th: Throwable) {
            true
        }
    }

    /** 是否还有「因网络暂停、等 Wi-Fi 回来续跑」的集。 */
    fun hasNetworkPaused(): Boolean = networkPausedIds.isNotEmpty()

    private fun nextWaiting(): OfflineEpisode? {
        val all = try {
            runBlocking { AppGraph.offlineRepository.allEpisodes() }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-task", th)
            return null
        }
        return OfflineQueue.pickNext(
            candidates = all.filter { !cancelIds.contains(it.id) },
            activeIds = activeIds,
            queueAt = queueAt,
            retryAt = retryAt,
            now = System.currentTimeMillis(),
            busyGroups = busyGroupKeys(),
        )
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
        refreshGroupsSnapshot()
    }

    // ---------------------------------------------------------------- 通知分组快照

    private val _groupsSnapshot = MutableStateFlow<List<OfflineNotifyGroup>>(emptyList())

    /** 通知栏按剧集分组的快照（[OfflineService] 消费）。 */
    val groupsSnapshot: StateFlow<List<OfflineNotifyGroup>> = _groupsSnapshot.asStateFlow()

    /** 快照重算节流：进度回调很密，没必要每次都打库 */
    private val groupsRefreshAt = java.util.concurrent.atomic.AtomicLong(0L)

    private val groupsRefreshing = AtomicBoolean(false)

    private fun refreshGroupsSnapshot(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - groupsRefreshAt.get() < GROUPS_REFRESH_INTERVAL_MS) return
        if (!groupsRefreshing.compareAndSet(false, true)) return
        groupsRefreshAt.set(now)
        val liveNow = _live.value
        ioScope.launch {
            try {
                val all = AppGraph.offlineRepository.allEpisodes()
                val snapshot = buildGroups(all, liveNow)
                _groupsSnapshot.value = snapshot
            } catch (th: Throwable) {
                AppLog.d("echo-offline-task", "refresh groups failed")
            } finally {
                groupsRefreshing.set(false)
            }
        }
    }

    private fun buildGroups(
        all: List<OfflineEpisode>,
        live: Map<Int, OfflineLive>,
    ): List<OfflineNotifyGroup> = all.groupBy { it.groupKey() }
        .mapNotNull { (groupKey, episodes) ->
            if (episodes.isEmpty()) return@mapNotNull null
            val running = episodes.any {
                it.status == OfflineEpisode.STATUS_DOWNLOADING ||
                    it.status == OfflineEpisode.STATUS_RESOLVING
            }
            val waiting = episodes.any { it.status == OfflineEpisode.STATUS_WAITING }
            // 只保留"还在排队/下载"的剧：全部完成/暂停的剧不需要占通知栏
            if (!running && !waiting) return@mapNotNull null
            val runningEpisode = episodes.firstOrNull {
                it.status == OfflineEpisode.STATUS_DOWNLOADING ||
                    it.status == OfflineEpisode.STATUS_RESOLVING
            } ?: episodes.firstOrNull { it.status == OfflineEpisode.STATUS_WAITING }
            val first = episodes.first()
            var downloaded = 0L
            var total = 0L
            var speed = 0L
            for (episode in episodes) {
                val item = live[episode.id]
                downloaded += when {
                    episode.status == OfflineEpisode.STATUS_DONE -> episode.totalBytes
                    item != null && item.downloadedBytes > 0 -> item.downloadedBytes
                    else -> episode.downloadedBytes
                }
                val episodeTotal = when {
                    episode.status == OfflineEpisode.STATUS_DONE -> episode.totalBytes
                    item != null && item.totalBytes > 0 -> item.totalBytes
                    else -> episode.totalBytes
                }
                total += episodeTotal
                speed += item?.bytesPerSecond ?: 0L
            }
            OfflineNotifyGroup(
                groupKey = groupKey,
                title = first.vodName.orEmpty().ifEmpty { first.sourceKey.orEmpty() },
                doneCount = episodes.count { it.status == OfflineEpisode.STATUS_DONE },
                totalCount = episodes.size,
                downloadedBytes = downloaded,
                totalBytes = total,
                bytesPerSecond = speed,
                running = running,
                waiting = waiting,
                activeEpisodeName = runningEpisode?.episodeName.orEmpty(),
                // 通知的进度条只反映「当前这一集」：全局串行下同一时刻只有一集在跑，
                // 用整组聚合会让进度条与用户看到的当前集完全对不上。
                episodeDownloadedBytes = episodeProgressOf(runningEpisode, live),
                episodeTotalBytes = episodeTotalOf(runningEpisode, live),
                // 分片类任务用分片比例；其余（直链）返回 -1，通知走字节比例
                episodeFraction = episodeFractionOf(runningEpisode, live),
            )
        }
        .sortedBy { it.title }

    /** 当前集的已下载字节：优先取 live（实时），没有则退回库里最后一次落库值。 */
    private fun episodeProgressOf(episode: OfflineEpisode?, live: Map<Int, OfflineLive>): Long {
        if (episode == null) return 0L
        val item = live[episode.id]
        if (item != null && item.downloadedBytes > 0) return item.downloadedBytes
        return if (episode.downloadedBytes > 0) episode.downloadedBytes else 0L
    }

    /** 当前集的声明总长；0 表示未知（通知里用不确定进度条）。 */
    private fun episodeTotalOf(episode: OfflineEpisode?, live: Map<Int, OfflineLive>): Long {
        if (episode == null) return 0L
        val item = live[episode.id]
        if (item != null && item.totalBytes > 0) return item.totalBytes
        return if (episode.totalBytes > 0) episode.totalBytes else 0L
    }

    /**
     * 当前集的完成比例；**-1 表示该集没有可信的分片进度**，调用方应回退到字节比例。
     *
     * HLS 的 `totalBytes` 是「已完成分片长度之和」，与 `downloadedBytes` 同步增长，
     * 相除恒在 100% 附近 ⇒ 通知进度条一上来就快满、随后来回弹。只有分片计数才是真进度。
     */
    private fun episodeFractionOf(episode: OfflineEpisode?, live: Map<Int, OfflineLive>): Float {
        if (episode == null) return -1f
        val item = live[episode.id] ?: return -1f
        if (item.segmentsTotal <= 0) return -1f
        return item.fraction
    }

    private fun processTask(task: OfflineEpisode) {
        val id = task.id
        if (pauseIds.contains(id)) {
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
        // 集名里的体积提示先算好：有些源（夸父盘）给不出真实总长，进度条要靠它当分母。
        // 这里 task 已在手，不必查库；进度回调只读缓存。
        estimatedTotals[id] = OfflineStorage.estimateSizeFromName(task.episodeName)
        persist(task)
        postChanged()
        AppLog.i("echo-offline-task: resolve start id=" + id + " " + task.episodeName)

        // 1. 解析真实地址。
        //    本地代理地址（127.0.0.1/localhost）**每次都必须重解析**，不能复用历史结果：
        //    进程内 jar 起的那个代理只有一份「当前资源」游标，别的任务/播放可能已经把它切走，
        //    拿着旧地址去下载会静默拿到**别的内容**（真机症状：多集体积相同、前几集打不开）。
        val cachedUrl = task.resolvedUrl
        if (cachedUrl.isNullOrEmpty() || isSessionProxyUrl(cachedUrl)) {
            if (!cachedUrl.isNullOrEmpty()) task.resolvedUrl = null
            val resolved = OfflinePlayUrlResolver.resolve(task.sourceKey, task.flag, task.rawUrl)
            if (cancelIds.contains(id)) {
                runBlocking { removeEpisodeRow(task) }
                postChanged()
                return
            }
            if (pauseIds.contains(id)) {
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
        val directOrHostProxy = !isSessionProxyUrl(finalUrl) || HostProxyPort.isHostProxyUrl(finalUrl)
        if (directOrHostProxy) {
            safeConcurrentIds.add(id)
            if (OfflineProxyGate.releaseTagged(id)) {
                AppLog.i("echo-offline-task: gate released early id=" + id)
                pump()
            }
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
            pauseIds.contains(id) || cancelIds.contains(id)
        }
        // 先试分段并发：同集内多 Range 并发是安全的（跨集才串流），实测拼接后与
        // 串行逐字节一致。拿不到总长 / 资源太小 / 进度文件不可用时返回 null，
        // 回退到原有的单流路径。
        val segmented = OfflineSegmentedDownloader.download(
            task.resolvedUrl.orEmpty(),
            headers,
            target,
            abort,
            { bytes, total ->
                publishLive(id, OfflineLive(downloadedBytes = bytes, totalBytes = total))
            },
            OfflineHttp.Owner(task.groupKey(), id),
        )
        if (segmented != null && segmented.success) {
            val result = OfflineProgressiveDownloader.Result()
            result.success = true
            result.totalBytes = segmented.totalBytes
            result.localFilePath = target.absolutePath
            finishProgressive(task, dir, target, result)
            return
        }
        if (segmented != null && segmented.paused) {
            handleProgressivePause(task, target, segmented.totalBytes)
            return
        }
        if (segmented != null && segmented.failure != null) {
            // 分段路径自己判定失败：交给统一失败处理（会自动重试）。
            // ⚠️ 不能删产物与 segment-state —— 段是按偏移写的，文件里是**不连续**的碎片，
            // 但每一段的进度都精确记在 segment-state 里，重试时能逐段续上。删掉会把
            // 已经下好的几十 MB 全部作废（真机表现为「暂停→继续」进度回到 0）。
            // 只有进度文件本身不可用时该路径才会返回 failure，此时留着产物也无害：
            // 下一次会走 resetTarget 重新规划。
            failTask(task, segmented.failure ?: OfflineFailure.HTTP_FAILED)
            return
        }
        val result = OfflineProgressiveDownloader.download(
            task.resolvedUrl.orEmpty(),
            headers,
            target,
            abort,
            { bytes, total ->
                publishLive(id, OfflineLive(downloadedBytes = bytes, totalBytes = total))
            },
            OfflineHttp.Owner(task.groupKey(), id),
        )
        if (cancelIds.contains(id)) {
            runBlocking { removeEpisodeRow(task) }
            postChanged()
            return
        }
        if (result.paused || pauseIds.contains(id)) {
            handleProgressivePause(task, target, result.totalBytes)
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
        finishProgressive(task, dir, target, result)
    }

    /** 单流 / 分段共用的暂停收尾。 */
    private fun handleProgressivePause(task: OfflineEpisode, target: File, totalBytes: Long) {
        val id = task.id
        pauseIds.remove(id)
        task.status = OfflineEpisode.STATUS_PAUSED
        task.downloadedBytes = if (target.exists()) target.length() else 0
        // 总量未知（0）时保留库里原值：清成 0 会让「已下载 x / 总量」退化成「已下载 x」
        if (totalBytes > 0) task.totalBytes = totalBytes
        // 分母兜底：暂停后 UI 会回退读库，totalBytes 为 0 就只能显示不确定进度
        val liveTotal = _live.value[id]?.totalBytes ?: 0L
        if (liveTotal > task.totalBytes) task.totalBytes = liveTotal
        val estimate = estimatedTotals[id] ?: 0L
        if (task.totalBytes <= 0L && estimate > 0L) {
            task.totalBytes = maxOf(estimate, task.downloadedBytes)
        }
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
    }

    /**
     * 单流 / 分段共用的产物收尾：体积校验 → 去伪装 → 认容器 → 改名 → 串流检测 → 落库。
     */
    private fun finishProgressive(
        task: OfflineEpisode,
        dir: File,
        target: File,
        result: OfflineProgressiveDownloader.Result,
    ) {
        val id = task.id
        // 完整性校验：服务端声明了多少就必须落多少。
        // 实测那条进程内代理会回「Content-Range 声明 661MB，实际只发当前游标那一段」，
        // 若把这种半截产物当成功交出去，用户点开就是黑屏。这层校验挡的是「下载期间游标
        // 被播放/预加载改走」的场景 —— 那时落盘字节一定对不上声明。
        // 允许极小容差：部分 CDN 的末尾分片会有几十字节出入，但绝不会差出兆级。
        if (result.totalBytes > 0) {
            val actual = target.length()
            val drift = kotlin.math.abs(actual - result.totalBytes)
            if (drift > SIZE_TOLERANCE_BYTES) {
                AppLog.i("echo-offline-task: size mismatch id=" + id +
                    " declared=" + result.totalBytes + " actual=" + actual)
                target.delete()
                failTask(task, OfflineFailure.CONTENT_INVALID)
                return
            }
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
        // 串流检测：上游代理只有一份「当前资源」游标，下载途中被播放/预加载改走时，
        // 这一集落下的其实是**别的集**的内容。这类文件容器合法、体积也自洽，
        // 只能靠「与另一已完成的集内容相同」来识别。
        val duplicate = findDuplicateProduct(task, product)
        if (duplicate != null) {
            AppLog.i("echo-offline-task: duplicate content id=" + id +
                " size=" + product.length() +
                " headHash=" + headHash(product) +
                " sameAs=" + duplicate.id + " ep=" + duplicate.episodeIndex)
            product.delete()
            failTask(task, OfflineFailure.CONTENT_INVALID)
            return
        }
        AppLog.i("echo-offline-task: product id=" + id +
            " ep=" + task.episodeIndex +
            " size=" + product.length() +
            " container=" + container)
        task.localFilePath = product.absolutePath
        task.totalBytes = product.length()
        task.downloadedBytes = task.totalBytes
        // 分段下载的进度文件随产物一起作废：留着会让下次下载误用旧偏移
        File(dir, SEGMENT_STATE_FILE).delete()
        finishTask(task)
    }

    /**
     * 产物首段（前 64KB）的弱指纹，用于识别「两个集被喂了同一份内容」。
     *
     * 不用全长哈希：整集动辄几百 MB，为了比对读一遍太贵。
     * 首 64KB 足以区分不同剧集（视频首帧数据各不相同），也足以看出串流（完全相同）。
     */
    private fun headHash(file: File): String {
        return try {
            java.io.FileInputStream(file).use { input ->
                val buffer = ByteArray(64 * 1024)
                var read = 0
                while (read < buffer.size) {
                    val step = input.read(buffer, read, buffer.size - read)
                    if (step <= 0) break
                    read += step
                }
                if (read <= 0) return "empty"
                val digest = java.security.MessageDigest.getInstance("MD5")
                digest.update(buffer, 0, read)
                val bytes = digest.digest()
                val builder = StringBuilder(bytes.size * 2)
                for (byte in bytes) {
                    val value = byte.toInt() and 0xFF
                    if (value < 0x10) builder.append('0')
                    builder.append(Integer.toHexString(value))
                }
                builder.toString()
            }
        } catch (th: Throwable) {
            "err"
        }
    }

    /**
     * 本集产物是否与**任何已完成的一集**下成了同一份内容。
     *
     * 判据与取舍见 [OfflineDuplicateGuard]：字节数完全相等即认定为串流，
     * 保留先完成的那一集，后到的判无效（宁可牺牲一份，也不让用户拿两个坏文件去试）。
     *
     * ⚠️ 比较范围是**全库**而不只是同组：实测证明那条进程内代理的「当前资源」游标是
     * 进程级的，跨剧同样会互相污染（并发打不同剧的不同集，返回的 `Content-Range` 也一样）。
     * 只比同组会漏掉「A 剧第 3 集和 B 剧第 1 集落成同一份」这种跨组串流。
     */
    private fun findDuplicateProduct(task: OfflineEpisode, product: File): OfflineDuplicateGuard.Entry? {
        val size = product.length()
        if (size <= 0) return null
        val others = try {
            runBlocking { AppGraph.offlineRepository.allEpisodes() }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-task", th)
            return null
        }
        val entries = ArrayList<OfflineDuplicateGuard.Entry>(others.size)
        val ownHash = headHash(product)
        for (episode in others) {
            if (episode.status != OfflineEpisode.STATUS_DONE) continue
            if (episode.id == task.id) continue
            val bytes = episode.totalBytes
            if (bytes <= 0) continue
            // 体积不同直接跳过，避免为无关条目做磁盘读取
            if (bytes != size) continue
            val path = episode.localFilePath
            val otherHash = if (path.isNullOrEmpty()) "" else headHash(File(path))
            entries.add(
                OfflineDuplicateGuard.Entry(
                    id = episode.id,
                    groupKey = episode.groupKey(),
                    episodeIndex = episode.episodeIndex,
                    sizeBytes = bytes,
                    filePath = path,
                    finishedAt = episode.updateTime,
                    headHash = otherHash,
                )
            )
        }
        if (entries.isEmpty()) return null
        val current = OfflineDuplicateGuard.Entry(
            id = task.id,
            groupKey = task.groupKey(),
            episodeIndex = task.episodeIndex,
            sizeBytes = size,
            filePath = product.absolutePath,
            finishedAt = System.currentTimeMillis(),
            headHash = ownHash,
        )
        return OfflineDuplicateGuard.findEarlierDuplicate(current, entries)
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
            pauseIds.contains(id) || cancelIds.contains(id)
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
            OfflineHttp.Owner(task.groupKey(), id),
        )
        if (cancelIds.contains(id)) {
            runBlocking { removeEpisodeRow(task) }
            postChanged()
            return
        }
        if (result.paused || pauseIds.contains(id)) {
            pauseIds.remove(id)
            task.status = OfflineEpisode.STATUS_PAUSED
            task.downloadedBytes = OfflineStorage.dirSize(dir)
            // 分母也要落库：否则「继续」后 UI 回退读库时 totalBytes 为 0 ⇒ 只能显示不确定进度
            val liveTotal = _live.value[id]?.totalBytes ?: 0L
            if (liveTotal > task.totalBytes) task.totalBytes = liveTotal
            val estimate = estimatedTotals[id] ?: 0L
            if (task.totalBytes <= 0L && estimate > 0L) {
                task.totalBytes = maxOf(estimate, task.downloadedBytes)
            }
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
        lastPersistAt.remove(task.id)
        clearSpeed(task.id)
        _events.tryEmit(
            OfflineEvent.Done(
                episodeId = task.id,
                title = task.vodName.orEmpty(),
                episodeName = task.episodeName.orEmpty(),
            ),
        )
        postChanged()
    }

    private fun failTask(task: OfflineEpisode, failure: OfflineFailure) {
        // 环境未就绪（配置还没解析完）不算失败：直接退回等待并退避重排，不消耗自动重试额度。
        // 否则热启动那 1 秒内的几次「源不存在」会把 MAX_AUTO_RETRY 烧光，任务永久停在 FAILED。
        if (failure == OfflineFailure.CONFIG_NOT_READY) {
            val until = System.currentTimeMillis() + CONFIG_NOT_READY_DELAY_MS
            retryAt[task.id] = until
            task.status = OfflineEpisode.STATUS_WAITING
            task.errMsg = failure.name
            task.updateTime = System.currentTimeMillis()
            persist(task)
            postChanged()
            AppLog.i("echo-offline-task: wait config id=" + task.id)
            ioScope.launch {
                delay((until - System.currentTimeMillis()).coerceAtLeast(0L) + 200L)
                pump()
            }
            return
        }
        val retry = retryCounts[task.id] ?: 0
        if (retry < MAX_AUTO_RETRY) {
            retryCounts[task.id] = retry + 1
            val until = System.currentTimeMillis() + RETRY_DELAY_MS
            retryAt[task.id] = until
            task.status = OfflineEpisode.STATUS_WAITING
            task.errMsg = failure.name
            task.updateTime = System.currentTimeMillis()
            persist(task)
            postChanged()
            AppLog.i("echo-offline-task: " + "retry " + (retry + 1) + " failure=" + failure.name)
            // 退避期间槽位会被别的任务占走；到点必须自己补一次，否则任务会永久停在「等待中」
            ioScope.launch {
                delay((until - System.currentTimeMillis()).coerceAtLeast(0L) + 200L)
                pump()
            }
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
        lastPersistAt.remove(task.id)
        clearSpeed(task.id)
        _events.tryEmit(OfflineEvent.Failed(task.id, failure))
        postChanged()
    }

    private fun clearSpeed(id: Int) {
        speedSamples.remove(id)
        lastSpeeds.remove(id)
    }

    private fun publishLive(id: Int, value: OfflineLive) {
        val measured = withSpeed(id, normalizeTotal(id, value))
        _live.update { it + (id to measured) }
        persistLiveBytes(id, measured)
        ensureSpeedTicker(id)
        // 通知里的「已缓存 x/y 集 + 速度」也要跟着走（内部有节流）
        refreshGroupsSnapshot()
    }

    /**
     * 真实总长拿不到时，用**集名里的体积提示**兜底当分母。
     *
     * 真机现场（夸父盘）：`Content-Range` 只有 `bytes 0`、`Content-Length` 为 -1，
     * 于是 `totalBytes` 恒为 0 ⇒ [OfflineLive.fraction] 永远算 0 ⇒ 进度条全程没有
     * 百分比、也没法显示「已下载 / 总大小」。
     *
     * 只读 [estimatedTotals]（任务启动时已算好），**不在进度回调里查库**：这个函数
     * 跑在下载线程上，`runBlocking` 查库会卡住整个下载循环。只在 `totalBytes <= 0`
     * 时介入，不覆盖真实值；估算值小于已下载时放大到已下载（避免 >100%）。
     */
    private fun normalizeTotal(id: Int, value: OfflineLive): OfflineLive {
        if (value.totalBytes > 0L) return value
        val estimate = estimatedTotals[id] ?: return value
        if (estimate <= 0L) return value
        return value.copy(totalBytes = maxOf(estimate, value.downloadedBytes))
    }

    /** 集名体积提示（按集 id 预先算好，供 [normalizeTotal] 用）。 */
    private val estimatedTotals = java.util.concurrent.ConcurrentHashMap<Int, Long>()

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
        if (previous == null) {
            speedSamples[id] = SpeedSample(now, value.downloadedBytes)
            return value.copy(bytesPerSecond = 0)
        }
        val elapsed = now - previous.atMs
        if (elapsed < SPEED_MIN_INTERVAL_MS) {
            // 间隔太短会把抖动放大，保留上一拍的估算值。
            // ⚠️ 此时**不能覆盖采样基准**：HLS 并发 24 时进度回调远密于 400ms，
            // 若每次都把 speedSamples 刷成最新时间，间隔永远 < 400ms ⇒ lastSpeeds
            // 永远是 0，界面一直显示不出网速（1s 的定时补算也会因同样原因 continue）。
            return value.copy(bytesPerSecond = lastSpeeds[id] ?: 0)
        }
        val delta = value.downloadedBytes - previous.bytes
        val speed = if (delta <= 0) (lastSpeeds[id] ?: 0L) else (delta * 1000L / elapsed)
        speedSamples[id] = SpeedSample(now, value.downloadedBytes)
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
        val previous = lastPersistAt[id] ?: 0L
        if (now - previous < LIVE_PERSIST_INTERVAL_MS) return
        lastPersistAt[id] = now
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

    // i18n: keep —— 落盘文件名前缀
    private const val SOURCE_FILE_PREFIX = "source."

    /** 分段下载的进度旁路文件名（与 [OfflineSegmentedDownloader] 保持一致）。 */
    private const val SEGMENT_STATE_FILE = "segment-state"

    // i18n: keep —— 下载中的临时扩展名（完成后按真实容器改名）
    private const val DOWNLOADING_EXT = "bin"

    // i18n: keep —— 旧版本「合成 MP4」产物的文件名（只为清理）
    private const val LEGACY_MERGED_FILE = "index.mp4"

    // i18n: keep
    private val LEGACY_CONCAT_FILES = listOf("concat.mp4", "concat.ts")

    /** 播放内核（media3 平台解封装+内置解码）确实能播的容器；其余下载成功也标失败。 */
    private val PLAYABLE_CONTAINERS = setOf("mp4", "ts", "mkv", "flv", "ogg", "flac", "mp3", "aac", "wav")
}
