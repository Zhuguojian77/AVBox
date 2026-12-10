@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package com.zpro.avbox.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zpro.avbox.R
import com.zpro.avbox.bean.EpisodePlaylist
import com.zpro.avbox.ui.components.AVBoxBottomSheet
import com.zpro.avbox.ui.components.LocalSheetDismiss
import com.zpro.avbox.ui.theme.filterChipColors
import kotlinx.coroutines.launch

/** 芯片行统一的下边距（行内芯片不再有 48dp 热区留白）。 */
private val SheetChipRowBottom = 8.dp

private const val EpisodeSheetHeightFraction = 0.6f

/**
 * 播放器内的选集面板（在线 / 缓存共用）。
 *
 * 只吃纯数据 [playlist] + 回调，不依赖任何 ViewModel：
 * 面板现在由 `PlayerOverlay` 渲染，三个页面（详情页小屏、统一播放页、音乐页）共用同一份实现。
 *
 * @param canSwitchToCache 有缓存可切时显示「全部 / 缓存」切换；没有缓存就只列全部
 * @param onSelect 选中的**源站集号**（不是显示下标）
 * @param onToggleCacheMode 切换「全部 ↔ 仅缓存」，null 表示不提供切换
 * @param loading 「全部剧集」正在拉取数据：缓存入口首次切全部要联网，这段空窗必须有反馈
 */
@Composable
internal fun EpisodeSheetView(
    open: Boolean,
    playlist: EpisodePlaylist?,
    title: String,
    canSwitchToCache: Boolean,
    slideFromEnd: Boolean,
    qualityOptions: List<String> = emptyList(),
    qualitySelected: Int = 0,
    onSelectQuality: ((Int) -> Unit)? = null,
    onToggleCacheMode: (() -> Unit)? = null,
    loading: Boolean = false,
    /** true = 不透明底色（叠在视频上）；false = 磨砂（叠在页面内容上）。 */
    opaque: Boolean = true,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    if (!open) return
    // loading 期间列表可能还是空的（详情尚未返回）：也要把面板画出来，
    // 否则用户点「全部剧集」后看到的仍是旧的缓存列表，误以为点击没生效。
    val list = playlist
    if (list == null && !loading) return
    if (list != null && list.items.isEmpty() && !loading) return

    val episodes = list?.items.orEmpty()
    val currentPosition = list?.currentPosition() ?: -1

    val groupCount = when {
        episodes.size > 400 -> 120
        episodes.size > 100 -> 60
        else -> 20
    }
    val groups = if (episodes.size > groupCount) {
        val result = ArrayList<String>()
        var i = 0
        while (i < episodes.size) {
            val end = minOf(i + groupCount, episodes.size)
            result.add("${i + 1} - $end")
            i += groupCount
        }
        result
    } else {
        emptyList()
    }
    val gridState = rememberLazyGridState()
    val gridScope = rememberCoroutineScope()
    var selectedGroup by rememberSaveable { mutableStateOf(0) }

    LaunchedEffect(open, list?.currentNumber, list?.cacheMode) {
        if (open && currentPosition >= 0) {
            selectedGroup = currentPosition / groupCount
            gridState.scrollToItem(currentPosition)
        }
    }

    AVBoxBottomSheet(
        onDismissRequest = onDismiss,
        title = title,
        isScrollable = false,
        slideFromEnd = slideFromEnd,
        cancelEnabled = false,
        confirmEnabled = false,
        // 播放页里面板叠在视频上，Compose 采样层拿不到视频像素 → 必须不透明；
        // 详情页小窗形态下叠的是海报/页面内容，用磨砂更好看。由调用方决定。
        opaque = opaque,
        modifier = if (slideFromEnd) {
            Modifier
        } else {
            Modifier.fillMaxHeight(EpisodeSheetHeightFraction)
        },
    ) {
        val dismissAnimated = LocalSheetDismiss.current
        Column(modifier = Modifier.fillMaxWidth()) {
            // 芯片默认被撑到 48dp 触摸热区（可见只有 32/40dp），会凭空多出上下各 8dp 留白，
            // 让「标题→第一行」「行→行」的视觉间距对不上。这里关掉热区补偿。
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                if (qualityOptions.size > 1 && onSelectQuality != null) {
                    LazyRow(
                        modifier = Modifier.padding(bottom = SheetChipRowBottom),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(qualityOptions) { index, option ->
                            FilterChip(
                                selected = index == qualitySelected,
                                onClick = { onSelectQuality(index) },
                                label = { Text(option) },
                                shape = RoundedCornerShape(20.dp),
                                colors = MaterialTheme.colorScheme.filterChipColors(),
                            )
                        }
                    }
                }
                // 「全部 / 缓存」二选一：默认跟随入口（在线入口默认全部、缓存入口默认缓存）。
                if (canSwitchToCache && onToggleCacheMode != null) {
                    val cacheModeNow = list?.cacheMode == true
                    Row(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = SheetChipRowBottom),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = !cacheModeNow,
                            onClick = { if (cacheModeNow) onToggleCacheMode() },
                            label = { Text(stringResource(R.string.common_all)) },
                            shape = RoundedCornerShape(20.dp),
                            colors = MaterialTheme.colorScheme.filterChipColors(),
                        )
                        FilterChip(
                            selected = cacheModeNow,
                            onClick = { if (!cacheModeNow) onToggleCacheMode() },
                            label = { Text(stringResource(R.string.offline_tab)) },
                            shape = RoundedCornerShape(20.dp),
                            colors = MaterialTheme.colorScheme.filterChipColors(),
                        )
                    }
                }
                if (groups.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.padding(bottom = SheetChipRowBottom),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(groups) { index, label ->
                            FilterChip(
                                selected = index == selectedGroup,
                                onClick = {
                                    selectedGroup = index
                                    gridScope.launch { gridState.scrollToItem(index * groupCount) }
                                },
                                label = { Text(label) },
                                shape = RoundedCornerShape(20.dp),
                                colors = MaterialTheme.colorScheme.filterChipColors(),
                            )
                        }
                    }
                }
                if (loading) {
                    // 「全部剧集」正在联网拉取：缓存入口第一次切过去要等几秒，
                    // 没有反馈会让人以为点击没生效（这是真机上被明确抱怨过的体验问题）。
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.5.dp,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.detail_episodes_loading),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    val maxNameLength = episodes.maxOfOrNull { it.name?.length ?: 0 } ?: 0
                    val gridColumnCount = when {
                        maxNameLength <= 4 -> if (slideFromEnd) 2 else 4
                        maxNameLength <= 12 -> 2
                        else -> 1
                    }
                    LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(gridColumnCount),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        bottom = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues()
                            .calculateBottomPadding() + 16.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    gridItemsIndexed(episodes, key = { _, item -> item.number }) { _, item ->
                        FilterChip(
                            selected = item.number == (list?.currentNumber ?: -1),
                            onClick = {
                                onSelect(item.number)
                                dismissAnimated()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp),
                            label = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    // 缓存标识：同一集在「全部剧集」视图里也要能看出已缓存。
                                    if (item.cached) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_play_cache),
                                            contentDescription = stringResource(R.string.history_cached_badge),
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .size(12.dp)
                                                .padding(end = 0.dp),
                                        )
                                    }
                                    Text(
                                        text = item.name?.takeIf { it.isNotEmpty() }
                                            ?: (item.number + 1).toString(),
                                        maxLines = 1,
                                        softWrap = false,
                                        textAlign = TextAlign.Center,
                                        fontSize = 13.sp,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .padding(start = if (item.cached) 4.dp else 0.dp),
                                    )
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = MaterialTheme.colorScheme.filterChipColors(),
                        )
                    }
                    }
                }
            }
        }
    }
}
