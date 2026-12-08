package com.zpro.avbox.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.ui.components.AVBoxBottomSheet

/** 竖屏时面板占屏幕高度的比例（横屏走右侧抽屉、占满高度） */
private const val EpisodeSheetHeightFraction = 0.6f

/**
 * 离线播放页的选集面板。
 *
 * 与详情页的 `EpisodeSheet` 保持一致的视觉/交互（从右侧滑入、一行一集、当前集高亮），
 * 但数据源换成「本地已完成集」—— 详情页那个强依赖 `DetailViewModel`（播放源/清晰度/在线选集），
 * 离线页没有，也不该为复用把整条 VM 链抽成接口。
 */
@Composable
internal fun OfflineEpisodeSheet(
    open: Boolean,
    episodes: List<OfflineEpisode>,
    currentEpisodeIndex: Int,
    /** 横屏时从右侧滑入（与在线播放一致），竖屏时从底部弹出 */
    slideFromEnd: Boolean,
    onDismiss: () -> Unit,
    onSelect: (OfflineEpisode) -> Unit,
) {
    if (!open) return
    // 顺序由调用方决定（跟随缓存页的拖拽排序）；这里**不能**再按 episodeIndex 重排，
    // 否则用户手动排好的顺序在选集面板里会退回原顺序。
    val sorted = episodes
    if (sorted.isEmpty()) return
    val listState = rememberLazyListState()
    val currentPosition = sorted.indexOfFirst { it.episodeIndex == currentEpisodeIndex }

    LaunchedEffect(open, currentEpisodeIndex) {
        if (open && currentPosition >= 0) listState.scrollToItem(currentPosition)
    }

    AVBoxBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.detail_episodes),
        isScrollable = false,
        slideFromEnd = slideFromEnd,
        cancelEnabled = false,
        confirmEnabled = false,
        // 播放页：面板叠在视频上，Compose 采样层拿不到视频像素，用不透明底色
        opaque = true,
        modifier = if (slideFromEnd) {
            Modifier
        } else {
            Modifier.fillMaxHeight(EpisodeSheetHeightFraction)
        },
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(sorted, key = { _, episode -> episode.id }) { _, episode ->
                val selected = episode.episodeIndex == currentEpisodeIndex
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelect(episode) },
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        text = episode.episodeName?.takeIf { it.isNotEmpty() }
                            ?: (episode.episodeIndex + 1).toString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}
