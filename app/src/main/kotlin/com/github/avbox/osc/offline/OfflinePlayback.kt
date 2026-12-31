package com.github.avbox.osc.offline

import android.text.TextUtils
import com.github.avbox.osc.data.AppGraph
import com.github.avbox.osc.data.OfflineEpisode
import com.github.avbox.osc.util.AppLog
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * 已缓存集的进程级只读索引。
 *
 * 播放链路（可能在主线程）会高频查「这一集有没有本地文件」，不能每次都碰数据库/磁盘：
 * 这里用仓库 Flow 在后台维护一份不可变快照，读取只做一次哈希查找。
 */
object OfflinePlayback {

    private data class Snapshot(
        val byEpisode: Map<String, String> = emptyMap(),
        /** 按「集名」索引：倒序 / 跨线路时下标不可信，只有集名能唯一对齐。 */
        val byName: Map<String, String> = emptyMap(),
    )

    private val snapshot = AtomicReference(Snapshot())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var observing = false

    private var refreshJob: Job? = null

    private fun episodeKey(sourceKey: String?, vodId: String?, flag: String?, episodeIndex: Int): String =
        (sourceKey ?: "") + "|" + (vodId ?: "") + "|" + (flag ?: "") + "|" + episodeIndex

    private fun nameKey(sourceKey: String?, vodId: String?, flag: String?, name: String?): String =
        (sourceKey ?: "") + "|" + (vodId ?: "") + "|" + (flag ?: "") + "|" + (name ?: "").trim()

    /** 开始观察（幂等，App 启动时调一次即可）。 */
    fun startObserving() {
        if (observing) return
        observing = true
        scope.launch {
            try {
                AppGraph.offlineRepository.observeGroups().collect { refresh() }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-play", th)
            }
        }
    }

    /** 从数据库全量刷新快照（订阅之外的强制刷新点）。串行化，避免高频事件并发打库。 */
    fun refresh() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            try {
                val map = HashMap<String, String>()
                val byName = HashMap<String, String>()
                for (episode in AppGraph.offlineRepository.completedEpisodes()) {
                    val path = episode.localFilePath
                    if (path.isNullOrEmpty()) continue
                    if (!File(path).exists()) continue
                    map[episodeKey(episode.sourceKey, episode.vodId, episode.flag, episode.episodeIndex)] = path
                    val name = episode.episodeName
                    if (!name.isNullOrEmpty()) {
                        byName[nameKey(episode.sourceKey, episode.vodId, episode.flag, name)] = path
                    }
                }
                snapshot.set(Snapshot(map, byName))
            } catch (th: Throwable) {
                AppLog.e("echo-offline-play", th)
            }
        }
    }

    /** 该集是否已缓存完成；命中时返回本地文件绝对路径。 */
    fun cachedFileFor(sourceKey: String?, vodId: String?, flag: String?, episodeIndex: Int): String? {
        if (TextUtils.isEmpty(vodId)) return null
        return snapshot.get().byEpisode[episodeKey(sourceKey, vodId, flag, episodeIndex)]
    }

    /**
     * 按**集名**查缓存文件。
     *
     * 用户开「倒序」时 `playIndex` 是倒序后的下标，而缓存条目的 `episodeIndex` 是源站顺序；
     * 只按下标查会漏掉本集、退回在线播放。集名是两边唯一稳定的对齐依据。
     */
    fun cachedFileForName(sourceKey: String?, vodId: String?, flag: String?, name: String?): String? {
        if (TextUtils.isEmpty(vodId) || name.isNullOrEmpty()) return null
        return snapshot.get().byName[nameKey(sourceKey, vodId, flag, name)]
    }

    /** 是否本地路径（绝对路径 / `file://`），用于跳过 M3U8 净化与代理。 */
    fun isLocalPath(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        if (path.startsWith("file://")) return true
        if (path.contains("://")) return false
        return path.startsWith("/") || path.length > 2 && path[1] == ':'
    }

    /** 把本地路径统一成可播放的 URI（`file:///` 形式，中文/空格需转义）。 */
    fun toPlayableUri(path: String): String {
        if (path.startsWith("file://")) return path
        if (!isLocalPath(path)) return path
        val normalized = path.replace('\\', '/')
        val encoded = normalizeFileUri(normalized)
        return encoded
    }

    /**
     * 逐字节百分号编码：只保留 ASCII 里的 `/` 与 unreserved 字符。
     *
     * 判据必须按**字节值**而不是 `Char` 语义：`0xE7.toChar()` 是 `ç`，
     * `Char.isLetterOrDigit()` 对它返回 true，于是中文 UTF-8 的前导字节被原样写进 URI、
     * 后续字节才编码，拼出 `ç%8C%AB` 这种混合体 —— 播放器按 UTF-8 解码后路径错位、`ENOENT`。
     */
    private fun normalizeFileUri(path: String): String {
        val builder = StringBuilder("file://")
        if (!path.startsWith("/")) builder.append('/')
        val bytes = path.toByteArray(Charsets.UTF_8)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            val keep = value == '/'.code || value == '-'.code || value == '_'.code ||
                value == '.'.code || value == '~'.code || value == ':'.code || value == '%'.code ||
                value >= '0'.code && value <= '9'.code ||
                value >= 'a'.code && value <= 'z'.code ||
                value >= 'A'.code && value <= 'Z'.code
            if (keep) {
                builder.append(value.toChar())
            } else {
                builder.append('%')
                builder.append(HEX[(value shr 4) and 0x0F])
                builder.append(HEX[value and 0x0F])
            }
        }
        return builder.toString()
    }

    private val HEX = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'A', 'B', 'C', 'D', 'E', 'F')

    /**
     * 由一组的已完成集构造离线播放列表。
     *
     * 顺序跟随用户在缓存集数页拖拽出的自定义顺序（没拖过就按集号正序）——
     * 列表看到什么顺序，连播就是什么顺序。
     */
    fun doneEpisodes(episodes: List<OfflineEpisode>): List<OfflineEpisode> {
        val playable = episodes.filter { it.status == OfflineEpisode.STATUS_DONE }
            .filter { !it.localFilePath.isNullOrEmpty() }
            .filter { File(it.localFilePath.orEmpty()).exists() }
        val groupKey = episodes.firstOrNull()?.groupKey()
        return OfflineEpisodeOrder.apply(playable, groupKey?.let(OfflineEpisodeOrder::load))
    }
}
