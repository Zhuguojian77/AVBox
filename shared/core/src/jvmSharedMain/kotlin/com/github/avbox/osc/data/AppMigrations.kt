package com.github.avbox.osc.data

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

private const val VodFollowCreateSql = "CREATE TABLE IF NOT EXISTS `vodFollow` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `vodId` TEXT, `sourceKey` TEXT, `cid` TEXT, `name` TEXT, `pic` TEXT, `addedTime` INTEGER NOT NULL, `updateDays` TEXT NOT NULL, `updateHour` INTEGER NOT NULL)"

val MIGRATION_1_2 = object : Migration(1, 2) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(VodFollowCreateSql)
    }
}

private const val OfflineEpisodeCreateSql = "CREATE TABLE IF NOT EXISTS `offlineEpisode` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sourceKey` TEXT, `vodId` TEXT, `vodName` TEXT, `vodPic` TEXT, `flag` TEXT, `episodeName` TEXT, `episodeNameRaw` TEXT, `episodeIndex` INTEGER NOT NULL, `rawUrl` TEXT, `resolvedUrl` TEXT, `headersJson` TEXT, `mediaType` INTEGER NOT NULL, `localDir` TEXT, `localFilePath` TEXT, `totalBytes` INTEGER NOT NULL, `downloadedBytes` INTEGER NOT NULL, `status` INTEGER NOT NULL, `errMsg` TEXT, `createTime` INTEGER NOT NULL, `updateTime` INTEGER NOT NULL)"

val MIGRATION_2_3 = object : Migration(2, 3) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(OfflineEpisodeCreateSql)
    }
}

private const val VodRecordRebuildSql =
    "CREATE TABLE IF NOT EXISTS `vodRecord_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `vodId` TEXT, `updateTime` INTEGER NOT NULL, `sourceKey` TEXT, `cid` TEXT, `dataJson` TEXT)"

private const val VodRecordCopySql =
    "INSERT INTO `vodRecord_new` (`id`, `vodId`, `updateTime`, `sourceKey`, `cid`, `dataJson`) SELECT `id`, `vodId`, `updateTime`, `sourceKey`, `cid`, `dataJson` FROM `vodRecord`"

private const val VodRecordSwapSql =
    "DROP TABLE `vodRecord`"

private const val VodRecordRenameSql =
    "ALTER TABLE `vodRecord_new` RENAME TO `vodRecord`"

private fun SQLiteConnection.rebuildVodRecord() {
    execSQL(VodRecordRebuildSql)
    execSQL(VodRecordCopySql)
    execSQL(VodRecordSwapSql)
    execSQL(VodRecordRenameSql)
}

val MIGRATION_3_6 = object : Migration(3, 6) {
    override suspend fun migrate(connection: SQLiteConnection) {
    }
}

val MIGRATION_4_6 = object : Migration(4, 6) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.rebuildVodRecord()
    }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.rebuildVodRecord()
    }
}
