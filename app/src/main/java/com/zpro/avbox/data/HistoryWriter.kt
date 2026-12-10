package com.zpro.avbox.data

import com.zpro.avbox.event.UiChange
import com.zpro.avbox.event.UiEvents

import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.util.AppLog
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
                AppGraph.historyRepository.insertVodRecord(sourceKey, info, originOf(info))
            }
        } catch (th: Throwable) {
            AppLog.e("HistoryWriter", "echo-history insert failed: " + th, th)
            return
        }
        UiEvents.post(UiChange.HistoryChanged)
    }
}
