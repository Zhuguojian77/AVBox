package com.zpro.avbox.ui.page

import com.zpro.avbox.api.AppBootstrap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zpro.avbox.R
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.VodCollect
import com.zpro.avbox.ui.OfflineSeriesActivity
import com.zpro.avbox.ui.components.AppTopBarScaffold
import com.zpro.avbox.ui.components.CapsuleSegmentedButton
import com.zpro.avbox.ui.components.ProvideTmdbPosterLookup
import com.zpro.avbox.ui.components.SegmentOption
import kotlinx.coroutines.flow.drop

/** 分段顺序即展示顺序（缓存居中）；添加新分段时插在这里，不要改已有项的先后 */
private enum class RecordsMode {
    History,
    Offline,
    Collect,
}

private sealed interface RecordsDialog {
    data object ClearHistory : RecordsDialog
    data object ClearCollect : RecordsDialog
    data object DeleteSelectedHistory : RecordsDialog
    data object DeleteSelectedCollect : RecordsDialog
    data class DeleteHistoryItem(val item: VodInfo) : RecordsDialog
    data class DeleteCollectItem(val item: VodCollect) : RecordsDialog
    data object ClearOffline : RecordsDialog
    data object DeleteSelectedOffline : RecordsDialog
    data class DeleteOfflineGroup(val card: OfflineCard) : RecordsDialog
}

@Composable
fun RecordsPage(
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val context = LocalContext.current
    val historyVm: HistoryViewModel = viewModel()
    val collectVm: CollectViewModel = viewModel()
    val offlineVm: OfflineViewModel = viewModel()

    val navStart = contentPadding.calculateStartPadding(LocalLayoutDirection.current)
    val navBottom = contentPadding.calculateBottomPadding()

    val historyItems by historyVm.items.collectAsStateWithLifecycle()
    val historyIncognito by historyVm.incognito.collectAsStateWithLifecycle()
    val collectItems by collectVm.items.collectAsStateWithLifecycle()
    val offlineCards by offlineVm.cards.collectAsStateWithLifecycle()

    var mode by rememberSaveable { mutableStateOf(RecordsMode.History) }
    val historyEdit by historyVm.editMode.collectAsStateWithLifecycle()
    val historySelected by historyVm.selected.collectAsStateWithLifecycle()
    val collectEdit by collectVm.editMode.collectAsStateWithLifecycle()
    val collectSelected by collectVm.selected.collectAsStateWithLifecycle()
    val offlineEdit by offlineVm.editMode.collectAsStateWithLifecycle()
    val offlineSelected by offlineVm.selected.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<RecordsDialog?>(null) }

    val historyListState = rememberLazyGridState()
    val collectListState = rememberLazyGridState()
    val offlineListState = rememberLazyGridState()

    val isHistory = mode == RecordsMode.History
    val editing = when (mode) {
        RecordsMode.History -> historyEdit
        RecordsMode.Collect -> collectEdit
        RecordsMode.Offline -> offlineEdit
    }
    val canEdit = when (mode) {
        RecordsMode.History -> !historyIncognito && historyItems.isNotEmpty()
        RecordsMode.Collect -> collectItems.isNotEmpty()
        RecordsMode.Offline -> offlineCards.isNotEmpty()
    }
    val selectedCount = when (mode) {
        RecordsMode.History -> historySelected.size
        RecordsMode.Collect -> collectSelected.size
        RecordsMode.Offline -> offlineSelected.size
    }

    fun exitEdit() {
        historyVm.exitEdit()
        collectVm.exitEdit()
        offlineVm.exitEdit()
    }

    BackHandler(enabled = editing) { exitEdit() }

    LaunchedEffect(mode) {
        exitEdit()
        dialog = null
    }

    LaunchedEffect(historyItems) {
        historyVm.pruneSelection(historyItems.map { HistoryViewModel.key(it) }.toSet())
    }

    LaunchedEffect(collectItems) {
        collectVm.pruneSelection(collectItems.map { it.id }.toSet())
    }

    var historyScrollPending by remember { mutableStateOf(false) }

    LaunchedEffect(historyVm) {
        historyVm.scrollSignal.drop(1).collect { historyScrollPending = true }
    }
    LaunchedEffect(mode, historyScrollPending) {
        if (mode == RecordsMode.History && historyScrollPending) {
            historyScrollPending = false
            if (historyVm.items.value.isNotEmpty()) historyListState.animateScrollToItem(0)
        }
    }

    LaunchedEffect(Unit) {
        AppBootstrap.state.collect { boot ->
            if (boot is AppBootstrap.Boot.Ready) historyVm.resolveSourceNames()
        }
    }

    AppTopBarScaffold(
        topBarStartInset = navStart,
        titleContent = {
            Text(
                text = stringResource(R.string.tab_records),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        actions = {
            AnimatedContent(
                targetState = editing && canEdit,
                transitionSpec = {
                    (fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMedium)) +
                        scaleIn(initialScale = 0.8f, animationSpec = spring(stiffness = Spring.StiffnessMedium)))
                        .togetherWith(fadeOut(animationSpec = spring(stiffness = Spring.StiffnessMedium)))
                },
                label = "recordsTopAction",
            ) { managing ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (managing) {
                        ManageActionIcon(
                            iconRes = R.drawable.ic_check,
                            contentDescription = stringResource(R.string.common_done),
                            onClick = { exitEdit() },
                        )
                        ManageActionIcon(
                            iconRes = R.drawable.ic_delete,
                            contentDescription = stringResource(R.string.common_delete_selected),
                            enabled = selectedCount > 0,
                            onClick = {
                                dialog = when (mode) {
                                    RecordsMode.History -> RecordsDialog.DeleteSelectedHistory
                                    RecordsMode.Collect -> RecordsDialog.DeleteSelectedCollect
                                    RecordsMode.Offline -> RecordsDialog.DeleteSelectedOffline
                                }
                            },
                        )
                    } else {
                        if (canEdit) {
                            ManageActionIcon(
                                iconRes = R.drawable.ic_edit,
                                contentDescription = stringResource(R.string.common_edit),
                                onClick = {
                                    when (mode) {
                                        RecordsMode.History -> historyVm.enterEdit()
                                        RecordsMode.Collect -> collectVm.enterEdit()
                                        RecordsMode.Offline -> offlineVm.enterEdit()
                                    }
                                },
                            )
                        }
                        ManageActionIcon(
                            iconRes = R.drawable.ic_delete,
                            contentDescription = when (mode) {
                                RecordsMode.History -> stringResource(R.string.history_clear)
                                RecordsMode.Collect -> stringResource(R.string.collect_clear)
                                RecordsMode.Offline -> stringResource(R.string.offline_clear)
                            },
                            onClick = {
                                dialog = when (mode) {
                                    RecordsMode.History -> RecordsDialog.ClearHistory
                                    RecordsMode.Collect -> RecordsDialog.ClearCollect
                                    RecordsMode.Offline -> RecordsDialog.ClearOffline
                                }
                            },
                        )
                    }
                }
            }
        },
    ) { topPad, _ ->
        // 分段控件跟内容一起滚：放进各 Tab 的滚动容器里作「全宽首项」，
        // 内容超一屏时整页滚动（顶栏仍是 Scaffold 上常驻的那条）。
        // 加载态 / 空态不可滚，各 Tab 会把它当普通首元素常驻。
        val segmentHeader: @Composable (Modifier) -> Unit = { headerModifier ->
            CapsuleSegmentedButton(
                // 顺序即展示顺序：缓存放在中间一档（收藏与缓存互换）
                options = listOf(
                    SegmentOption(
                        label = stringResource(R.string.history_title),
                        value = RecordsMode.History,
                        iconPainter = painterResource(R.drawable.ic_tab_history),
                    ),
                    SegmentOption(
                        label = stringResource(R.string.offline_tab),
                        value = RecordsMode.Offline,
                        iconPainter = painterResource(R.drawable.ic_tab_offline),
                    ),
                    SegmentOption(
                        label = stringResource(R.string.common_collect),
                        value = RecordsMode.Collect,
                        iconPainter = painterResource(R.drawable.ic_tab_collect),
                    ),
                ),
                selectedValue = mode,
                onOptionSelected = { mode = it },
                // 与配置管理页顶部保持一致（surfaceBright、默认填充样式、无按压变形）
                containerColor = MaterialTheme.colorScheme.surfaceBright,
                // 顶栏高度由这里补：列表在顶栏下方绘制，滚动时内容从顶栏下沿穿过。
                modifier = headerModifier.padding(top = topPad + 8.dp),
            )
        }
        AnimatedContent(
            targetState = mode,
            transitionSpec = {
                // 只能淡变，不能左右滑动：分段控件就在各 Tab 的滚动内容里（首项），
                // 滑动会把它一起拖走（两个 Tab 的分段控件同时滑出/滑入），看着像控件在乱跑。
                // 淡变时两侧的分段控件内容与位置一致 ⇒ 视觉上它就是静止的。
                fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) togetherWith
                    fadeOut(animationSpec = spring(stiffness = Spring.StiffnessMediumLow))
            },
            modifier = Modifier.fillMaxSize(),
            label = "recordsSegment",
        ) { m ->
            when (m) {
                RecordsMode.History -> ProvideTmdbPosterLookup(historyVm) {
                    HistoryTab(
                        vm = historyVm,
                        listState = historyListState,
                        editMode = historyEdit,
                        selected = historySelected,
                        onToggleSelected = { historyVm.toggleSelected(it) },
                        onRequestDelete = { dialog = RecordsDialog.DeleteHistoryItem(it) },
                        header = segmentHeader,
                        navStart = navStart,
                        navBottom = navBottom,
                    )
                }

                RecordsMode.Collect -> ProvideTmdbPosterLookup(collectVm) {
                    CollectTab(
                        vm = collectVm,
                        listState = collectListState,
                        editMode = collectEdit,
                        selected = collectSelected,
                        onToggleSelected = { collectVm.toggleSelected(it) },
                        onRequestDelete = { dialog = RecordsDialog.DeleteCollectItem(it) },
                        header = segmentHeader,
                        navStart = navStart,
                        navBottom = navBottom,
                    )
                }

                RecordsMode.Offline -> ProvideTmdbPosterLookup(offlineVm) {
                    OfflineTab(
                        vm = offlineVm,
                        listState = offlineListState,
                        editMode = offlineEdit,
                        selected = offlineSelected,
                        onToggleSelected = { offlineVm.toggleSelected(it) },
                        onRequestDelete = { dialog = RecordsDialog.DeleteOfflineGroup(it) },
                        onOpenGroup = { card ->
                            OfflineSeriesActivity.start(
                                context = context,
                                groupKey = card.group.groupKey,
                                title = card.group.vodName,
                            )
                        },
                        header = segmentHeader,
                        navStart = navStart,
                        navBottom = navBottom,
                    )
                }
            }
        }
    }

    when (val current = dialog) {
        null -> Unit

        RecordsDialog.ClearHistory -> ConfirmDeleteDialog(
            title = stringResource(R.string.history_clear),
            text = stringResource(R.string.history_clear_message),
            onConfirm = { historyVm.deleteAll() },
            onDismiss = { dialog = null },
        )

        RecordsDialog.ClearCollect -> ConfirmDeleteDialog(
            title = stringResource(R.string.collect_clear),
            text = stringResource(R.string.collect_clear_message),
            onConfirm = { collectVm.deleteAll() },
            onDismiss = { dialog = null },
        )

        RecordsDialog.ClearOffline -> ConfirmDeleteDialog(
            title = stringResource(R.string.offline_clear),
            text = stringResource(R.string.offline_clear_message),
            onConfirm = { offlineVm.deleteAll() },
            onDismiss = { dialog = null },
        )

        RecordsDialog.DeleteSelectedOffline -> ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete_selected),
            text = stringResource(R.string.offline_delete_selected_message, offlineSelected.size),
            onConfirm = {
                offlineVm.deleteGroups(offlineSelected)
                exitEdit()
            },
            onDismiss = { dialog = null },
        )

        RecordsDialog.DeleteSelectedHistory -> ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete_selected),
            text = stringResource(R.string.history_delete_selected_message, historySelected.size),
            onConfirm = {
                val targets = historyItems.filter { HistoryViewModel.key(it) in historySelected }
                historyVm.deleteSelected(targets)
                exitEdit()
            },
            onDismiss = { dialog = null },
        )

        RecordsDialog.DeleteSelectedCollect -> ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete_selected),
            text = stringResource(R.string.collect_delete_selected_message, collectSelected.size),
            onConfirm = {
                val targets = collectItems.filter { it.id in collectSelected }
                collectVm.deleteSelected(targets)
                exitEdit()
            },
            onDismiss = { dialog = null },
        )

        is RecordsDialog.DeleteHistoryItem -> ConfirmDeleteDialog(
            title = stringResource(R.string.history_delete_title),
            text = stringResource(
                R.string.history_delete_message,
                current.item.name ?: stringResource(R.string.common_unnamed),
            ),
            onConfirm = { historyVm.deleteSelected(listOf(current.item)) },
            onDismiss = { dialog = null },
        )

        is RecordsDialog.DeleteCollectItem -> ConfirmDeleteDialog(
            title = stringResource(R.string.detail_uncollect),
            text = stringResource(
                R.string.collect_uncollect_message,
                current.item.name ?: stringResource(R.string.common_unnamed),
            ),
            onConfirm = { collectVm.deleteSelected(listOf(current.item)) },
            onDismiss = { dialog = null },
        )

        is RecordsDialog.DeleteOfflineGroup -> ConfirmDeleteDialog(
            title = stringResource(R.string.offline_delete_title),
            text = stringResource(
                R.string.offline_delete_message,
                current.card.group.vodName.ifEmpty { stringResource(R.string.common_unnamed) },
            ),
            onConfirm = { offlineVm.deleteGroups(listOf(current.card.group.groupKey)) },
            onDismiss = { dialog = null },
        )
    }
}

/**
 * 分段控件的左右留白（加载态 / 空态专用）。
 *
 * 正常内容态它作为全宽 header item 在网格里，左右留白由网格 `contentPadding` 给；
 * 加载态 / 空态不可滚动，得自己补上同一份留白。
 */
internal fun segmentHeaderInset(navStart: Dp): Modifier =
    Modifier
        .fillMaxWidth()
        .padding(start = 16.dp + navStart, end = 16.dp)
