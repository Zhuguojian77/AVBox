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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zpro.avbox.R
import com.zpro.avbox.ui.components.AVBoxAlertDialog
import com.zpro.avbox.ui.components.AVBoxBottomSheet
import com.zpro.avbox.ui.components.LocalSheetDismiss
import com.zpro.avbox.ui.components.LocalSheetDismissThen
import com.zpro.avbox.ui.theme.filterChipColors
import androidx.compose.material3.TextButton

private const val DownloadSheetHeightFraction = 0.62f

private const val DownloadGridMaxColumns = 4

/**
 * 详情页「下载」弹层：多选集数入队离线缓存。
 *
 * 交互与选集 sheet 对齐（分组 chip + 四列网格），额外提供「全选 / 反选 / 仅当前集」，
 * 已缓存完成的集显示为不可选。
 */
@Composable
internal fun DetailDownloadSheet(vm: DetailViewModel) {
    val show by vm.offlineSheet.collectAsStateWithLifecycle()
    val notice by vm.offlineNotice.collectAsStateWithLifecycle()
    val cachedIndices by vm.offlineCachedIndices.collectAsStateWithLifecycle()

    if (notice) {
        OfflineNoticeDialog(
            onAccept = { vm.acceptOfflineNotice() },
            onDismiss = { vm.dismissOfflineNotice() },
        )
        return
    }
    if (!show) return

    val vodUi by vm.vodUi.collectAsStateWithLifecycle()
    val info = vodUi?.info ?: return
    val flag = info.playFlag
    val episodes = info.seriesMap?.get(flag).orEmpty()
    if (episodes.isEmpty()) return
    val playIndex = info.playIndex

    var selected by remember(flag, info.id) { mutableStateOf<Set<Int>>(emptySet()) }
    val gridState = rememberLazyGridState()

    val selectable = remember(episodes, cachedIndices) {
        episodes.indices.filter { it !in cachedIndices }
    }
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
    var selectedGroup by rememberSaveable(flag, info.id) { mutableStateOf(playIndex.coerceAtLeast(0) / groupCount) }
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
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            LazyRow(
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
                        colors = MaterialTheme.colorScheme.filterChipColors(),
                    )
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = { selected = selectable.filterNot { it in selected }.toSet() },
                        label = { Text(stringResource(R.string.offline_select_invert)) },
                        shape = RoundedCornerShape(20.dp),
                        colors = MaterialTheme.colorScheme.filterChipColors(),
                    )
                }
                item {
                    FilterChip(
                        selected = playIndex in selected,
                        onClick = { selected = if (playIndex in selectable) setOf(playIndex) else emptySet() },
                        label = { Text(stringResource(R.string.offline_select_current)) },
                        shape = RoundedCornerShape(20.dp),
                        colors = MaterialTheme.colorScheme.filterChipColors(),
                    )
                }
            }
            if (groups.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(groups) { index, label ->
                        FilterChip(
                            selected = index == selectedGroup,
                            onClick = { selectedGroup = index },
                            label = { Text(label) },
                            shape = RoundedCornerShape(20.dp),
                            colors = MaterialTheme.colorScheme.filterChipColors(),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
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
                gridItemsIndexed(episodes) { index, episode ->
                    val cached = index in cachedIndices
                    val checked = index in selected
                    FilterChip(
                        selected = checked || cached,
                        enabled = !cached,
                        onClick = {
                            selected = if (checked) selected - index else selected + index
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp),
                        label = {
                            Text(
                                text = episode.name ?: (index + 1).toString(),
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues()
                            .calculateBottomPadding() + 12.dp,
                    ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 取消必须真正关闭 sheet：`dismissThen {}` 传的是非 null action，
                // 那个分支只执行 action、不会调用 `onDismissRequest()` ⇒ `show` 仍是 true，
                // 弹窗关掉后立刻重建，表现为点取消后页面卡死。
                val dismiss = LocalSheetDismiss.current
                val dismissThen = LocalSheetDismissThen.current
                TextButton(onClick = { dismiss() }) {
                    Text(stringResource(R.string.common_cancel))
                }
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    enabled = selected.isNotEmpty(),
                    onClick = {
                        val indices = selected.toList()
                        dismissThen { vm.enqueueOfflineDownload(indices) }
                    },
                ) {
                    Text(
                        if (selected.isEmpty()) {
                            stringResource(R.string.offline_download_confirm)
                        } else {
                            stringResource(R.string.offline_download_confirm_count, selected.size)
                        },
                    )
                }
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
            TextButton(onClick = { dismissThen { onAccept() } }) {
                Text(stringResource(R.string.offline_notice_accept))
            }
        },
        dismissButton = {
            val dismissThen = LocalSheetDismissThen.current
            TextButton(onClick = { dismissThen { onDismiss() } }) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
