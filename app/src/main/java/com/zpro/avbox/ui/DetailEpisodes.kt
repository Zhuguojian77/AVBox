package com.zpro.avbox.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.zpro.avbox.R
import com.zpro.avbox.bean.TmdbEpisode
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.EpisodeMatcher
import com.zpro.avbox.ui.components.AVBoxBottomSheet
import com.zpro.avbox.ui.components.AVBoxOptionSheet
import com.zpro.avbox.ui.components.LocalSheetDismiss
import com.zpro.avbox.ui.components.PosterSize
import com.zpro.avbox.ui.components.VodPoster
import com.zpro.avbox.ui.theme.filterChipColors
import com.zpro.avbox.util.TmdbImages
import kotlinx.coroutines.launch

/** 剧集封面卡片宽度（已缩到 180dp）。 */
private val EpisodeThumbWidth = 180.dp

private const val EpisodeSheetHeightFraction = 0.6f

@Composable
internal fun EpisodeRow(
    vm: DetailViewModel,
    info: VodInfo,
    episodes: List<VodInfo.VodSeries>,
    playIndex: Int,
    currentFlag: String?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
    ) {
        val listState = rememberLazyListState()
        var showFlagSheet by remember { mutableStateOf(false) }
        val flagNames = remember(info.seriesFlags) {
            info.seriesFlags.orEmpty().map { it.name.orEmpty() }.filter { it.isNotEmpty() }
        }
        var prevReverseSort by remember { mutableStateOf(info.reverseSort) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 线路选择顶替原「选集」标题：显示当前线路名，点击用订阅源同款单选面板切换。
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showFlagSheet = true }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = currentFlag ?: stringResource(R.string.detail_line),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 160.dp),
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_down),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
            // 线路按钮按内容宽度，弹性间隔把倒序/全部顶到右侧。
            Spacer(Modifier.weight(1f))
            PillAction(
                iconRes = if (info.reverseSort) {
                    R.drawable.ic_episode_order_asc
                } else {
                    R.drawable.ic_episode_reverse
                },
                text = stringResource(if (info.reverseSort) R.string.detail_order_asc else R.string.detail_order_desc),
                onClick = { vm.toggleReverse() },
            )
            Spacer(Modifier.width(2.dp))
            PillAction(
                iconRes = R.drawable.ic_episode_grid_all,
                text = stringResource(R.string.common_all),
                onClick = { vm.showEpisodeSheet() },
            )
        }
        val seasonHint = remember(info.name, currentFlag) {
            vm.seasonHintFor(info.name, currentFlag)
        }
        val episodeNumbers = remember(episodes, info.reverseSort) {
            episodes.map { EpisodeMatcher.extractEpisodeNumber(it.name) }
        }
        val episodeMeta = rememberEpisodeMeta(
            vm,
            info.name,
            info.en,
            info.year,
            episodes.size,
            seasonHint,
            episodeNumbers,
            info.reverseSort,
        )
        // 无剧照时铺「当前海报」：与 Hero 同一份 TMDB 海报缓存，未命中再回落站点 pic。
        val epoch by TmdbImages.configEpoch.collectAsState()
        LaunchedEffect(vm, info.name, info.en, info.year, epoch) {
            vm.ensureTmdbPosterPath(info.name, info.en, info.year)
        }
        val posterState by vm.tmdbPosterPath.collectAsState()
        val posterKey = remember(info.name, info.en, info.year, epoch) {
            listOf<Any?>(info.name, info.en, info.year, epoch)
        }
        val posterTmdbPath = posterState?.takeIf { it.key == posterKey }?.path.orEmpty()
        LaunchedEffect(playIndex, currentFlag, episodes.size, info.reverseSort) {
            if (episodes.isEmpty()) return@LaunchedEffect
            val reverseChanged = info.reverseSort != prevReverseSort
            prevReverseSort = info.reverseSort
            if (reverseChanged) {
                listState.scrollToItem(0)
            } else if (playIndex >= 0) {
                listState.scrollToItem(minOf(playIndex, episodes.size - 1))
            }
        }
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(episodes) { index, ep ->
                // 统一走封面卡片：没有 TMDB 剧照时铺当前海报，
                // 不再回落成「按钮」样式的纯文字卡片。
                EpisodeCard(
                    name = ep.name ?: (index + 1).toString(),
                    episodeNumber = episodeNumbers.getOrNull(index)?.takeIf { it > 0 } ?: (index + 1),
                    episode = episodeMeta?.getOrNull(index),
                    posterName = info.name,
                    posterPic = info.pic,
                    posterYear = info.year,
                    posterAltName = info.en,
                    posterTmdbPath = posterTmdbPath,
                    selected = index == playIndex,
                    onClick = { vm.onEpisodeClick(index) },
                )
            }
        }
        if (showFlagSheet) {
            AVBoxOptionSheet(
                onDismissRequest = { showFlagSheet = false },
                title = stringResource(R.string.detail_line),
                options = flagNames,
                selected = currentFlag,
                onSelect = { vm.onFlagClick(it) },
            )
        }
    }
}

@Composable
private fun rememberEpisodeMeta(
    vm: DetailViewModel,
    name: String?,
    altName: String?,
    year: Int,
    episodeCount: Int,
    seasonHint: Int?,
    episodeNumbers: List<Int>,
    reversed: Boolean,
): List<TmdbEpisode>? {
    val enabled = !name.isNullOrBlank() && episodeCount > 0
    val sourceOrder = remember(episodeNumbers, reversed) {
        if (reversed) episodeNumbers.reversed() else episodeNumbers
    }
    val epoch by TmdbImages.configEpoch.collectAsState()
    LaunchedEffect(vm, name, altName, year, episodeCount, seasonHint, sourceOrder, epoch) {
        vm.ensureTmdbEpisodeMeta(name, altName, year, episodeCount, seasonHint, sourceOrder)
    }
    val meta by vm.tmdbEpisodeMeta.collectAsState()
    if (!enabled) return null
    return if (reversed) meta?.asReversed() else meta
}

@Composable
private fun EpisodeCard(
    name: String,
    episodeNumber: Int,
    episode: TmdbEpisode?,
    posterName: String?,
    posterPic: String?,
    posterYear: Int,
    posterAltName: String?,
    posterTmdbPath: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val stillPath = episode?.stillPath.orEmpty()
    val title = episode?.name?.takeIf { it.isNotBlank() } ?: name
    Column(
        modifier = Modifier
            .width(EpisodeThumbWidth)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(detailCardColor())
                .then(
                    if (selected) {
                        Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (stillPath.isNotEmpty()) {
                AsyncImage(
                    model = TmdbImages.stillUrl(stillPath),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                // 没有 TMDB 剧照：直接铺当前海报（TMDB 海报优先，回落站点 pic / 生成兜底）。
                VodPoster(
                    name = posterName,
                    pic = posterPic,
                    size = PosterSize.THUMB,
                    year = posterYear,
                    altName = posterAltName,
                    tmdbPath = posterTmdbPath.takeIf { it.isNotEmpty() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Text(
                text = episodeNumber.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 7.dp, vertical = 1.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            // 字重由 Medium(500) 降到 Normal(400)。
            fontWeight = FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
        )
    }
}

@Composable
private fun PillAction(iconRes: Int, text: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
/** 芯片行统一的下边距（行内芯片不再有 48dp 热区留白）。 */
private val SheetChipRowBottom = 8.dp

@Composable
internal fun EpisodeSheet(
    vm: DetailViewModel,
    slideFromEnd: Boolean,
    showQuality: Boolean,
    opaque: Boolean = true,
) {
    val vodUi by vm.vodUi.collectAsState()
    val show by vm.episodeSheet.collectAsState()
    if (!show) return
    val info = vodUi?.info ?: return
    val currentFlag = info.playFlag
    val episodes = info.seriesMap?.get(currentFlag).orEmpty()
    val playIndex = info.playIndex
    val qualityOptions by vm.qualityOptions.collectAsState()
    val qualitySelected by vm.qualitySelected.collectAsState()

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
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val gridScope = rememberCoroutineScope()
    var selectedGroup by rememberSaveable { mutableStateOf(0) }

    LaunchedEffect(show, currentFlag, playIndex) {
        if (show && playIndex >= 0) {
            selectedGroup = playIndex / groupCount
            if (playIndex in episodes.indices) gridState.scrollToItem(playIndex)
        }
    }

    AVBoxBottomSheet(
        onDismissRequest = { vm.dismissEpisodeSheet() },
        title = if (info.name.isNullOrEmpty()) {
                stringResource(R.string.detail_episodes)
            } else {
                stringResource(R.string.detail_episodes_of, info.name.orEmpty())
            },
        isScrollable = false,
        slideFromEnd = slideFromEnd,
        cancelEnabled = false,
        confirmEnabled = false,
        // 详情页「全部」打开时没有视频在底下，走磨砂；播放器底栏打开时（full/fullBox）
        // 面板叠在视频上，Compose 采样层拿不到视频像素，必须用不透明底色。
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
            // 让「标题→第一行」「行→行」的视觉间距对不上。这里关掉热区补偿，行间距只由
            // 每行统一的下边距 + 网格自身的 spacing 决定。
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                if (showQuality && qualityOptions.size > 1) {
                    LazyRow(
                        modifier = Modifier.padding(bottom = SheetChipRowBottom),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(qualityOptions) { index, option ->
                            FilterChip(
                                selected = index == qualitySelected,
                                onClick = { vm.switchQuality(index) },
                                label = { Text(option) },
                                shape = RoundedCornerShape(20.dp),
                                colors = MaterialTheme.colorScheme.filterChipColors(),
                            )
                        }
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
                val maxNameLength = episodes.maxOfOrNull { it.name?.length ?: 0 } ?: 0
                val gridColumnCount = when {
                    maxNameLength <= 4 -> if (slideFromEnd) 2 else 4
                    maxNameLength <= 12 -> 2
                    else -> 1
                }
                val gridModifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    state = gridState,
                    columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(gridColumnCount),
                    modifier = gridModifier,
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        bottom = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding() + 16.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    gridItemsIndexed(episodes) { index, ep ->
                        FilterChip(
                            selected = index == playIndex,
                            onClick = {
                                vm.onEpisodeClick(index)
                                dismissAnimated()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp),
                            label = {
                                Text(
                                    text = ep.name ?: (index + 1).toString(),
                                    maxLines = 1,
                                    softWrap = false,
                                    textAlign = TextAlign.Center,
                                    fontSize = 13.sp,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth(),
                                )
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
