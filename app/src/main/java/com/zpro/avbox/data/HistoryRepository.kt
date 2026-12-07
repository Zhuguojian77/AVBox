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

interface HistoryRepository {

    suspend fun getVodInfo(sourceKey: String, vodId: String): VodInfo?

    /**
     * 离线缓存播放记录（origin = OFFLINE）。
     *
     * 离线播放页每次进入都会重建 VodInfo，需要靠这条记录回显片头/片尾等播放参数；
     * 与 [getVodInfo] 分开，避免在线详情把它当成可继续播放的在线记录。
     */
    suspend fun getOfflineVodInfo(sourceKey: String, vodId: String): VodInfo?

    fun observeVodRecords(cid: String?, limit: Int): Flow<List<VodInfo>>

    suspend fun sweepDuplicates()

    suspend fun insertVodRecord(sourceKey: String, vodInfo: VodInfo, origin: Int)

    suspend fun touchVodRecord(sourceKey: String, vodId: String, origin: Int): Boolean

    suspend fun deleteVodRecord(sourceKey: String?, vodInfo: VodInfo)

    suspend fun deleteVodRecordAll()
}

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
        // 详情页要的是可继续播放的在线信息，只取在线记录
        val record = records().getVodRecord(
            CurrentSubscription.cid(),
            sourceKey,
            vodId,
            VodRecord.ORIGIN_ONLINE,
        )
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

    override suspend fun getOfflineVodInfo(sourceKey: String, vodId: String): VodInfo? {
        val record = records().getVodRecord(
            CurrentSubscription.cid(),
            sourceKey,
            vodId,
            VodRecord.ORIGIN_OFFLINE,
        ) ?: return null
        try {
            val json = record.dataJson
            if (json.isNullOrEmpty()) return null
            val vodInfo = vodInfoGson().fromJson<VodInfo>(json, vodInfoType()) ?: return null
            if (vodInfo.name == null) return null
            return vodInfo.copy(offlineRecord = true)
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
        // 只在同一来源内部去重：在线与离线是同名不同记录，跨来源合并会把离线记录删掉
        val all = dao.getAll(cid, Int.MAX_VALUE).mapNotNull { parseRecord(it) }
        if (all.isEmpty()) return
        val (_, dropped) = HistoryMerge.dedupe(all.filter { !it.offlineRecord }) { it.name }
        if (dropped.isEmpty()) return
        dropped.forEach { info ->
            val origin = if (info.offlineRecord) VodRecord.ORIGIN_OFFLINE else VodRecord.ORIGIN_ONLINE
            dao.getVodRecord(cid, info.sourceKey, info.id, origin)?.let { dao.delete(it) }
        }
    }

    override suspend fun insertVodRecord(sourceKey: String, vodInfo: VodInfo, origin: Int) {
        if (HistoryHelper.isIncognito()) return
        val cid = CurrentSubscription.cid()
        val dao = records()
        val record = dao.getVodRecord(cid, sourceKey, vodInfo.id, origin) ?: VodRecord()
        record.cid = cid
        record.sourceKey = sourceKey
        record.vodId = vodInfo.id
        record.updateTime = System.currentTimeMillis()
        record.dataJson = vodInfoGson().toJson(vodInfo)
        record.origin = origin
        dao.insert(record)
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
            origin,
            System.currentTimeMillis(),
        ) > 0
    }

    override suspend fun deleteVodRecord(sourceKey: String?, vodInfo: VodInfo) {
        val dao = records()
        val origin = if (vodInfo.offlineRecord) VodRecord.ORIGIN_OFFLINE else VodRecord.ORIGIN_ONLINE
        val record = dao.getVodRecord(CurrentSubscription.cid(), sourceKey, vodInfo.id, origin)
        if (record != null) {
            dao.delete(record)
        }
    }

    override suspend fun deleteVodRecordAll() {
        records().deleteAll(CurrentSubscription.cid())
    }
}
