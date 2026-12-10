package com.zpro.avbox.ui.page

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.zpro.avbox.ui.DetailActivity
import com.zpro.avbox.ui.SearchActivity

/**
 * 打开详情页。
 *
 * @param entryOffline 上次是从缓存入口播的（`VodRecord.origin == OFFLINE`）。
 *   详情页据此决定选集列表默认模式（全部 / 仅缓存）与首次提示，不影响取流。
 * @param autoPlay 进页后直接按上次的集起播（历史入口用），以小屏播放区呈现，不弹全屏。
 */
fun Context.jumpToDetail(
    id: String?,
    sourceKey: String?,
    title: String?,
    picture: String?,
    collect: Boolean = false,
    entryOffline: Boolean = false,
    autoPlay: Boolean = false,
) {
    val bundle = Bundle()
    bundle.putString("id", id.orEmpty())
    bundle.putString("sourceKey", sourceKey.orEmpty())
    bundle.putString("title", title)
    bundle.putString("picture", picture)
    bundle.putBoolean("collect", collect)
    bundle.putBoolean("entryOffline", entryOffline)
    bundle.putBoolean("autoPlay", autoPlay)
    startActivity(Intent(this, DetailActivity::class.java).putExtras(bundle))
}

fun Context.jumpToSearch(title: String) {
    val bundle = Bundle()
    bundle.putString("title", title)
    startActivity(Intent(this, SearchActivity::class.java).putExtras(bundle))
}
