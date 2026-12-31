package com.github.avbox.osc.ui.page

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.github.avbox.osc.ui.WindowSize
import com.github.avbox.osc.ui.components.CouiMediaProgressBar
import com.github.avbox.osc.ui.components.CouiMediaProgressHeight
import com.github.avbox.osc.ui.components.CouiMediaProgressLabel
import com.github.avbox.osc.ui.components.CouiSelectBadge
import com.github.avbox.osc.ui.components.VodPoster
import com.github.avbox.osc.ui.components.couiOnAccent
import com.github.avbox.osc.ui.components.couiSettingsPageColors
import com.github.avbox.osc.ui.components.motionEffectsSpec
import com.github.avbox.osc.ui.components.motionSpatialSpec
import com.github.avbox.osc.util.TimeAgoUnit
import com.github.avbox.osc.util.timeAgoValueOf
import com.github.avbox.shared.ui.resources.*
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text as CouiText
import com.itos.coui.theme.CouiTheme
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

private val OfflineCardShape = CouiShape(24.dp, 2.5f)

private val OfflinePosterShape = CouiShape(12.dp, 2.5f)

private val OfflinePlayBadgeSize = 34.dp

private val OfflinePlayIconSize = 22.dp

private const val OfflineMetaSeparator = " · "

private const val OfflineMinuteMs = 60_000L

/** 缓存卡片 → 记录页分段卡片（共享层模型）。 */
internal fun OfflineCard.toRecord() = RecordsOfflineCard(
    groupKey = group.groupKey,
    vodName = group.vodName,
    vodPic = group.vodPic,
    sourceKey = group.sourceKey,
    sourceName = sourceName,
    flag = group.flag,
    doneCount = group.doneCount,
    episodeCount = group.episodeCount,
    sizeText = sizeText,
    fraction = fraction,
    indeterminate = indeterminate,
    running = running,
    waiting = waiting,
    updateTime = group.updateTime,
)

/** 缓存分段网格：与历史 / 收藏网格同一套分栏与滚动参数。 */
@Composable
internal fun CouiRecordsOfflineGrid(
    cards: List<RecordsOfflineCard>,
    placementAnim: Boolean,
    listState: LazyGridState,
    editMode: Boolean,
    selected: Set<String>,
    onToggleSelected: (String) -> Unit,
    onRequestDelete: (RecordsOfflineCard) -> Unit,
    onOpenItem: (RecordsOfflineCard) -> Unit,
    contentPadding: PaddingValues,
    navStart: Dp,
    navBottom: Dp,
) {
    val effectsSpec = motionEffectsSpec<Float>()
    val spatialSpec = motionSpatialSpec<IntOffset>()
    val nowMs = rememberOfflineMinuteTick()
    val gridPadding = remember(contentPadding, navStart, navBottom) {
        CouiGridPadding(contentPadding, 16.dp + navStart, 16.dp, 8.dp + navBottom)
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val columns = WindowSize.rowColumns((maxWidth - 32.dp - navStart).value.toInt(), 3)
        LazyVerticalGrid(
            state = listState,
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = gridPadding,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(cards, key = { _, card -> card.groupKey }) { _, card ->
                val groupKey = card.groupKey
                OfflineGroupCard(
                    card = card,
                    nowMs = nowMs,
                    editMode = editMode,
                    selected = groupKey in selected,
                    modifier = Modifier.animateItem(
                        fadeInSpec = effectsSpec,
                        placementSpec = if (placementAnim) spatialSpec else null,
                        fadeOutSpec = effectsSpec,
                    ),
                    onClick = {
                        if (editMode) onToggleSelected(groupKey) else onOpenItem(card)
                    },
                    onLongClick = {
                        if (editMode) onToggleSelected(groupKey) else onRequestDelete(card)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OfflineGroupCard(
    card: RecordsOfflineCard,
    nowMs: Long,
    editMode: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val dark = CouiTheme.isDark
    val colors = couiSettingsPageColors(dark)
    val interaction = remember { MutableInteractionSource() }
    val stateLabel = when {
        card.running -> stringResource(Res.string.offline_state_downloading)
        card.waiting -> stringResource(Res.string.offline_state_waiting)
        else -> ""
    }
    val progressText = listOf(
        stringResource(
            Res.string.offline_card_episodes,
            card.doneCount,
            card.episodeCount,
            card.sizeText,
        ),
        stateLabel,
    ).filter { it.isNotEmpty() }.joinToString(OfflineMetaSeparator)
    val timeText = offlineTimeAgo(card.updateTime, nowMs)
    val metaText = listOf(timeText, card.sourceName, card.flag)
        .filter { it.isNotEmpty() }
        .joinToString(OfflineMetaSeparator)
    val active = card.running || card.waiting
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(OfflineCardShape)
            .background(colors.card)
            .couiButtonFeedback(dark, interaction, true)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(64.dp)
                .aspectRatio(2f / 3f),
        ) {
            VodPoster(
                name = card.vodName,
                pic = card.vodPic,
                year = 0,
                sourceKey = card.sourceKey,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(OfflinePosterShape),
            )
            if (editMode) {
                CouiSelectBadge(
                    selected = selected,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            CouiText(
                text = card.vodName,
                kind = CouiTextKind.ItemTitle,
                color = colors.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            CouiText(
                text = progressText,
                kind = CouiTextKind.ItemSummary,
                color = colors.summary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                CouiMediaProgressBar(
                    progress = if (card.indeterminate) 0f else card.fraction,
                    modifier = Modifier
                        .weight(1f)
                        .height(CouiMediaProgressHeight),
                )
                if (!card.indeterminate && active) {
                    Spacer(modifier = Modifier.width(8.dp))
                    CouiMediaProgressLabel(
                        stringResource(
                            Res.string.offline_card_progress,
                            (card.fraction * 100).roundToInt(),
                        ),
                    )
                }
            }
            if (metaText.isNotEmpty()) {
                CouiText(
                    text = metaText,
                    kind = CouiTextKind.ItemSummary,
                    color = colors.summary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .size(OfflinePlayBadgeSize)
                .clip(CircleShape)
                .background(if (active) colors.divider else colors.accent),
            contentAlignment = Alignment.Center,
        ) {
            if (active) {
                Icon(
                    painter = painterResource(Res.drawable.ic_offline_downloading),
                    contentDescription = stateLabel,
                    tint = colors.accent,
                    modifier = Modifier.size(OfflinePlayIconSize),
                )
            } else {
                Image(
                    painter = painterResource(Res.drawable.player_ic_play),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(couiOnAccent(colors.accent)),
                    modifier = Modifier.size(OfflinePlayIconSize),
                )
            }
        }
    }
}

@Composable
private fun rememberOfflineMinuteTick(): Long {
    val nowMs = remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(OfflineMinuteMs - System.currentTimeMillis() % OfflineMinuteMs)
            nowMs.value = System.currentTimeMillis()
        }
    }
    return nowMs.value
}

@Composable
private fun offlineTimeAgo(atMs: Long, nowMs: Long): String {
    if (atMs <= 0L) return ""
    val ago = timeAgoValueOf(atMs, nowMs)
    return when (ago.unit) {
        TimeAgoUnit.JustNow -> stringResource(Res.string.time_ago_just_now)
        TimeAgoUnit.Minutes -> stringResource(Res.string.time_ago_minutes, ago.value)
        TimeAgoUnit.Hours -> stringResource(Res.string.time_ago_hours, ago.value)
        TimeAgoUnit.Days -> stringResource(Res.string.time_ago_days, ago.value)
        TimeAgoUnit.Months -> stringResource(Res.string.time_ago_months, ago.value)
    }
}
