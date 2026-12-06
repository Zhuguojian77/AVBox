package com.zpro.avbox.ui.page

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.data.OfflineGroupState
import com.zpro.avbox.offline.OfflineStorage
import com.zpro.avbox.ui.components.VodPoster
import com.zpro.avbox.ui.theme.cardContainer
import com.zpro.avbox.util.TimeAgoUnit
import com.zpro.avbox.util.timeAgoValueOf
import kotlin.math.roundToInt

/**
 * 缓存卡片行：**排版参数与 [HistoryRow] 逐项对齐**（22dp 卡片圆角 / 64dp 海报 / 12dp 海报圆角 /
 * 四段文字 / 34dp 右侧圆钮），只是文案换成缓存口径。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OfflineRow(
    card: OfflineCard,
    nowMs: Long,
    editMode: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val group = card.group
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(OfflineCardCorner),
        color = MaterialTheme.colorScheme.cardContainer,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(OfflineCardCorner))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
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
                    name = group.vodName,
                    pic = group.vodPic,
                    year = 0,
                    sourceKey = group.sourceKey,
                    tmdbCacheOnly = true,
                    altName = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(OfflinePosterCorner)),
                )
                if (editMode) {
                    SelectCircle(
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
                Text(
                    text = group.vodName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val stateLabel = when (card.state) {
                    OfflineGroupState.DOWNLOADING -> stringResource(R.string.offline_state_downloading)
                    OfflineGroupState.WAITING -> stringResource(R.string.offline_state_waiting)
                    OfflineGroupState.NONE -> ""
                }
                Text(
                    text = listOfNotNull(
                        stringResource(
                            R.string.offline_card_episodes,
                            card.doneCount,
                            card.episodeCount,
                            OfflineStorage.formatSize(card.totalBytes),
                        ),
                        stateLabel.takeIf { it.isNotEmpty() },
                    ).joinToString(OfflineMetaSeparator),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val barProgress = card.fraction.coerceIn(0f, 1f)
                val barColor = MaterialTheme.colorScheme.primary
                val progressAnim = remember { Animatable(barProgress) }
                LaunchedEffect(barProgress) {
                    // 首帧直接到位：卡片被 LazyColumn 回收后重建（切 tab 回来）时会重播
                    // 「0 → 当前值」的填充动画，看起来像进度条又在走，容易被误读成在下载
                    progressAnim.animateTo(barProgress, ProgressIndicatorDefaults.ProgressAnimationSpec)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 进度只对「下载中」有意义：等待中/已完成都没有真实推进，画个会动的
                    // 不确定进度条会被误读成正在下（已去掉所有循环动画）。
                    if (card.state == OfflineGroupState.DOWNLOADING && card.indeterminate) {
                        // 总量未知：不确定进度，右侧不显示百分比（说 0% 或 100% 都是错的）
                        LinearProgressIndicator(
                            modifier = Modifier
                                .weight(1f)
                                .height(5.dp),
                            color = barColor,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { progressAnim.value },
                            modifier = Modifier
                                .weight(1f)
                                .height(5.dp),
                            color = barColor,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            drawStopIndicator = {},
                        )
                        // 百分比在下载中/等待中都显示：否则「等待 → 下载」时右侧突然多出一段文字，
                        // 视觉上又是一次跳动
                        if (card.state != OfflineGroupState.NONE) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(
                                    R.string.offline_card_progress,
                                    (card.fraction * 100).roundToInt(),
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = barColor,
                            )
                        }
                    }
                }
                val timeText = offlineTimeAgo(group.updateTime, nowMs)
                val flagText = group.flag
                val metaText = listOf(timeText, card.sourceName, flagText)
                    .filter { it.isNotEmpty() }
                    .joinToString(OfflineMetaSeparator)
                if (metaText.isNotEmpty()) {
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    .background(
                        if (card.state != OfflineGroupState.NONE) {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                when (card.state) {
                    // 下载中与等待中**用同一个图标、同一套配色**，只靠文案区分状态。
                    // 换成两个图标会在「等待 → 开始下载」那一帧出现可见的切换闪动。
                    OfflineGroupState.DOWNLOADING,
                    OfflineGroupState.WAITING,
                    -> Icon(
                        painter = painterResource(R.drawable.ic_offline_downloading),
                        contentDescription = stringResource(
                            if (card.state == OfflineGroupState.DOWNLOADING) {
                                R.string.offline_state_downloading
                            } else {
                                R.string.offline_state_waiting
                            },
                        ),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(OfflinePlayIconSize),
                    )

                    OfflineGroupState.NONE -> Image(
                        painter = painterResource(R.drawable.player_ic_play),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onPrimary),
                        modifier = Modifier.size(OfflinePlayIconSize),
                    )
                }
            }
        }
    }
}

private val OfflineCardCorner = 22.dp

private val OfflinePosterCorner = 12.dp

private val OfflinePlayBadgeSize = 34.dp

private val OfflinePlayIconSize = 22.dp

private const val OfflineMetaSeparator = " · "

@Composable
private fun offlineTimeAgo(atMs: Long, nowMs: Long): String {
    if (atMs <= 0L) return ""
    val ago = timeAgoValueOf(atMs, nowMs)
    return when (ago.unit) {
        TimeAgoUnit.JustNow -> stringResource(R.string.time_ago_just_now)
        TimeAgoUnit.Minutes -> stringResource(R.string.time_ago_minutes, ago.value)
        TimeAgoUnit.Hours -> stringResource(R.string.time_ago_hours, ago.value)
        TimeAgoUnit.Days -> stringResource(R.string.time_ago_days, ago.value)
        TimeAgoUnit.Months -> stringResource(R.string.time_ago_months, ago.value)
    }
}
