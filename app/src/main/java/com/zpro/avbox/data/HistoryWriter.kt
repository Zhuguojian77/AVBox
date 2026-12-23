package com.zpro.avbox.data

import com.zpro.avbox.event.UiChange
import com.zpro.avbox.event.UiEvents

import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.KVKeys
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking

object HistoryWriter {

    private val writer: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "vod-history-writer") }
    }

    fun write(sourceKey: String, info: VodInfo) {
        writer.execute { writeNow(sourceKey, info) }
    }

    /**
     * 只在已有历史行时更新，不会新建记录。
     *
     * 详情页上有些偏好（例如倒序）挂在历史行里，但用户没播过这部剧时不该因此凭空生成一条历史。
     */
    fun writeIfExists(sourceKey: String, info: VodInfo) {
        writer.execute {
            val vodId = info.id.orEmpty()
            if (vodId.isEmpty()) return@execute
            val existing = try {
                runBlocking { AppGraph.historyRepository.getVodInfo(sourceKey, vodId) }
            } catch (th: Throwable) {
                AppLog.e("HistoryWriter", "echo-history lookup failed: " + th, th)
                return@execute
            }
            if (existing == null) return@execute
            writeNow(sourceKey, info)
        }
    }

    /**
     * 从**缓存入口**开始播放时写入。
     *
     * 「一部剧一条历史」之后与 [write] 落的是同一行，区别只在 `origin`（表达「最近一次从哪个入口播的」），
     * 历史入口据此决定选集列表默认模式与首次提示。
     */
    fun writeOffline(sourceKey: String, info: VodInfo) {
        writer.execute { writeNow(sourceKey, info.copy(offlineRecord = true)) }
    }

    /**
     * 按入口写入：同一行，只决定 `origin`。
     *
     * 统一播放页没有「详情页 commitVodInfo」那一步，靠这个入口表达「这次是从哪个入口进来的」。
     */
    fun writeEntry(sourceKey: String, info: VodInfo, cacheEntry: Boolean) {
        write(sourceKey, if (cacheEntry) info.copy(offlineRecord = true) else info.copy(offlineRecord = false))
    }

    fun touch(sourceKey: String?, info: VodInfo?) {
        val vod = info ?: return
        val vodId = vod.id?.takeIf { it.isNotEmpty() }
        val key = resolveWriteKey(sourceKey, vod)
        if (vodId == null || key.isEmpty()) {
            AppLog.i("echo-history touch skipped key=" + key + " id=" + vod.id)
            return
        }
        writer.execute { touchNow(key, vodId, originOf(vod)) }
    }

    internal fun resolveWriteKey(sourceKey: String?, info: VodInfo): String =
        sourceKey?.takeIf { it.isNotEmpty() } ?: info.sourceKey.orEmpty()

    /** 记录的**入口**维度（在线入口 / 缓存入口）。不是唯一键的一部分，同一部剧始终只有一行。 */
    internal fun originOf(info: VodInfo): Int =
        if (info.offlineRecord) VodRecord.ORIGIN_OFFLINE else VodRecord.ORIGIN_ONLINE

    private fun touchNow(sourceKey: String, vodId: String, origin: Int) {
        val updated = try {
            runBlocking { AppGraph.historyRepository.touchVodRecord(sourceKey, vodId, origin) }
        } catch (th: Throwable) {
            AppLog.e("HistoryWriter", "echo-history touch failed: " + th, th)
            return
        }
        if (!updated) {
            AppLog.i("echo-history touch no-row key=" + sourceKey + "|" + vodId)
            return
        }
        AppLog.i("echo-history touch key=" + sourceKey + "|" + vodId)
        UiEvents.post(UiChange.HistoryChanged)
    }

    private fun writeNow(sourceKey: String, info: VodInfo) {
        try {
            runBlocking {
                AppGraph.historyRepository.insertVodRecord(sourceKey, displayOf(info), originOf(info))
            }
        } catch (th: Throwable) {
            AppLog.e("HistoryWriter", "echo-history insert failed: " + th, th)
            return
        }
        UiEvents.post(UiChange.HistoryChanged)
    }

    /**
     * 落库前把**展示名**换成当时的样子，同时把站点原始全名另存到 `playNoteRaw`。
     *
     * 历史卡片的副标题是 `playNote`，用户要求「记录这条时播放时是啥就显示啥」：
     * - 净化开关开着 → `playNote` 存净化名（`S04E02[351MB]`）；
     * - 关掉 → 存站点原名。
     * 之后切换开关**不会**回改已存记录，只有下一次播放写入才带新口径。
     *
     * ⚠️ 但续播匹配必须用**原始全名**（`playNoteRaw`）：`resolveHistoryResume`
     * 要与源站 `seriesMap` 的全名做精确 / 包含比对，净化名永远匹配不上，
     * 会退化成只能按集号（`第4季` 与 `第02集` 里季号还可能被误读）。
     */
    private fun displayOf(info: VodInfo): VodInfo {
        val note = info.playNote
        if (note.isEmpty()) return info
        // 原始全名单独留一份（净化名只用于展示）。旧记录 `playNoteRaw` 为空时按 `playNote` 兜底。
        val raw = info.playNoteRaw.ifEmpty { note }
        if (!KV.get(KVKeys.EPISODE_NAME_CLEAN, KVKeys.EPISODE_NAME_CLEAN_DEFAULT)) {
            return info.copy(playNote = note, playNoteRaw = raw)
        }
        val cleaned = run {
            val line = info.seriesMap?.get(info.playFlag)
            val names = line?.map { it.name }
            // 正常按当前集下标取上下文；下标与集名错位时按原始集名找回位置。
            val index = line?.indexOfFirst { it.name == raw }?.takeIf { it >= 0 } ?: info.playIndex
            EpisodeNameCleaner.clean(note, names, index)
        }
        return info.copy(playNote = cleaned, playNoteRaw = raw)
    }
}
