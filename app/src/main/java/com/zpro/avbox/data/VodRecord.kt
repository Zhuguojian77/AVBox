package com.zpro.avbox.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

import java.io.Serializable

@Entity(tableName = "vodRecord")
class VodRecord : Serializable {
    @PrimaryKey(autoGenerate = true)
    var id: Int = 0

    @JvmField
    @ColumnInfo(name = "vodId")
    var vodId: String? = null

    @JvmField
    @ColumnInfo(name = "updateTime")
    var updateTime: Long = 0

    @JvmField
    @ColumnInfo(name = "sourceKey")
    var sourceKey: String? = null

    @JvmField
    @ColumnInfo(name = "cid")
    var cid: String? = null

    @JvmField
    var dataJson: String? = null

    /**
     * 记录来源：0 = 在线播放，1 = 离线缓存播放。
     *
     * 同一部剧在线看过又从缓存页看过时，两条记录必须**并存**：离线那条点进去要直接进本地播放页，
     * 不能被在线记录覆盖（否则"离线记录"点开跳在线详情页，违背缓存页播放入口的本意）。
     */
    @JvmField
    @ColumnInfo(name = "origin", defaultValue = "0")
    var origin: Int = ORIGIN_ONLINE

    companion object {
        const val ORIGIN_ONLINE = 0
        const val ORIGIN_OFFLINE = 1
    }
}
