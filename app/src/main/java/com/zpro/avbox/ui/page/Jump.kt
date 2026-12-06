package com.zpro.avbox.ui.page

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.ui.DetailActivity
import com.zpro.avbox.ui.OfflinePlayerActivity
import com.zpro.avbox.ui.SearchActivity

fun Context.jumpToDetail(id: String?, sourceKey: String?, title: String?, picture: String?, collect: Boolean = false) {
    val bundle = Bundle()
    bundle.putString("id", id.orEmpty())
    bundle.putString("sourceKey", sourceKey.orEmpty())
    bundle.putString("title", title)
    bundle.putString("picture", picture)
    bundle.putBoolean("collect", collect)
    startActivity(Intent(this, DetailActivity::class.java).putExtras(bundle))
}

/**
 * 离线历史记录：直接进本地播放页（不走在线详情页）。
 *
 * `groupKey` = `sourceKey|vodId|flag`，与缓存页分组同一口径；起始集取记录里的 `playIndex`，
 * 该集产物若已被删，播放页会退回到第一个可播的集，一集都没有则提示「缓存文件不存在」。
 */
fun Context.jumpToOfflinePlay(info: VodInfo, onCacheMissing: () -> Unit = {}) {
    val sourceKey = info.sourceKey.orEmpty()
    val vodId = info.id.orEmpty()
    if (sourceKey.isEmpty() || vodId.isEmpty()) {
        onCacheMissing()
        return
    }
    OfflinePlayerActivity.start(
        this,
        OfflineEpisode.groupKeyOf(sourceKey, vodId, info.playFlag),
        info.playIndex.coerceAtLeast(0),
    )
}

fun Context.jumpToSearch(title: String) {
    val bundle = Bundle()
    bundle.putString("title", title)
    startActivity(Intent(this, SearchActivity::class.java).putExtras(bundle))
}
