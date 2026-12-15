package com.zpro.avbox.data

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

private const val VodFollowCreateSql = "CREATE TABLE IF NOT EXISTS `vodFollow` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `vodId` TEXT, `sourceKey` TEXT, `cid` TEXT, `name` TEXT, `pic` TEXT, `addedTime` INTEGER NOT NULL, `updateDays` TEXT NOT NULL, `updateHour` INTEGER NOT NULL)"

private const val OfflineEpisodeCreateSql = "CREATE TABLE IF NOT EXISTS `offlineEpisode` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sourceKey` TEXT, `vodId` TEXT, `vodName` TEXT, `vodPic` TEXT, `flag` TEXT, `episodeName` TEXT, `episodeIndex` INTEGER NOT NULL, `rawUrl` TEXT, `resolvedUrl` TEXT, `headersJson` TEXT, `mediaType` INTEGER NOT NULL, `localDir` TEXT, `localFilePath` TEXT, `totalBytes` INTEGER NOT NULL, `downloadedBytes` INTEGER NOT NULL, `status` INTEGER NOT NULL, `errMsg` TEXT, `createTime` INTEGER NOT NULL, `updateTime` INTEGER NOT NULL)"

val MIGRATION_1_2 = object : Migration(1, 2) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(VodFollowCreateSql)
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(OfflineEpisodeCreateSql)
    }
}

private const val VodRecordAddOriginSql =
    "ALTER TABLE `vodRecord` ADD COLUMN `origin` INTEGER NOT NULL DEFAULT 0"

val MIGRATION_3_4 = object : Migration(3, 4) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(VodRecordAddOriginSql)
    }
}

/**
 * 离线缓存补一份**源站原始集名**。
 *
 * `episodeName` 存的是下载当时的显示名（净化开着就是 `E01`），拿它跟 `seriesMap`
 * 对齐会全对不上。旧行留空，读取方回落到 `episodeName`。
 */
private const val OfflineEpisodeAddRawNameSql =
    "ALTER TABLE `offlineEpisode` ADD COLUMN `episodeNameRaw` TEXT"

val MIGRATION_4_5 = object : Migration(4, 5) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(OfflineEpisodeAddRawNameSql)
    }
}
