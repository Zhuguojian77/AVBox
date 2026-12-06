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

    /** 离线缓存播放的记录：与在线记录并列存在，历史列表据此跳本地播放页。 */
    fun writeOffline(sourceKey: String, info: VodInfo) {
        writer.execute { writeNow(sourceKey, info.copy(offlineRecord = true)) }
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

    /** 记录的来源维度（在线 / 离线缓存）。 */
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
