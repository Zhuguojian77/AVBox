package com.github.avbox.osc.ui.page

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.github.avbox.osc.ui.DetailActivity
import com.github.avbox.osc.ui.PageRoute

fun Context.jumpToDetail(id: String?, sourceKey: String?, title: String?, picture: String?, collect: Boolean = false) {
    val bundle = Bundle()
    bundle.putString("id", id.orEmpty())
    bundle.putString("sourceKey", sourceKey.orEmpty())
    bundle.putString("title", title)
    bundle.putString("picture", picture)
    bundle.putBoolean("collect", collect)
    startActivity(Intent(this, DetailActivity::class.java).putExtras(bundle))
}

/** 从缓存页直接起播某一集（由 DetailActivity 承接全屏播放，不加载网络详情）。 */
fun Context.jumpToOfflinePlay(groupKey: String, episodeIndex: Int) {
    val bundle = Bundle()
    bundle.putString(OFFLINE_PLAY_GROUP_KEY, groupKey)
    bundle.putInt(OFFLINE_PLAY_EPISODE_INDEX, episodeIndex)
    startActivity(Intent(this, DetailActivity::class.java).putExtras(bundle))
}

const val OFFLINE_PLAY_GROUP_KEY = "offlinePlayGroupKey"
const val OFFLINE_PLAY_EPISODE_INDEX = "offlinePlayEpisodeIndex"

fun Context.jumpToSearch(title: String) {
    PageRoute.SEARCH.start(this, title)
}
