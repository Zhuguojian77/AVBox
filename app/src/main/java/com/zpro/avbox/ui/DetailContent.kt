package com.zpro.avbox.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.zpro.avbox.data.FollowDays
import com.zpro.avbox.ui.components.FollowReminderSheet
import com.zpro.avbox.util.PermissionHelper

internal val HeroScrollFadeDistance = 300.dp

internal fun heroScrollProgress(firstVisibleIndex: Int, firstVisibleOffset: Int, referencePx: Int): Float = when {
    firstVisibleIndex > 0 -> 1f
    firstVisibleIndex < 0 -> 0f
    referencePx <= 0 -> 0f
    else -> (firstVisibleOffset.toFloat() / referencePx).coerceIn(0f, 1f)
}

@Composable
internal fun DetailContent(
    activity: DetailActivity,
    vm: DetailViewModel,
    listState: LazyListState,
    onPosterPic: (String) -> Unit,
    onSeed: (Int?) -> Unit,
) {
    val vodUi by vm.vodUi.collectAsState()
    val info = vodUi?.info ?: return

    val currentFlag = info.playFlag
    val episodes = info.seriesMap?.get(currentFlag).orEmpty()
    val playIndex = info.playIndex
    val collected by vm.collected.collectAsState()
    val followRecord by vm.follow.collectAsState()
    val description = remember(info.des) { removeHtmlTag(info.des) }
    var followScheduleOpen by rememberSaveable { mutableStateOf(false) }

    val heroRollPaused by vm.fullScreen.collectAsState()

    // 「已起播」以引擎真的装上了本片为准：只看 playSignal 不够（历史入口会自动起播，
    // 而从播放页返回时引擎里已经是同一部片）。
    val smallPlayerEnabled by vm.smallPlayerEnabled.collectAsState()
    // 小屏只在「历史入口」这类需要页内续播的场景出现；在线入口点播放是直接进播放页，
    // 回到详情页应保持大海报 Hero。
    //
    // ⚠️ 历史入口从**第一帧**就按小窗形态排版，不等 `playingVod`（那是起播后才回填的）：
    // 以前等 `playingVod != null` 才切，loading 结束到起播之间会先画大海报，
    // 真机表现为「进去闪一下海报再变成小窗」。Ready 态必有可播集，小窗先铺黑等容器即可。
    val started = smallPlayerEnabled && episodes.isNotEmpty()

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        // 已起播：顶部是「小屏播放区 + 信息块」（视频在上、信息在下）。
        // 未起播：仍是原来的大海报 Hero —— 两者互斥，同屏只出现一个。
        if (started) {
            item(key = "player") {
                DetailSmallPlayer(activity = activity)
            }
            item(key = "info") {
                DetailInfoBlockBelowPlayer(
                    activity = activity,
                    vm = vm,
                    info = info,
                    description = description,
                    onFollow = { followScheduleOpen = true },
                )
            }
        } else {
            item(key = "hero") {
                DetailHero(
                    title = info.name ?: "TVBox",
                    altTitle = info.en,
                    picture = info.pic,
                    year = info.year,
                    area = info.area,
                    type = info.type,
                    note = info.note,
                    doubanScore = info.doubanScore,
                    description = description,
                    collected = collected,
                    followed = followRecord != null,
                    onPosterPic = onPosterPic,
                    onSeed = onSeed,
                    onPlay = { vm.onPlayRequested(DetailPlaybackEntry.PlayCapsule) },
                    onMusic = { activity.openMusicPlayer() },
                    onCast = { activity.openCast() },
                    onDownload = {
                        PermissionHelper.requestNotificationIfNeeded(activity)
                        vm.openOfflineSheet()
                    },
                    onCollect = { vm.toggleCollect() },
                    onFollow = { followScheduleOpen = true },
                    vm = vm,
                    rollPaused = heroRollPaused,
                )
            }
        }

        if (episodes.isNotEmpty()) {
            item(key = "episodes") {
                // 缓存标识按集名判断（与选集面板同一口径），避免倒序后下标错位。
                // VM 取的是下载时另存的**源站原名**，直接比集名即可。
                // 订阅 cacheEpoch 让下载完成/删除后角标能刷新。
                val epoch by vm.cacheEpoch.collectAsState()
                val cachedNames = remember(info.playFlag, info.id, epoch) {
                    vm.cachedEpisodeNames()
                }
                EpisodeRow(
                    vm, info, episodes, playIndex, currentFlag, cachedNames,
                    onOpenAll = { activity.showEpisodeSheet() },
                )
            }
        }

        // 片源列表已上移到吸顶栏的「换源」面板（DetailScreen.DetailStickyTopBar）

        item(key = "tmdb_info") {
            TmdbCastSection(vm, info.name, info.en, info.year)
        }
    }

    if (followScheduleOpen) {
        FollowReminderSheet(
            initialDays = followRecord?.let { FollowDays.decode(it.updateDays) }?.takeIf { it.isNotEmpty() }
                ?: setOf(0),
            initialHour = followRecord?.updateHour ?: 21,
            onDismissRequest = { followScheduleOpen = false },
            onSave = { days, hour -> vm.saveFollow(days, hour) },
        )
    }

    DetailDownloadSheet(vm)
}
