package com.github.avbox.osc.ui.page

/** 缓存分段卡片：由 app 层的 OfflineCard 映射，避免共享层反向依赖 app。 */
data class RecordsOfflineCard(
    val groupKey: String,
    val vodName: String,
    val vodPic: String,
    val sourceKey: String,
    val sourceName: String,
    val flag: String,
    val doneCount: Int,
    val episodeCount: Int,
    val sizeText: String,
    val fraction: Float,
    val indeterminate: Boolean,
    val running: Boolean,
    val waiting: Boolean,
    val updateTime: Long,
)

data class RecordsEditState(
    val editing: Boolean,
    val canEdit: Boolean,
    val selectedCount: Int,
)

enum class RecordsEmptyKind {
    HistoryIncognito,
    HistoryLoading,
    HistoryEmpty,
    OfflineLoading,
    OfflineEmpty,
    CollectLoading,
    CollectEmpty,
}

fun recordsEditState(state: RecordsUiState, isHistory: Boolean, isOffline: Boolean = false): RecordsEditState {
    val editing = when {
        isHistory -> state.historyEdit
        isOffline -> state.offlineEdit
        else -> state.collectEdit
    }
    val canEdit = when {
        isHistory -> !state.historyIncognito && state.historyItems.isNotEmpty()
        isOffline -> state.offlineCards.isNotEmpty()
        else -> state.collectItems.isNotEmpty()
    }
    val selectedCount = when {
        isHistory -> state.historySelected.size
        isOffline -> state.offlineSelected.size
        else -> state.collectSelected.size
    }
    return RecordsEditState(editing, canEdit, selectedCount)
}

fun recordsEmptyKind(state: RecordsUiState, isHistory: Boolean, isOffline: Boolean = false): RecordsEmptyKind? = when {
    isHistory && state.historyIncognito -> RecordsEmptyKind.HistoryIncognito
    isHistory && state.historyLoading -> RecordsEmptyKind.HistoryLoading
    isHistory && state.historyItems.isEmpty() -> RecordsEmptyKind.HistoryEmpty
    isOffline && state.offlineLoading -> RecordsEmptyKind.OfflineLoading
    isOffline && state.offlineCards.isEmpty() -> RecordsEmptyKind.OfflineEmpty
    !isHistory && !isOffline && state.collectLoading -> RecordsEmptyKind.CollectLoading
    !isHistory && !isOffline && state.collectItems.isEmpty() -> RecordsEmptyKind.CollectEmpty
    else -> null
}
