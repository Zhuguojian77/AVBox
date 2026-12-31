package com.github.avbox.osc.ui.page

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.github.avbox.osc.ui.OfflineSeriesActivity
import com.github.avbox.osc.ui.page.toRecord
import com.github.avbox.osc.util.SubscribeList
import com.itos.coui.backdrop.CouiBackdrop
import kotlinx.coroutines.launch

@Composable
fun RecordsPageHost(contentPadding: PaddingValues = PaddingValues(0.dp), backdrop: CouiBackdrop) {
    val historyVm: HistoryViewModel = viewModel()
    val collectVm: CollectViewModel = viewModel()
    val offlineVm: OfflineViewModel = viewModel()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val historyItems by historyVm.items.collectAsStateWithLifecycle()
    val historyIncognito by historyVm.incognito.collectAsStateWithLifecycle()
    val historyLoading by historyVm.loading.collectAsStateWithLifecycle()
    val episodeTotals by historyVm.episodeTotals.collectAsStateWithLifecycle()
    val playedPercents by historyVm.playedPercents.collectAsStateWithLifecycle()
    val historyPlacementAnim by historyVm.placementAnim.collectAsStateWithLifecycle()
    val historyEdit by historyVm.editMode.collectAsStateWithLifecycle()
    val historySelected by historyVm.selected.collectAsStateWithLifecycle()

    val collectItems by collectVm.items.collectAsStateWithLifecycle()
    val collectLoading by collectVm.loading.collectAsStateWithLifecycle()
    val collectPlacementAnim by collectVm.placementAnim.collectAsStateWithLifecycle()
    val collectUnavailable by collectVm.unavailableKeys.collectAsStateWithLifecycle()
    val collectColumns by collectVm.collectColumns.collectAsStateWithLifecycle()
    val collectEdit by collectVm.editMode.collectAsStateWithLifecycle()
    val collectSelected by collectVm.selected.collectAsStateWithLifecycle()

    val offlineCards by offlineVm.cards.collectAsStateWithLifecycle()
    val offlineLoading by offlineVm.loading.collectAsStateWithLifecycle()
    val offlinePlacementAnim by offlineVm.placementAnim.collectAsStateWithLifecycle()
    val offlineEdit by offlineVm.editMode.collectAsStateWithLifecycle()
    val offlineSelected by offlineVm.selected.collectAsStateWithLifecycle()

    val state = RecordsUiState(
        historyItems = historyItems,
        historyIncognito = historyIncognito,
        historyLoading = historyLoading,
        episodeTotals = episodeTotals,
        playedPercents = playedPercents,
        historyPlacementAnim = historyPlacementAnim,
        historyEdit = historyEdit,
        historySelected = historySelected,
        collectItems = collectItems,
        collectLoading = collectLoading,
        collectPlacementAnim = collectPlacementAnim,
        collectUnavailable = collectUnavailable,
        collectColumns = collectColumns,
        collectEdit = collectEdit,
        collectSelected = collectSelected,
        offlineCards = offlineCards.map { it.toRecord() },
        offlineLoading = offlineLoading,
        offlinePlacementAnim = offlinePlacementAnim,
        offlineEdit = offlineEdit,
        offlineSelected = offlineSelected,
    )

    val actions = RecordsUiActions(
        exitEdit = {
            historyVm.exitEdit()
            collectVm.exitEdit()
            offlineVm.exitEdit()
        },
        enterHistoryEdit = { historyVm.enterEdit() },
        enterCollectEdit = { collectVm.enterEdit() },
        enterOfflineEdit = { offlineVm.enterEdit() },
        toggleHistorySelected = { historyVm.toggleSelected(it) },
        toggleCollectSelected = { collectVm.toggleSelected(it) },
        toggleOfflineSelected = { offlineVm.toggleSelected(it) },
        pruneHistorySelection = { historyVm.pruneSelection(it) },
        pruneCollectSelection = { collectVm.pruneSelection(it) },
        pruneOfflineSelection = { offlineVm.pruneSelection(it) },
        deleteHistoryItems = { historyVm.deleteSelected(it) },
        deleteCollectItems = { collectVm.deleteSelected(it) },
        clearHistory = { historyVm.deleteAll() },
        clearCollect = { collectVm.deleteAll() },
        deleteOfflineGroups = { offlineVm.deleteGroups(it) },
        clearOffline = { offlineVm.deleteAll() },
        openHistoryItem = { item ->
            context.jumpToDetail(item.id, item.sourceKey, item.name, item.pic)
        },
        openOfflineItem = { card ->
            OfflineSeriesActivity.start(
                context = context,
                groupKey = card.groupKey,
                title = card.vodName,
            )
        },
        openCollectItem = { item ->
            val cid = item.cid.orEmpty()
            when {
                cid.isEmpty() || cid == collectVm.currentCid ->
                    context.jumpToDetail(item.vodId, item.sourceKey, item.name, item.pic, collect = true)

                SubscribeList.vodUrls().contains(cid) ->
                    scope.launch {
                        reopenViaSubscription(
                            context = context,
                            cid = cid,
                            sourceKey = item.sourceKey,
                            vodId = item.vodId,
                            name = item.name,
                            pic = item.pic,
                            collect = true,
                        )
                    }

                else -> context.jumpToSearch(item.name.orEmpty())
            }
        },
    )

    CouiRecordsPage(
        state = state,
        actions = actions,
        contentPadding = contentPadding,
        historyLookup = historyVm,
        collectLookup = collectVm,
        backdrop = backdrop,
    )
}
