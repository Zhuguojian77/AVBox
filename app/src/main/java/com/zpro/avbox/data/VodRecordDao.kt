package com.zpro.avbox.data

import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface VodRecordDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: VodRecord): Long

    @Query("select * from vodRecord where `cid`=:cid order by updateTime desc, id desc limit :size")
    suspend fun getAll(cid: String?, size: Int): List<VodRecord>

    @Query("select * from vodRecord where `cid`=:cid order by updateTime desc, id desc")
    fun observeAll(cid: String?): Flow<List<VodRecord>>

    /**
     * 按「剧集」维度取记录（不再区分在线/离线）。
     *
     * 同剧只应有一行；`order by ... limit 1` 是为了兼容升级前遗留的双行数据
     * （存量清理见 [HistoryRepository.collapseDuplicates]），取最近看的那条。
     */
    @Query(
        "select * from vodRecord where `cid`=:cid and `sourceKey`=:sourceKey and `vodId`=:vodId " +
            "order by updateTime desc, id desc limit 1",
    )
    suspend fun getVodRecord(cid: String?, sourceKey: String?, vodId: String?): VodRecord?

    @Query("update vodRecord set updateTime=:updateTime where `cid`=:cid and `sourceKey`=:sourceKey and `vodId`=:vodId")
    suspend fun touch(cid: String?, sourceKey: String?, vodId: String?, updateTime: Long): Int

    @Delete
    suspend fun delete(record: VodRecord): Int

    @Query("DELETE FROM vodRecord where `cid`=:cid and `sourceKey`=:sourceKey and `vodId`=:vodId")
    suspend fun deleteByContent(cid: String?, sourceKey: String?, vodId: String?): Int

    /** 清掉同剧的其它行（升级前遗留的「在线 + 离线」双行），保留刚写入的那一条。 */
    @Query("DELETE FROM vodRecord where `cid`=:cid and `sourceKey`=:sourceKey and `vodId`=:vodId and id<>:keepId")
    suspend fun deleteByContentExcept(cid: String?, sourceKey: String?, vodId: String?, keepId: Int): Int

    @Query("select count(*) from vodRecord where `cid`=:cid")
    suspend fun getCount(cid: String?): Int

    @Query("DELETE FROM vodRecord where `cid`=:cid")
    suspend fun deleteAll(cid: String?)

    @Query("DELETE FROM vodRecord where `cid`=:cid and id NOT IN (SELECT id FROM vodRecord WHERE `cid`=:cid ORDER BY updateTime desc, id desc LIMIT :size)")
    suspend fun reserver(cid: String?, size: Int): Int
}
