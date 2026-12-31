package com.zpro.avbox.data

import android.text.TextUtils
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.util.KVKeys
import com.zpro.avbox.util.HistoryHelper
import com.zpro.avbox.util.HistoryMerge
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.AppLog
import com.google.gson.ExclusionStrategy
import com.google.gson.FieldAttributes
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import java.lang.reflect.Type
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 播放历史。**一部剧只有一条记录**（键 = `sourceKey + vodId`），不区分在线 / 离线。
 *
 * `origin` 列保留下来只表达「最近一次是从哪个入口播的」（0 = 在线入口，1 = 缓存入口），
 * 供历史入口决定选集列表默认模式与首次提示；它不再是唯一键的一部分。
 */
interface HistoryRepository {

    /**
     * 取某部剧的历史记录。
     *
     * 返回值的 `offlineRecord` 表示「上次是从缓存入口播的」。调用方不要用它区分在线/离线数据源
     * —— 播放取流统一由 `OfflinePlayback.cachedFileFor` 判定（见 `PlaybackStarter.play()`）。
     */
    suspend fun getVodInfo(sourceKey: String, vodId: String): VodInfo?

    fun observeVodRecords(cid: String?, limit: Int): Flow<List<VodInfo>>

    suspend fun sweepDuplicates()

    /** 存量清理：同剧多行合并为一行（升级后首次进入历史页时执行一次）。 */
    suspend fun collapseDuplicates()

    suspend fun insertVodRecord(sourceKey: String, vodInfo: VodInfo, origin: Int)

    suspend fun touchVodRecord(sourceKey: String, vodId: String, origin: Int): Boolean

    suspend fun deleteVodRecord(sourceKey: String?, vodInfo: VodInfo)

    suspend fun deleteVodRecordAll()

    suspend fun getVodRecordRefs(cid: String?): List<HistoryRecordRef>
}

data class HistoryRecordRef(val sourceKey: String?, val vodId: String?)

internal class RoomHistoryRepository(
    private val records: () -> VodRecordDao,
) : HistoryRepository {

    private val vodInfoStrategy: ExclusionStrategy = object : ExclusionStrategy {
        override fun shouldSkipField(field: FieldAttributes): Boolean {
            if (field.declaringClass == VodInfo::class.java && field.name == "seriesFlags") {
                return true
            }
            if (field.declaringClass == VodInfo::class.java && field.name == "seriesMap") {
                return true
            }
            if (field.declaringClass == VodInfo::class.java && field.name == "updateTime") {
                return true
            }
            return false
        }

        override fun shouldSkipClass(clazz: Class<*>): Boolean = false
    }

    private fun vodInfoGson(): Gson =
        GsonBuilder().addSerializationExclusionStrategy(vodInfoStrategy).create()

    private fun vodInfoType(): Type = object : TypeToken<VodInfo>() {}.type

    override suspend fun getVodInfo(sourceKey: String, vodId: String): VodInfo? {
        val record = records().getVodRecord(CurrentSubscription.cid(), sourceKey, vodId)
        try {
            if (record != null && record.dataJson != null && !TextUtils.isEmpty(record.dataJson)) {
                val vodInfo = vodInfoGson().fromJson<VodInfo>(record.dataJson, vodInfoType())
                if (vodInfo.name == null) return null
                return vodInfo.copy(offlineRecord = record.origin == VodRecord.ORIGIN_OFFLINE)
            }
        } catch (e: Exception) {
            AppLog.e("RoomHistoryRepository", e)
        }
        return null
    }

    override fun observeVodRecords(cid: String?, limit: Int): Flow<List<VodInfo>> =
        records().observeAll(cid).map { recordList ->
            recordList.take(limit).mapNotNull { parseRecord(it) }
        }

    private fun parseRecord(record: VodRecord): VodInfo? {
        try {
            if (record.dataJson != null && !TextUtils.isEmpty(record.dataJson)) {
                val parsed = vodInfoGson().fromJson<VodInfo>(record.dataJson, vodInfoType())
                if (parsed.name != null) {
                    return parsed.copy(
                        sourceKey = record.sourceKey,
                        updateTime = record.updateTime,
                        offlineRecord = record.origin == VodRecord.ORIGIN_OFFLINE,
                    )
                }
            }
        } catch (e: Exception) {
            AppLog.e("RoomHistoryRepository", e)
        }
        return null
    }

    override suspend fun sweepDuplicates() {
        if (!HistoryMerge.isEnabled()) return
        val dao = records()
        val cid = CurrentSubscription.cid()
        val all = dao.getAll(cid, Int.MAX_VALUE).mapNotNull { parseRecord(it) }
        if (all.isEmpty()) return
        val (_, dropped) = HistoryMerge.dedupe(all) { it.name }
        if (dropped.isEmpty()) return
        dropped.forEach { info ->
            dao.getVodRecord(cid, info.sourceKey, info.id)?.let { dao.delete(it) }
        }
    }

    override suspend fun collapseDuplicates() {
        val dao = records()
        val all = dao.getAll(CurrentSubscription.cid(), Int.MAX_VALUE)
        if (all.size <= 1) return
        val obsolete = HistoryDedupePlan.pickObsolete(all)
        if (obsolete.isEmpty()) return
        obsolete.forEach { dao.delete(it) }
        AppLog.i("echo-history collapse removed=" + obsolete.size)
    }

    override suspend fun insertVodRecord(sourceKey: String, vodInfo: VodInfo, origin: Int) {
        if (HistoryHelper.isIncognito()) return
        val cid = CurrentSubscription.cid()
        val dao = records()
        val record = dao.getVodRecord(cid, sourceKey, vodInfo.id) ?: VodRecord()
        record.cid = cid
        record.sourceKey = sourceKey
        record.vodId = vodInfo.id
        record.updateTime = System.currentTimeMillis()
        record.dataJson = vodInfoGson().toJson(vodInfo)
        record.origin = origin
        val rowId = dao.insert(record).toInt()
        // 存量双行：本次只更新了其中一行，另一行（另一个 origin）还在。
        // 顺手清掉，保证「同一部剧一条记录」不会被旧数据破功。
        if (rowId > 0) dao.deleteByContentExcept(cid, sourceKey, vodInfo.id, rowId)
        val hisNum = HistoryHelper.getHisNum(KV.get(KVKeys.HISTORY_NUM, 0))
        if (dao.getCount(cid) > hisNum) {
            dao.reserver(cid, hisNum)
        }
    }

    override suspend fun touchVodRecord(sourceKey: String, vodId: String, origin: Int): Boolean {
        if (HistoryHelper.isIncognito()) return false
        return records().touch(
            CurrentSubscription.cid(),
            sourceKey,
            vodId,
            System.currentTimeMillis(),
        ) > 0
    }

    override suspend fun deleteVodRecord(sourceKey: String?, vodInfo: VodInfo) {
        records().deleteByContent(CurrentSubscription.cid(), sourceKey, vodInfo.id)
    }

    override suspend fun deleteVodRecordAll() {
        records().deleteAll(CurrentSubscription.cid())
    }

    override suspend fun getVodRecordRefs(cid: String?): List<HistoryRecordRef> =
        records().getAll(cid, Int.MAX_VALUE).map { HistoryRecordRef(it.sourceKey, it.vodId) }
}
