package com.github.avbox.osc.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

import java.io.Serializable

/**
 * 应用内离线缓存的一集。
 *
 * 一行 = 某部剧某条线路的某一集；[localFilePath] 指向可离线播放的本地文件
 * （合并成功的 MP4，或降级模式下保留分片的本地 index.m3u8）。
 */
@Entity(tableName = "offlineEpisode")
class OfflineEpisode : Serializable {

    @PrimaryKey(autoGenerate = true)
    var id: Int = 0

    @JvmField
    @ColumnInfo(name = "sourceKey")
    var sourceKey: String? = null

    @JvmField
    @ColumnInfo(name = "vodId")
    var vodId: String? = null

    @JvmField
    @ColumnInfo(name = "vodName")
    var vodName: String? = null

    @JvmField
    @ColumnInfo(name = "vodPic")
    var vodPic: String? = null

    /** 线路名（详情页的 flag） */
    @JvmField
    @ColumnInfo(name = "flag")
    var flag: String? = null

    @JvmField
    @ColumnInfo(name = "episodeName")
    var episodeName: String? = null

    /**
     * **源站原始集名**（未净化）。
     *
     * [episodeName] 是下载当时的显示名（净化开着就是 `E01` 这种缩写），只适合展示与文件命名；
     * 与 `VodInfo.seriesMap` 对齐（缓存角标、续播匹配）必须用源站原名，两者不能混用。
     * 4→5 之前入库的旧行没有这份快照，读取方要回落到 [episodeName]。
     */
    @JvmField
    @ColumnInfo(name = "episodeNameRaw")
    var episodeNameRaw: String? = null

    /** 线路内的集数下标 */
    @JvmField
    @ColumnInfo(name = "episodeIndex")
    var episodeIndex: Int = 0

    /** 详情接口给出的原始地址 */
    @JvmField
    @ColumnInfo(name = "rawUrl")
    var rawUrl: String? = null

    /** 解析后的最终下载地址 */
    @JvmField
    @ColumnInfo(name = "resolvedUrl")
    var resolvedUrl: String? = null

    /** 下载请求头（JSON） */
    @JvmField
    @ColumnInfo(name = "headersJson")
    var headersJson: String? = null

    @JvmField
    @ColumnInfo(name = "mediaType")
    var mediaType: Int = TYPE_PROGRESSIVE

    /** 本集缓存目录 */
    @JvmField
    @ColumnInfo(name = "localDir")
    var localDir: String? = null

    /** 可离线播放的本地文件绝对路径 */
    @JvmField
    @ColumnInfo(name = "localFilePath")
    var localFilePath: String? = null

    @JvmField
    @ColumnInfo(name = "totalBytes")
    var totalBytes: Long = 0

    @JvmField
    @ColumnInfo(name = "downloadedBytes")
    var downloadedBytes: Long = 0

    @JvmField
    @ColumnInfo(name = "status")
    var status: Int = STATUS_WAITING

    @JvmField
    @ColumnInfo(name = "errMsg")
    var errMsg: String? = null

    @JvmField
    @ColumnInfo(name = "createTime")
    var createTime: Long = 0

    @JvmField
    @ColumnInfo(name = "updateTime")
    var updateTime: Long = 0

    fun groupKey(): String = groupKeyOf(sourceKey, vodId, flag)

    companion object {
        const val STATUS_WAITING = 0
        const val STATUS_RESOLVING = 1
        const val STATUS_DOWNLOADING = 2
        const val STATUS_PAUSED = 3
        const val STATUS_DONE = 4
        const val STATUS_FAILED = 5

        const val TYPE_HLS = 0
        const val TYPE_PROGRESSIVE = 1

        @JvmStatic
        fun groupKeyOf(sourceKey: String?, vodId: String?, flag: String?): String =
            (sourceKey ?: "") + "|" + (vodId ?: "") + "|" + (flag ?: "")
    }
}
