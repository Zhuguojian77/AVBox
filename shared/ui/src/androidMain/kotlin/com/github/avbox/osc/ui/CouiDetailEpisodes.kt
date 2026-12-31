package com.github.avbox.osc.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.github.avbox.osc.bean.TmdbEpisode
import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.ui.components.CouiLineSwitchSheet
import com.github.avbox.osc.ui.components.CouiSelectableChip
import com.github.avbox.osc.ui.components.VodPoster
import com.github.avbox.osc.ui.components.couiSelectableChipContainer
import com.github.avbox.osc.ui.components.mouseDragScroll
import com.github.avbox.osc.ui.platform.PlatformToast
import com.github.avbox.osc.util.TmdbImages
import com.github.avbox.shared.ui.resources.*
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text as CouiText
import com.itos.coui.theme.CouiTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private val CouiEpisodeThumbWidth = 180.dp

private val CouiEpisodeCardBottomPadding = 6.dp

private val CouiEpisodeHeaderActionIconSize = 16.dp

private const val CouiEpisodePageSize = 2

@Composable
internal fun CouiDetailEpisodeRow(
    state: DetailUiState,
    host: DetailHost,
    info: VodInfo,
    episodes: List<VodInfo.VodSeries>,
    playIndex: Int,
    currentFlag: String?,
) {
    val dark = CouiTheme.isDark
    val scope = rememberCoroutineScope()
    val lineSheetOpen = rememberSaveable { mutableStateOf(false) }
    val hasLines = !info.seriesFlags.isNullOrEmpty()
    val noLineText = stringResource(Res.string.detail_line_empty)
    val listState = rememberLazyListState()
    val chipsState = rememberLazyListState()
    val seasonHint = remember(info.name, currentFlag) {
        host.seasonHintFor(info.name, currentFlag)
    }
    val episodeNumbers = remember(episodes) { episodeNumbersOf(episodes) }
    val displayNames = remember(episodes, state.episodeNameClean) {
        displayEpisodeNames(episodes, state.episodeNameClean)
    }
    val displayNumbers = remember(episodeNumbers, info.reverseSort) {
        episodeDisplayNumbers(episodeNumbers, episodes.size, info.reverseSort)
    }
    val episodeMeta = rememberEpisodeMeta(
        state,
        host,
        info.name,
        info.en,
        info.year,
        episodes.size,
        seasonHint,
        episodeNumbers,
        info.reverseSort,
    )
    val thumbnails = !episodeMeta.isNullOrEmpty()
    EpisodeListAutoScroll(listState, episodes, playIndex, currentFlag, info.reverseSort)
    LaunchedEffect(playIndex, episodes.size) {
        if (playIndex >= 0 && episodes.isNotEmpty()) {
            chipsState.scrollToItem((playIndex - CouiEpisodePageSize).coerceAtLeast(0))
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CouiEpisodeFlagTitle(
                text = currentFlag?.takeIf { it.isNotBlank() }
                    ?: stringResource(Res.string.detail_episodes),
                showChevron = hasLines,
                onClick = {
                    if (hasLines) {
                        lineSheetOpen.value = true
                    } else {
                        PlatformToast.show(noLineText)
                    }
                },
            )
            Spacer(Modifier.weight(1f))
            CouiEpisodeHeaderAction(
                iconRes = Res.drawable.ic_episode_name_clean,
                text = stringResource(Res.string.detail_episode_clean),
                onClick = { host.onToggleEpisodeNameClean() },
                selected = state.episodeNameClean,
            )
            CouiEpisodeHeaderAction(
                iconRes = if (info.reverseSort) {
                    Res.drawable.ic_episode_order_asc
                } else {
                    Res.drawable.ic_episode_reverse
                },
                text = stringResource(if (info.reverseSort) Res.string.detail_order_asc else Res.string.detail_order_desc),
                onClick = { host.onToggleReverse() },
            )
            CouiEpisodeHeaderAction(
                iconRes = Res.drawable.ic_episode_grid_all,
                text = stringResource(Res.string.common_all),
                onClick = { host.onEpisodeSheetOpen() },
            )
        }
        LazyRow(
            state = chipsState,
            modifier = Modifier
                .padding(top = 10.dp)
                .mouseDragScroll(chipsState),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(episodes) { index, _ ->
                CouiSelectableChip(
                    text = displayNumbers.getOrElse(index) { index + 1 }.toString(),
                    selected = index == playIndex,
                    onClick = {
                        scope.launch { listState.animateScrollToItem(index) }
                    },
                    shape = CouiCapsuleShape,
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp),
                    containerColor = if (index == playIndex) null else couiSelectableChipContainer(dark),
                    indication = ripple(),
                )
            }
        }
        val edgePadding = 16.dp
        BoxWithConstraints {
            val nameCardMaxWidth = (maxWidth - edgePadding * 2).coerceAtLeast(DetailItemMinWidth)
            LazyRow(
                state = listState,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .mouseDragScroll(listState),
                contentPadding = PaddingValues(horizontal = edgePadding),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(episodes) { index, ep ->
                    val number = displayNumbers.getOrElse(index) { index + 1 }
                    val displayName = displayNames.getOrNull(index)?.takeIf { it.isNotBlank() }
                        ?: (index + 1).toString()
                    val cached = index in state.offlineCachedIndices
                    if (thumbnails) {
                        CouiEpisodeCard(
                            name = displayName,
                            episodeNumber = number,
                            episode = episodeMeta.getOrNull(index),
                            selected = index == playIndex,
                            cached = cached,
                            info = info,
                            tmdbPosterPath = state.tmdbPosterPath?.path,
                            onClick = { host.onEpisodeClick(index) },
                        )
                    } else if (!info.pic.isNullOrBlank()) {
                        CouiEpisodeCard(
                            name = displayName,
                            episodeNumber = number,
                            episode = null,
                            selected = index == playIndex,
                            cached = cached,
                            info = info,
                            tmdbPosterPath = state.tmdbPosterPath?.path,
                            onClick = { host.onEpisodeClick(index) },
                        )
                    } else {
                        CouiEpisodeNameCard(
                            name = displayName,
                            selected = index == playIndex,
                            cached = cached,
                            onClick = { host.onEpisodeClick(index) },
                            maxWidth = nameCardMaxWidth,
                        )
                    }
                }
            }
        }
    }
    val lineInfo = info
    if (hasLines) {
        CouiLineSwitchSheet(
            visible = lineSheetOpen,
            info = lineInfo,
            onSelect = { flag -> host.onFlagClick(flag) },
            onDismiss = { lineSheetOpen.value = false },
        )
    }
}

@Composable
private fun CouiEpisodeFlagTitle(
    text: String,
    showChevron: Boolean,
    onClick: () -> Unit,
) {
    val dark = CouiTheme.isDark
    val colors = CouiPageDefaults.themeColors(dark)
    val interaction = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(CouiShape(8.dp, 2.5f))
            .couiButtonFeedback(dark, interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 6.dp),
    ) {
        CouiText(
            text = text,
            kind = CouiTextKind.TopBar,
            color = colors.title,
            textAlign = TextAlign.Start,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 150.dp),
        )
        if (showChevron) {
            Icon(
                painter = painterResource(Res.drawable.ic_arrow_down),
                contentDescription = null,
                tint = colors.summary,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(CouiEpisodeHeaderActionIconSize),
            )
        }
    }
}

@Composable
private fun CouiEpisodeHeaderAction(
    iconRes: DrawableResource,
    text: String,
    onClick: () -> Unit,
    selected: Boolean = false,
) {
    val dark = CouiTheme.isDark
    val colors = CouiPageDefaults.themeColors(dark)
    val tint = if (selected) colors.accent else colors.summary
    val interaction = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(CouiShape(8.dp, 2.5f))
            .couiButtonFeedback(dark, interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(CouiEpisodeHeaderActionIconSize),
        )
        CouiText(
            text = text,
            kind = CouiTextKind.GroupFooter,
            color = tint,
            maxLines = 1,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@Composable
private fun CouiEpisodeCard(
    name: String,
    episodeNumber: Int,
    episode: TmdbEpisode?,
    selected: Boolean,
    onClick: () -> Unit,
    info: VodInfo? = null,
    tmdbPosterPath: String? = null,
    cached: Boolean = false,
) {
    val dark = CouiTheme.isDark
    val colors = CouiPageDefaults.themeColors(dark)
    val shape = CouiShape(16.dp, 2.5f)
    val interaction = remember { MutableInteractionSource() }
    val stillPath = episode?.stillPath.orEmpty()
    // 集名以源站名（沿用净化开关）为准，TMDB 剧名不再覆盖
    val title = name
    val overview = episode?.overview?.takeIf { it.isNotBlank() }
    Column(
        modifier = Modifier
            .width(CouiEpisodeThumbWidth)
            .clip(shape)
            .couiButtonFeedback(dark, interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(bottom = CouiEpisodeCardBottomPadding),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(shape)
                .background(colors.card)
                .then(
                    if (selected) {
                        Modifier.border(1.5.dp, colors.accent, shape)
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
                // 没有分集剧照时回退当前海报：优先 TMDB 高清海报，其次站点海报，绝不空白
                VodPoster(
                    name = info?.name ?: title,
                    pic = info?.pic,
                    year = info?.year ?: 0,
                    sourceKey = info?.sourceKey,
                    altName = info?.en,
                    resolveTmdb = true,
                    tmdbPath = tmdbPosterPath,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (cached) {
                CouiCachedBadge(modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
            }
        }
        CouiText(
            text = title,
            kind = CouiTextKind.ItemSummary,
            color = colors.title,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
        )
        if (!overview.isNullOrEmpty()) {
            CouiText(
                text = overview,
                kind = CouiTextKind.ItemSummary,
                color = colors.summary,
                textAlign = TextAlign.Start,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun CouiEpisodeNameCard(
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
    maxWidth: Dp,
    modifier: Modifier = Modifier,
    cached: Boolean = false,
) {
    val dark = CouiTheme.isDark
    val colors = CouiPageDefaults.themeColors(dark)
    val shape = CouiShape(16.dp, 2.5f)
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = DetailItemHeight)
            .widthIn(min = DetailItemMinWidth, max = maxWidth)
            .clip(shape)
            .background(colors.card)
            .then(
                if (selected) {
                    Modifier.border(1.5.dp, colors.accent, shape)
                } else {
                    Modifier
                },
            )
            .couiButtonFeedback(dark, interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        CouiText(
            text = name,
            kind = CouiTextKind.ItemTitle,
            color = if (selected) colors.accent else colors.title,
            textAlign = TextAlign.Center,
        )
        if (cached) {
            CouiCachedBadge(modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
        }
    }
}

@Composable
private fun CouiCachedBadge(modifier: Modifier = Modifier) {
    val colors = CouiPageDefaults.themeColors(CouiTheme.isDark)
    Box(
        modifier = modifier
            .clip(CouiShape(6.dp, 2f))
            .background(colors.card)
            .padding(horizontal = 5.dp, vertical = 2.dp),
    ) {
        CouiText(
            text = stringResource(Res.string.offline_state_done),
            kind = CouiTextKind.GroupFooter,
            color = colors.accent,
            maxLines = 1,
        )
    }
}