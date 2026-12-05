@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package com.zpro.avbox.ui.page

import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zpro.avbox.R
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.offline.OfflineStorage
import com.zpro.avbox.ui.components.AppTopBarScaffold
import com.zpro.avbox.ui.components.AVBoxAlertDialog
import com.zpro.avbox.ui.components.DownloadFlowIcon
import com.zpro.avbox.ui.components.LoadState
import com.zpro.avbox.ui.components.LoadStateBox
import com.zpro.avbox.ui.components.LocalSheetDismissThen
import com.zpro.avbox.ui.components.TopBarActionBox
import com.zpro.avbox.ui.components.VodPoster
import com.zpro.avbox.ui.theme.cardContainer
import kotlin.math.roundToInt

/** 百分比文字的固定宽度：留空时也占位，避免卡片高度在「解析中 ↔ 下载中」之间跳变 */
private val ProgressPercentMinWidth = 38.dp

@Composable
fun OfflineSeriesScreen(
    groupKey: String,
    fallbackTitle: String,
    onNavigateBack: () -> Unit,
    onPlay: (String, Int) -> Unit,
) {
    val vm: OfflineSeriesViewModel = viewModel()
    LaunchedEffect(groupKey) { vm.bind(groupKey, fallbackTitle) }
    LaunchedEffect(vm) { vm.onEmpty = onNavigateBack }
    val rows by vm.rows.collectAsStateWithLifecycle()
    val title by vm.title.collectAsStateWithLifecycle()
    val sourceName by vm.sourceName.collectAsStateWithLifecycle()
    val doneCount by vm.doneCount.collectAsStateWithLifecycle()
    val totalBytes by vm.totalBytes.collectAsStateWithLifecycle()
    val pausedAll by vm.pausedAll.collectAsStateWithLifecycle()
    var confirmDeleteAll by remember { mutableStateOf(false) }
    var confirmDeleteEpisode by remember { mutableStateOf<OfflineEpisodeRow?>(null) }

    AppTopBarScaffold(
        titleContent = {
            Text(
                text = title.ifEmpty { stringResource(R.string.offline_tab) },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            TopBarActionBox(
                R.drawable.ic_arrow_left,
                stringResource(R.string.common_back),
                onClick = onNavigateBack,
            )
        },
        actions = {
            if (rows.isNotEmpty()) {
                TopBarActionBox(
                    R.drawable.ic_delete,
                    stringResource(R.string.offline_delete_title),
                    onClick = { confirmDeleteAll = true },
                )
            }
        },
    ) { topPad, navBottom ->
        when {
            rows.isEmpty() -> LoadStateBox(
                state = LoadState.Empty,
                emptyText = stringResource(R.string.offline_empty),
                errorText = "",
                retryText = "",
                emptyIconRes = R.drawable.ic_empty_record,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = navBottom),
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = topPad + 8.dp,
                    bottom = 16.dp + navBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "header") {
                    // 「有活干」才显示全部暂停：没有等待/下载中的条目时，暂停无意义
                    // （`pausedAll` 只是全局开关，默认 false，直接拿它判会永远显示「全部暂停」）
                    val hasRunnable = rows.any { row ->
                        row.episode.status == OfflineEpisode.STATUS_WAITING ||
                            row.episode.status == OfflineEpisode.STATUS_DOWNLOADING ||
                            row.episode.status == OfflineEpisode.STATUS_RESOLVING
                    }
                    // 全部下完 → 显示「全部播放」；否则在有活时显示暂停、无活时显示开始
                    val allDone = rows.isNotEmpty() &&
                        rows.all { it.episode.status == OfflineEpisode.STATUS_DONE }
                    SeriesHeader(
                        row = rows.first(),
                        title = title,
                        sourceName = sourceName,
                        doneCount = doneCount,
                        episodeCount = rows.size,
                        totalBytes = totalBytes,
                        showPauseAll = hasRunnable && !pausedAll,
                        allDone = allDone,
                        onPlayAll = {
                            val index = rows.firstOrNull {
                                it.episode.status == OfflineEpisode.STATUS_DONE
                            }?.episode?.episodeIndex
                            if (index != null) onPlay(groupKey, index)
                        },
                        onResumeAll = { vm.resumeAll() },
                        onPauseAll = { vm.pauseAll() },
                    )
                }
                items(rows, key = { it.episode.id }) { row ->
                    EpisodeCacheRow(
                        row = row,
                        onClick = {
                            if (row.episode.status == OfflineEpisode.STATUS_DONE) {
                                onPlay(groupKey, row.episode.episodeIndex)
                            } else {
                                handleAction(vm, row)
                            }
                        },
                        onLongClick = { confirmDeleteEpisode = row },
                        onAction = { handleAction(vm, row) },
                    )
                }
            }
        }
    }

    if (confirmDeleteAll) {
        AVBoxAlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text(stringResource(R.string.offline_delete_title)) },
            text = { Text(stringResource(R.string.offline_delete_message, title)) },
            confirmButton = {
                val dismissThen = LocalSheetDismissThen.current
                TextButton(onClick = {
                    dismissThen {
                        vm.deleteGroup()
                        confirmDeleteAll = false
                        onNavigateBack()
                    }
                }) {
                    Text(stringResource(R.string.common_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    confirmDeleteEpisode?.let { row ->
        AVBoxAlertDialog(
            onDismissRequest = { confirmDeleteEpisode = null },
            title = { Text(stringResource(R.string.offline_delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.offline_delete_episode_message,
                        row.episode.episodeName ?: stringResource(R.string.common_unnamed),
                    ),
                )
            },
            confirmButton = {
                val dismissThen = LocalSheetDismissThen.current
                TextButton(onClick = {
                    val id = row.episode.id
                    dismissThen {
                        vm.delete(id)
                        confirmDeleteEpisode = null
                    }
                }) {
                    Text(stringResource(R.string.common_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteEpisode = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

private fun handleAction(vm: OfflineSeriesViewModel, row: OfflineEpisodeRow) {
    when (row.episode.status) {
        OfflineEpisode.STATUS_DOWNLOADING,
        OfflineEpisode.STATUS_RESOLVING,
        OfflineEpisode.STATUS_WAITING,
        -> vm.pause(row.episode.id)

        OfflineEpisode.STATUS_PAUSED,
        OfflineEpisode.STATUS_FAILED,
        -> vm.resume(row.episode.id)

        else -> Unit
    }
}

@Composable
private fun SeriesHeader(
    row: OfflineEpisodeRow,
    title: String,
    sourceName: String,
    doneCount: Int,
    episodeCount: Int,
    totalBytes: Long,
    showPauseAll: Boolean,
    allDone: Boolean,
    onPlayAll: () -> Unit,
    onResumeAll: () -> Unit,
    onPauseAll: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.cardContainer,
    ) {
        Row(modifier = Modifier.padding(12.dp)) {
            Box(
                modifier = Modifier
                    .width(72.dp)
                    .aspectRatio(2f / 3f),
            ) {
                VodPoster(
                    name = title,
                    pic = row.episode.vodPic,
                    year = 0,
                    sourceKey = row.episode.sourceKey,
                    tmdbCacheOnly = true,
                    altName = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp)),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(sourceName, row.episode.flag.orEmpty())
                    .filter { it.isNotEmpty() }
                    .joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Text(
                    text = stringResource(
                        R.string.offline_header_summary,
                        doneCount,
                        episodeCount,
                        OfflineStorage.formatSize(totalBytes),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                // 三态：全部下完 → 全部播放；有任务在跑 → 全部暂停；否则 → 全部开始
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when {
                        allDone -> HeaderAction(
                            iconRes = R.drawable.player_ic_play,
                            labelRes = R.string.offline_play_all,
                            onClick = onPlayAll,
                        )

                        showPauseAll -> HeaderAction(
                            iconRes = R.drawable.player_ic_pause,
                            labelRes = R.string.offline_pause_all,
                            onClick = onPauseAll,
                        )

                        else -> HeaderAction(
                            iconRes = R.drawable.player_ic_play,
                            labelRes = R.string.offline_start_all,
                            onClick = onResumeAll,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderAction(iconRes: Int, labelRes: Int, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeCacheRow(
    row: OfflineEpisodeRow,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAction: () -> Unit,
) {
    val episode = row.episode
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.cardContainer,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = episode.episodeName ?: (episode.episodeIndex + 1).toString(),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusText(row),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (episode.status == OfflineEpisode.STATUS_FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (row.showsProgressBar) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (row.indeterminate) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(4.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            )
                        } else {
                            LinearProgressIndicator(
                                progress = { row.progress },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(4.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                drawStopIndicator = {},
                            )
                        }
                        // 百分比常驻：解析中显示 0%（还没开始下），下载中显示实际比例。
                        // `indeterminate` 只发生在「已经在下载但拿不到总长」，那时百分比无意义。
                        Text(
                            text = if (row.indeterminate) {
                                stringResource(R.string.offline_progress_unknown)
                            } else {
                                (row.progress * 100).roundToInt().toString() + "%"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            modifier = Modifier
                                .widthIn(min = ProgressPercentMinWidth)
                                .padding(start = 8.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            when (episode.status) {
                OfflineEpisode.STATUS_DOWNLOADING,
                OfflineEpisode.STATUS_RESOLVING,
                OfflineEpisode.STATUS_WAITING,
                -> ActionBadge(
                    R.drawable.ic_episode_reverse,
                    R.string.offline_action_pause,
                    onAction,
                    // 等待队列里没在跑，不动；下载/解析时箭头循环下移
                    flowing = episode.status != OfflineEpisode.STATUS_WAITING,
                )

                // 已暂停/失败 → 「继续」用播放三角，语义比向下箭头清楚
                OfflineEpisode.STATUS_PAUSED,
                OfflineEpisode.STATUS_FAILED,
                -> ActionBadge(R.drawable.player_ic_play, R.string.offline_action_resume, onAction)

                OfflineEpisode.STATUS_DONE -> Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.player_ic_play),
                        contentDescription = stringResource(R.string.common_play),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }

                else -> Unit
            }
        }
    }
}

@Composable
private fun ActionBadge(
    iconRes: Int,
    labelRes: Int,
    onClick: () -> Unit,
    /** 下载/解析中：箭头循环下移，表示「数据正往下流」 */
    flowing: Boolean = false,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.IconButton(onClick = onClick, modifier = Modifier.size(34.dp)) {
            if (flowing) {
                DownloadFlowIcon(
                    iconRes = iconRes,
                    contentDescription = stringResource(labelRes),
                )
            } else {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = stringResource(labelRes),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun statusText(row: OfflineEpisodeRow): String {
    val episode = row.episode
    // 下载途中 downloadedBytes 还没落库，必须用实时字节（否则大小一直显示 0 B）
    val bytes = row.liveBytes
    val size = OfflineStorage.formatSize(bytes)
    val speed = OfflineStorage.formatSpeedText(row.speed)
    return when (episode.status) {
        OfflineEpisode.STATUS_WAITING -> stringResource(R.string.offline_state_waiting)
        OfflineEpisode.STATUS_RESOLVING -> stringResource(R.string.offline_state_resolving)
        // 只显示已下载大小，不显示「已下载 / 总量」：网盘源给不出总长，
        // 强行显示会让同一行文案时有时无。进度由进度条表达。
        OfflineEpisode.STATUS_DOWNLOADING -> when {
            speed.isNotEmpty() -> stringResource(R.string.offline_state_downloading_speed, size, speed)
            bytes > 0 -> stringResource(R.string.offline_state_downloading_size, size)
            else -> stringResource(R.string.offline_state_downloading)
        }

        // 一点都没下就暂停（等待中直接点暂停）时不显示「0 B」，只说「已暂停」
        OfflineEpisode.STATUS_PAUSED -> if (bytes > 0) {
            stringResource(R.string.offline_state_paused_size, size)
        } else {
            stringResource(R.string.offline_state_paused)
        }

        OfflineEpisode.STATUS_FAILED -> {
            val reason = episode.errMsg?.let { offlineFailureText(it) }
            if (reason.isNullOrEmpty()) {
                stringResource(R.string.offline_state_failed)
            } else {
                stringResource(R.string.offline_state_failed_reason, reason)
            }
        }

        OfflineEpisode.STATUS_DONE -> stringResource(
            R.string.offline_state_done_size,
            OfflineStorage.formatSize(episode.totalBytes),
        )

        else -> stringResource(R.string.offline_state_unknown)
    }
}

/** 引擎只落枚举名，这里映射为本地化文案。 */
@Composable
internal fun offlineFailureText(name: String): String {
    val res = when (name) {
        "SOURCE_MISSING" -> R.string.offline_fail_source_missing
        "SPIDER_UNAVAILABLE" -> R.string.offline_fail_spider
        "RAW_URL_EMPTY" -> R.string.offline_fail_raw_url_empty
        "PLAY_INFO_EMPTY" -> R.string.offline_fail_play_info_empty
        "RESOLVE_TIMEOUT" -> R.string.offline_fail_resolve_timeout
        "RESOLVE_ERROR" -> R.string.offline_fail_resolve_error
        "SNIFF_UNSUPPORTED" -> R.string.offline_fail_sniff_unsupported
        "PARSE_UNAVAILABLE" -> R.string.offline_fail_parse_unavailable
        "PARSE_HTTP_FAILED" -> R.string.offline_fail_parse_http
        "PARSE_RESULT_INVALID" -> R.string.offline_fail_parse_invalid
        "PLAYLIST_FETCH_FAILED" -> R.string.offline_fail_playlist_fetch
        "PLAYLIST_INVALID" -> R.string.offline_fail_playlist_invalid
        "PLAYLIST_LIVE_UNSUPPORTED" -> R.string.offline_fail_playlist_live
        "PLAYLIST_BYTERANGE_UNSUPPORTED" -> R.string.offline_fail_playlist_byterange
        "PLAYLIST_SAMPLE_AES_UNSUPPORTED" -> R.string.offline_fail_playlist_sample_aes
        "PLAYLIST_NO_SEGMENTS" -> R.string.offline_fail_playlist_no_segments
        "KEY_FETCH_FAILED" -> R.string.offline_fail_key_fetch
        "INIT_SEGMENT_FAILED" -> R.string.offline_fail_init_segment
        "SEGMENT_FAILED" -> R.string.offline_fail_segment
        "CONCAT_FAILED" -> R.string.offline_fail_concat
        "HTTP_FAILED" -> R.string.offline_fail_http
        "PLAYLIST_EXPIRED" -> R.string.offline_fail_playlist_expired
        "CONTENT_INVALID" -> R.string.offline_fail_content_invalid
        "STORAGE_UNAVAILABLE" -> R.string.offline_fail_storage
        "WIFI_REQUIRED" -> R.string.offline_wifi_required
        else -> R.string.offline_fail_unknown
    }
    return stringResource(res)
}
