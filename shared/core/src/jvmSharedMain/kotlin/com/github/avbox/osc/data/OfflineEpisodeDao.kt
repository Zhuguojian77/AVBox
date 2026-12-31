package com.github.avbox.osc.data

import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface OfflineEpisodeDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(episode: OfflineEpisode): Long

    @Update
    suspend fun update(episode: OfflineEpisode): Int

    @Delete
    suspend fun delete(episode: OfflineEpisode): Int

    @Query("select * from offlineEpisode order by updateTime desc")
    fun observeAll(): Flow<List<OfflineEpisode>>

    @Query("select * from offlineEpisode order by updateTime desc")
    suspend fun getAll(): List<OfflineEpisode>

    @Query("select * from offlineEpisode where id = :id")
    suspend fun get(id: Int): OfflineEpisode?

    @Query("select * from offlineEpisode where `sourceKey`=:sourceKey and `vodId`=:vodId and `flag`=:flag order by episodeIndex asc")
    fun observeByGroup(sourceKey: String?, vodId: String?, flag: String?): Flow<List<OfflineEpisode>>

    @Query("select * from offlineEpisode where ifnull(`sourceKey`, '') || '|' || ifnull(`vodId`, '') || '|' || ifnull(`flag`, '') = :groupKey order by episodeIndex asc")
    fun observeByGroupKey(groupKey: String): Flow<List<OfflineEpisode>>

    @Query("select * from offlineEpisode where ifnull(`sourceKey`, '') || '|' || ifnull(`vodId`, '') || '|' || ifnull(`flag`, '') = :groupKey order by episodeIndex asc")
    suspend fun getByGroupKey(groupKey: String): List<OfflineEpisode>

    @Query("select * from offlineEpisode where `sourceKey`=:sourceKey and `vodId`=:vodId and `flag`=:flag order by episodeIndex asc")
    suspend fun getByGroup(sourceKey: String?, vodId: String?, flag: String?): List<OfflineEpisode>

    @Query("select * from offlineEpisode where `sourceKey`=:sourceKey and `vodId`=:vodId and `flag`=:flag and episodeIndex = :episodeIndex limit 1")
    suspend fun getByEpisode(sourceKey: String?, vodId: String?, flag: String?, episodeIndex: Int): OfflineEpisode?

    @Query("select * from offlineEpisode where status = 4 and localFilePath is not null")
    suspend fun getCompleted(): List<OfflineEpisode>

    @Query("select count(*) from offlineEpisode where `sourceKey`=:sourceKey and `vodId`=:vodId and `flag`=:flag")
    suspend fun countByGroup(sourceKey: String?, vodId: String?, flag: String?): Int

    @Query("delete from offlineEpisode where `sourceKey`=:sourceKey and `vodId`=:vodId and `flag`=:flag")
    suspend fun deleteByGroup(sourceKey: String?, vodId: String?, flag: String?): Int

    @Query("delete from offlineEpisode where id = :id")
    suspend fun deleteById(id: Int): Int

    @Query("delete from offlineEpisode")
    suspend fun deleteAll()
}
