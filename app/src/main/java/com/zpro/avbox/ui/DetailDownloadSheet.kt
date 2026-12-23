@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package com.zpro.avbox.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zpro.avbox.R
import com.zpro.avbox.ui.theme.ChipNoBorder
import com.zpro.avbox.ui.theme.chipWhite
import com.zpro.avbox.ui.components.AVBoxAlertDialog
import com.zpro.avbox.ui.components.AVBoxBottomSheet
import com.zpro.avbox.ui.components.AVBoxDialogButton
import com.zpro.avbox.ui.components.LocalSheetDismissThen

private const val DownloadSheetHeightFraction = 0.62f

/** 芯片行统一的下边距（行内芯片不再有 48dp 热区留白）。 */
private val SheetChipRowBottom = 8.dp

private const val DownloadGridMaxColumns = 4

/**
 * 详情页「下载」弹层：多选集数入队离线缓存。
 *
 * 交互与选集 sheet 对齐（分组 chip + 四列网格），额外提供「全选 / 反选 / 仅当前集」，
 * 已缓存完成、以及任务已入队未完成的集都显示为不可选。
 */
@Composable
internal fun DetailDownloadSheet(vm: DetailViewModel) {
    val show by vm.offlineSheet.collectAsStateWithLifecycle()
    val notice by vm.offlineNotice.collectAsStateWithLifecycle()
    val cachedIndices by vm.offlineCachedIndices.collectAsStateWithLifecycle()
    val queuedIndices by vm.offlineQueuedIndices.collectAsStateWithLifecycle()

    if (notice) {
        OfflineNoticeDialog(
            onAccept = { vm.acceptOfflineNotice() },
            onDismiss = { vm.dismissOfflineNotice() },
        )
        return
    }
    if (!show) return

    val vodUi by vm.vodUi.collectAsStateWithLifecycle()
    // 订阅净化开关版本号：弹窗开着时点「净化」，标签要立刻换名（否则得关掉重开）。
    val cleanEpoch by vm.cleanEpoch.collectAsStateWithLifecycle()
    val info = vodUi?.info ?: return
    val flag = info.playFlag
    val episodes = info.seriesMap?.get(flag).orEmpty()
    if (episodes.isEmpty()) return
    val playIndex = info.playIndex

    var selected by remember(flag, info.id) { mutableStateOf<Set<Int>>(emptySet()) }
    val gridState = rememberLazyGridState()

    /** 可选集：已缓存完成与已入队未完成的都不再参与全选/反选。 */
    val selectable = remember(episodes, cachedIndices, queuedIndices) {
        episodes.indices.filter { it !in cachedIndices && it !in queuedIndices }
    }
    /**
     * 网格展示顺序：跟随详情页的「倒序」开关。
     *
     * ⚠️ 只反转**排列**，集号仍然是源站下标 —— 选中集、`cachedIndices`、`playIndex`
     * 全按源站集号表达，反转只影响显示先后。若直接反转 `episodes` 再取下标，
     * 勾选会落到别的集上（同选集面板里踩过的坑）。
     */
    // `cleanEpoch` 参与 key：弹窗开着时切「净化」，标签名要立即重算
    //（`gridItemsIndexed` 的 key 没变时不会重新求值内容）。
    val displayIndices = remember(episodes, info.reverseSort, cleanEpoch) {
        if (info.reverseSort) episodes.indices.reversed().toList() else episodes.indices.toList()
    }
    // 净化歧义数字（裸 720/480/576）要结合同一线路的上下集名判断。
    val episodeNames = remember(episodes) { episodes.map { it.name } }
    val groupCount = when {
        episodes.size > 400 -> 120
        episodes.size > 100 -> 60
        else -> 20
    }
    val groups = remember(episodes.size, groupCount) {
        if (episodes.size <= groupCount) {
            emptyList()
        } else {
            val result = ArrayList<String>()
            var index = 0
            while (index < episodes.size) {
                val end = minOf(index + groupCount, episodes.size)
                result.add("${index + 1} - $end")
                index += groupCount
            }
            result
        }
    }
    // 分组照着**展示位置**切，所以初始定位要换算：先把当前集映射到展示位置，再除以组大小。
    // 倒序时源站集号与展示位置正好互补（n-1-index），直接用集号会落到对称的另一组。
    var selectedGroup by rememberSaveable(flag, info.id, info.reverseSort) {
        val total = displayIndices.size
        val position = displayIndices.indexOf(playIndex).takeIf { it >= 0 } ?: 0
        mutableStateOf(
            if (total <= 0) 0 else (position / groupCount).coerceIn(0, (groups.size - 1).coerceAtLeast(0)),
        )
    }
    // 打开弹窗即定位到当前集（不只是高亮分组 chip）：网格铺的是整条剧集，
    // 不滚动会停在第一集，长剧集要手动翻很久。滚动位置用**展示位置**换算，
    // 倒序时集号与位置互补，直接拿集号会落到对称的那一集。
    LaunchedEffect(flag, info.id, info.reverseSort, episodes.size) {
        val position = displayIndices.indexOf(playIndex)
        if (position >= 0) gridState.scrollToItem(position)
    }
    val maxNameLength = remember(episodes) { episodes.maxOfOrNull { it.name?.length ?: 0 } ?: 0 }
    val columns = when {
        maxNameLength <= 4 -> DownloadGridMaxColumns
        maxNameLength <= 12 -> 2
        else -> 1
    }

    AVBoxBottomSheet(
        onDismissRequest = { vm.closeOfflineSheet() },
        title = if (info.name.isNullOrEmpty()) {
            stringResource(R.string.offline_download_title)
        } else {
            stringResource(R.string.offline_download_title_of, info.name.orEmpty())
        },
        isScrollable = false,
        modifier = Modifier.fillMaxHeight(DownloadSheetHeightFraction),
        cancelText = stringResource(R.string.common_cancel),
        confirmText = if (selected.isEmpty()) {
            stringResource(R.string.offline_download_confirm)
        } else {
            stringResource(R.string.offline_download_confirm_count, selected.size)
        },
        confirmEnabled = selected.isNotEmpty(),
        // 未选择剧集时不再隐藏按钮，而是显示为禁用态（需求：也显示下载按钮为禁用）。
        confirmDisabled = selected.isEmpty(),
        onConfirm = { vm.enqueueOfflineDownload(selected.toList()) },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 芯片默认被撑到 48dp 触摸热区（可见只有 32/40dp），会凭空多出上下各 8dp 留白，
            // 让「标题→第一行」「全选行→分组行」的视觉间距对不上。这里关掉热区补偿，
            // 行与行之间只保留统一的下边距 + 网格自身的 spacing。
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                LazyRow(
                    modifier = Modifier.padding(bottom = SheetChipRowBottom),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = selectable.isNotEmpty() && selectable.all { it in selected },
                            onClick = {
                                selected = if (selectable.isNotEmpty() && selectable.all { it in selected }) {
                                    emptySet()
                                } else {
                                    selectable.toSet()
                                }
                            },
                            label = { Text(stringResource(R.string.offline_select_all)) },
                            shape = RoundedCornerShape(20.dp),
                            colors = chipWhite(),
                            border = ChipNoBorder,
                        )
                    }
                    item {
                        FilterChip(
                            selected = false,
                            onClick = { selected = selectable.filterNot { it in selected }.toSet() },
                            label = { Text(stringResource(R.string.offline_select_invert)) },
                            shape = RoundedCornerShape(20.dp),
                            colors = chipWhite(),
                            border = ChipNoBorder,
                        )
                    }
                    item {
                        FilterChip(
                            selected = playIndex in selected,
                            onClick = { selected = if (playIndex in selectable) setOf(playIndex) else emptySet() },
                            label = { Text(stringResource(R.string.offline_select_current)) },
                            shape = RoundedCornerShape(20.dp),
                            colors = chipWhite(),
                            border = ChipNoBorder,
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
                                onClick = { selectedGroup = index },
                                label = { Text(label) },
                                shape = RoundedCornerShape(20.dp),
                                colors = chipWhite(),
                                border = ChipNoBorder,
                            )
                        }
                    }
                }
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        bottom = 8.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    gridItemsIndexed(displayIndices) { _, index ->
                        val episode = episodes[index]
                        // 已缓存完成 / 任务已在队列里：都不可再选（再入队只会把任务重置回等待态）。
                        val locked = index in cachedIndices || index in queuedIndices
                        val checked = index in selected
                        FilterChip(
                            selected = checked || locked,
                            enabled = !locked,
                            onClick = {
                                selected = if (checked) selected - index else selected + index
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp),
                            label = {
                                Text(
                                    // 展示名跟随「净化」开关；选中的下标仍是源站集号。
                                    text = vm.displayEpisodeName(episode.name, episodeNames, index) ?: (index + 1).toString(),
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
                            // 集号按钮：白底黑字，选中/已缓存走主题色实底（不加描边，避免脏）
                            colors = chipWhite(),
                            border = ChipNoBorder,
                        )
                    }
                }
                Spacer(
                    modifier = Modifier
                        .height(WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding() + 12.dp),
                )
            }
        }
    }
}

@Composable
private fun OfflineNoticeDialog(onAccept: () -> Unit, onDismiss: () -> Unit) {
    AVBoxAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.offline_notice_title)) },
        text = { Text(stringResource(R.string.offline_notice_message)) },
        confirmButton = {
            val dismissThen = LocalSheetDismissThen.current
            AVBoxDialogButton(
                text = stringResource(R.string.offline_notice_accept),
                onClick = { dismissThen { onAccept() } },
                modifier = Modifier.fillMaxWidth(),
                emphasized = true,
            )
        },
        dismissButton = {
            val dismissThen = LocalSheetDismissThen.current
            AVBoxDialogButton(
                text = stringResource(R.string.common_cancel),
                onClick = { dismissThen { onDismiss() } },
                modifier = Modifier.fillMaxWidth(),
            )
        },
    )
}
