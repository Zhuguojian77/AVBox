package com.github.avbox.osc.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface OfflineRepository {

    fun observeAllEpisodes(): Flow<List<OfflineEpisode>>

    fun observeGroups(): Flow<List<OfflineGroup>>

    fun observeEpisodes(groupKey: String): Flow<List<OfflineEpisode>>

    suspend fun allEpisodes(): List<OfflineEpisode>

    suspend fun completedEpisodes(): List<OfflineEpisode>

    suspend fun episode(id: Int): OfflineEpisode?

    suspend fun episodeOf(sourceKey: String?, vodId: String?, flag: String?, episodeIndex: Int): OfflineEpisode?

    suspend fun insert(episode: OfflineEpisode): Long

    suspend fun update(episode: OfflineEpisode)

    suspend fun delete(episode: OfflineEpisode)

    suspend fun deleteById(id: Int)

    suspend fun deleteGroup(groupKey: String)

    suspend fun deleteAll()
}

internal class RoomOfflineRepository(
    private val episodes: () -> OfflineEpisodeDao,
) : OfflineRepository {

    override fun observeAllEpisodes(): Flow<List<OfflineEpisode>> = episodes().observeAll()

    override fun observeGroups(): Flow<List<OfflineGroup>> =
        episodes().observeAll().map { list -> OfflineGroup.groupAll(list) }

    override fun observeEpisodes(groupKey: String): Flow<List<OfflineEpisode>> =
        episodes().observeByGroupKey(groupKey)

    override suspend fun allEpisodes(): List<OfflineEpisode> = episodes().getAll()

    override suspend fun completedEpisodes(): List<OfflineEpisode> = episodes().getCompleted()

    override suspend fun episode(id: Int): OfflineEpisode? = episodes().get(id)

    override suspend fun episodeOf(
        sourceKey: String?,
        vodId: String?,
        flag: String?,
        episodeIndex: Int,
    ): OfflineEpisode? = episodes().getByEpisode(sourceKey, vodId, flag, episodeIndex)

    override suspend fun insert(episode: OfflineEpisode): Long = episodes().insert(episode)

    override suspend fun update(episode: OfflineEpisode) {
        episodes().update(episode)
    }

    override suspend fun delete(episode: OfflineEpisode) {
        val id = episode.id
        if (id > 0) {
            episodes().deleteById(id)
        } else {
            episodes().delete(episode)
        }
    }

    override suspend fun deleteById(id: Int) {
        episodes().deleteById(id)
    }

    override suspend fun deleteGroup(groupKey: String) {
        val parts = splitGroupKey(groupKey)
        episodes().deleteByGroup(parts[0], parts[1], parts[2])
    }

    override suspend fun deleteAll() {
        episodes().deleteAll()
    }

    private fun splitGroupKey(groupKey: String): List<String> {
        // groupKey = sourceKey|vodId|flag
        val parts = groupKey.split(GROUP_KEY_SEPARATOR, limit = 3)
        return if (parts.size == 3) parts else listOf("", "", "")
    }

    companion object {
        private const val GROUP_KEY_SEPARATOR = "|"
    }
}
