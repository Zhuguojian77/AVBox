package com.zpro.avbox.player

import android.content.Context
import com.zpro.avbox.player.state.EpisodeSheetState

interface PageHost {

    fun context(): Context

    fun isPageAlive(): Boolean

    fun runOnUi(action: Runnable)

    fun toast(text: CharSequence)

    fun launchLocalSubtitlePicker()

    fun requestNotificationPermission()

    fun showEpisodeSheet()

    /**
     * 选集面板的数据与回调。
     *
     * 面板本身由 `PlayerOverlay` 渲染（不依赖 ViewModel），数据由宿主提供：
     * 详情页来自 `DetailViewModel`，统一播放页来自注入的 `VodInfo` + 离线仓库。
     * 返回 null 表示当前没有可展示的选集。
     */
    fun episodeSheetState(): EpisodeSheetState? = null

    fun onPlaybackLinesExhausted(): Boolean
}
