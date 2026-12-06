package com.zpro.avbox.ui.page

import com.zpro.avbox.api.AppBootstrap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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

/** 顺序即展示顺序（缓存居中）；`AnimatedContent` 的滑动方向按 ordinal 判断，两者必须一致 */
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
        Column(modifier = Modifier.fillMaxSize()) {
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
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp + navStart, end = 16.dp, top = topPad + 8.dp),
            )
            AnimatedContent(
                targetState = mode,
                transitionSpec = {
                    val toRight = targetState.ordinal > initialState.ordinal
                    (
                        slideInHorizontally(spring(stiffness = Spring.StiffnessMedium)) { full ->
                            if (toRight) full / 4 else -full / 4
                        } + fadeIn(spring(stiffness = Spring.StiffnessMedium))
                        ).togetherWith(
                        slideOutHorizontally(spring(stiffness = Spring.StiffnessMedium)) { full ->
                            if (toRight) -full / 4 else full / 4
                        } + fadeOut(spring(stiffness = Spring.StiffnessMedium))
                    )
                },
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
                            navStart = navStart,
                            navBottom = navBottom,
                        )
                    }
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
