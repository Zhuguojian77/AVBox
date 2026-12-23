@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package com.zpro.avbox.ui.page

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.zIndex
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zpro.avbox.R
import com.zpro.avbox.data.OfflineEpisode
import com.zpro.avbox.offline.OfflineStorage
import com.zpro.avbox.ui.components.AppTopBarScaffold
import com.zpro.avbox.ui.components.AVBoxAlertDialog
import com.zpro.avbox.ui.components.AVBoxDialogButton
import com.zpro.avbox.ui.components.LoadState
import com.zpro.avbox.ui.components.LoadStateBox
import com.zpro.avbox.ui.components.LocalSheetDismiss
import com.zpro.avbox.ui.components.LocalSheetDismissThen
import com.zpro.avbox.ui.components.ProvideTmdbPosterLookup
import com.zpro.avbox.ui.components.TopBarActionBox
import com.zpro.avbox.ui.components.VodPoster
import com.zpro.avbox.ui.theme.cardContainer
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 百分比文字的固定宽度：留空时也占位，避免卡片高度在「解析中 ↔ 下载中」之间跳变 */
private val ProgressPercentMinWidth = 38.dp

/** 列表行间距（与 LazyColumn 的 verticalArrangement 保持一致，拖拽换行判定要用） */
private val RowGap = 12.dp

/**
 * 长按拖拽 + **位移限幅**的自定义手势检测器。
 *
 * 库自己的 `longPressDraggableHandle` 把每次 `dragAmount` 原样交给内部累加，公开 API
 * 没有任何限幅入口 ⇒ 行能被一直拖到列表之外（顶部/底部越界）。
 * `DragGestureDetector` 是 fun interface，这里自己实现：累计位移一旦超出列表可视高度，
 * 超出的部分直接丢弃（返回 `Offset.Zero`），于是行在边界处"顶住"不动。
 */
private fun clampedDragDetector(
    listState: LazyListState,
    draggedKey: () -> Any?,
    /** 集数区上边界项（头部展示卡片）的 key：拖拽不允许越过它 */
    topBoundaryKey: String,
    /** 行间距（px）：上下边界都要再各收进一个行间距，拖到位时正好贴住卡片边缘 */
    rowGapPx: Float,
    accumulated: () -> Float,
    onAccumulate: (Float) -> Unit,
): DragGestureDetector = DragGestureDetector { onDragStart, onDragEnd, onDragCancel, onDrag ->
    var originTop = 0f
    var originBottom = 0f
    detectDragGesturesAfterLongPress(
        onDragStart = { offset ->
            val info = listState.layoutInfo
            val dragged = info.visibleItemsInfo.firstOrNull { it.key == draggedKey() }
            originTop = (dragged?.offset ?: info.viewportStartOffset).toFloat()
            originBottom = originTop + (dragged?.size ?: 0).toFloat()
            onDragStart(offset)
        },
        onDragEnd = onDragEnd,
        onDragCancel = onDragCancel,
        onDrag = { change, dragAmount ->
            val info = listState.layoutInfo
            // 上边界 = 头部展示卡片的底边再收进一个行间距（卡片滚出视口时退化为视口顶）
            val header = info.visibleItemsInfo.firstOrNull { it.key == topBoundaryKey }
            val topLimit = if (header != null) {
                (header.offset + header.size).toFloat() + rowGapPx
            } else {
                info.viewportStartOffset.toFloat()
            }
            val minOffset = topLimit - originTop
            // 下边界不再收进行间距：贴到视口底即可
            val maxOffset = (info.viewportEndOffset - originBottom).toFloat()
            val next = (accumulated() + dragAmount.y).coerceIn(minOffset, maxOffset)
            val allowed = next - accumulated()
            onAccumulate(next)
            if (allowed != 0f) {
                onDrag(change, Offset(0f, allowed))
            }
        },
    )
}

/**
 * 换位让位动画的曲线参数。
 *
 * 阻尼取 1.0（临界阻尼）：**完全没有过冲/回弹**，到位即停 —— 0.75 那种尾部回弹
 * 在列表里看着像"卡片被弹了一下"，很脏。
 * 刚度从 7000 降到 3800：比库默认(1500)跟手，但比 7000 慢一些、起止更柔和。
 */
private const val ReorderShiftStiffness = 3800f

private const val ReorderShiftDamping = 1f

/** 列表头部展示卡片（海报/进度/全部开始）的 key：集数拖拽的上边界就是它 */
private const val HEADER_KEY = "header"

/** 拖拽手柄的触摸区与图标尺寸：触摸区取 34dp（与右侧徽章同高），不撑高行 */
private val OfflineDragHandleSize = 34.dp

private val OfflineDragHandleIconSize = 20.dp

@Composable
fun OfflineSeriesScreen(
    groupKey: String,
    fallbackTitle: String,
    onNavigateBack: () -> Unit,
    onPlay: (String, Int) -> Unit,
    onOpenDetail: (sourceKey: String?, vodId: String?, title: String?, picture: String?) -> Unit,
) {
    val vm: OfflineSeriesViewModel = viewModel()
    LaunchedEffect(groupKey) { vm.bind(groupKey, fallbackTitle) }
    LaunchedEffect(vm) { vm.onEmpty = onNavigateBack }
    val rows by vm.rows.collectAsStateWithLifecycle()
    val title by vm.title.collectAsStateWithLifecycle()
    val sourceName by vm.sourceName.collectAsStateWithLifecycle()
    val doneCount by vm.doneCount.collectAsStateWithLifecycle()
    val totalBytes by vm.totalBytes.collectAsStateWithLifecycle()
    val reorderMode by vm.reorderMode.collectAsStateWithLifecycle()
    val selectMode by vm.selectedMode.collectAsStateWithLifecycle()
    val selectedIds by vm.selected.collectAsStateWithLifecycle()
    var confirmDeleteEpisode by remember { mutableStateOf<OfflineEpisodeRow?>(null) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    // 拖动期间的临时顺序（null = 没有正在进行的拖拽）。
    // 提到这里是为了让顶栏的「一键反转」能判断「手势未提交」，避免反转与拖拽打架。
    var dragOrder by remember { mutableStateOf<List<Int>?>(null) }

    // 多选集合随列表收缩：某集被删掉后自动剔除，选空则退出多选（同记录页）。
    LaunchedEffect(rows) {
        vm.pruneSelection(rows.map { it.episode.id }.toSet())
    }
    // 返回键优先退出「多选 / 拖拽」，而不是直接关页面。
    BackHandler(enabled = selectMode || reorderMode) {
        if (selectMode) vm.exitSelect() else vm.exitReorder()
    }

    AppTopBarScaffold(
        // 顶栏固定不折叠（现为共享组件默认值）：列表滚动时标题栏保持原位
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
            // 与记录页右上角一致：多个动作放进 Row，间隔 8dp
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (rows.isNotEmpty()) {
                    when {
                        reorderMode -> {
                            // 拖拽模式下收起点删除，避免拖拽时误触；「一键反转」后面跟「完成」。
                            // 一键反转：把当前展示顺序整体倒置（先拖再转也是眼前那列的镜像）。
                            // 拖拽进行中禁用 —— 手势未提交时反转会让正在拖的那行跳位。
                            ManageActionIcon(
                                iconRes = R.drawable.ic_episode_order_reverse,
                                contentDescription = stringResource(R.string.offline_reorder_reverse),
                                enabled = rows.size > 1 && dragOrder == null,
                                onClick = { vm.reverseOrder() },
                            )
                            ManageActionIcon(
                                iconRes = R.drawable.ic_check,
                                contentDescription = stringResource(R.string.common_done),
                                onClick = { vm.exitReorder() },
                            )
                        }
                        selectMode -> {
                            // 多选模式：完成 + 删除选中（逻辑与记录页一致）
                            ManageActionIcon(
                                iconRes = R.drawable.ic_check,
                                contentDescription = stringResource(R.string.common_done),
                                onClick = { vm.exitSelect() },
                            )
                            ManageActionIcon(
                                iconRes = R.drawable.ic_delete,
                                contentDescription = stringResource(R.string.common_delete_selected),
                                enabled = selectedIds.isNotEmpty(),
                                onClick = { confirmDeleteSelected = true },
                            )
                        }
                        else -> {
                            // 多选在前、拖拽在后；不再提供「全部删除」
                            ManageActionIcon(
                                iconRes = R.drawable.ic_edit,
                                contentDescription = stringResource(R.string.common_edit),
                                onClick = { vm.enterSelect() },
                            )
                            TopBarActionBox(
                                R.drawable.ic_drag_handle,
                                stringResource(R.string.offline_reorder_enter),
                                onClick = { vm.enterReorder() },
                            )
                        }
                    }
                }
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

            else -> {
            val listState = rememberLazyListState()
            val haptic = LocalHapticFeedback.current
            val dragScope = rememberCoroutineScope()
            // 行间距（px）：拖拽上下边界都要各收进这一个间距
            val rowGapPx = with(LocalDensity.current) { RowGap.toPx() }
            // 拖动累计位移（px）：用来把「拖到列表可视区外」的部分吃掉
            var dragAccum by remember { mutableStateOf(0f) }

            // 拖动期间维护一份临时顺序：库负责手势识别、让位动画与自动滚动，这里只管数据。
            // 状态提升到页面级（`dragOrder`），顶栏「一键反转」要据此禁用。
            val displayRows = remember(rows, dragOrder) {
                val current = dragOrder
                if (current == null) {
                    rows
                } else {
                    val byIndex = rows.associateBy { it.episode.episodeIndex }
                    current.mapNotNull { byIndex[it] } +
                        rows.filter { it.episode.episodeIndex !in current }
                }
            }
            val reorderState = rememberReorderableLazyListState(
                listState,
                scrollThresholdPadding = PaddingValues(bottom = navBottom),
            ) { from, to ->
                // 拖拽范围只允许在集数行之间：
                // ① 头部卡片没有用 ReorderableItem 包裹，库不会把它当目标（结构上已隔离）；
                // ② 这里再兜一层：key 必须能对上集数行，且目标下标落在这批行的范围内。
                val fromId = from.key as? Int ?: return@rememberReorderableLazyListState
                val toId = to.key as? Int ?: return@rememberReorderableLazyListState
                val fromPos = displayRows.indexOfFirst { it.episode.id == fromId }
                val toPos = displayRows.indexOfFirst { it.episode.id == toId }
                val lastPos = displayRows.lastIndex
                if (fromPos < 0 || toPos < 0 || fromPos == toPos) {
                    return@rememberReorderableLazyListState
                }
                if (fromPos > lastPos || toPos > lastPos) {
                    return@rememberReorderableLazyListState
                }
                val current = displayRows.map { it.episode.episodeIndex }.toMutableList()
                val moved = current.removeAt(fromPos)
                current.add(toPos, moved)
                dragOrder = current
                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
            Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                // clipToBounds：拖动中的行一旦越过列表上下边界就被裁掉，
                // 视觉上「只能在列表高度范围内拖」，不会飘到顶栏或导航栏上方
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = topPad + 8.dp,
                    bottom = 16.dp + navBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(RowGap),
            ) {
                item(key = HEADER_KEY) {
                    // 「有活干」才显示全部暂停：本组没有等待/下载中的条目时，暂停无意义。
                    // 判定只看**本组**（不再读全局 pausedAll）—— A 剧点暂停不应影响 B 剧。
                    val hasRunnable = rows.any { row ->
                        row.episode.status == OfflineEpisode.STATUS_WAITING ||
                            row.episode.status == OfflineEpisode.STATUS_DOWNLOADING ||
                            row.episode.status == OfflineEpisode.STATUS_RESOLVING
                    }
                    // 全部下完 → 显示「全部播放」；否则在有活时显示暂停、无活时显示开始
                    val allDone = rows.isNotEmpty() &&
                        rows.all { it.episode.status == OfflineEpisode.STATUS_DONE }
                    ProvideTmdbPosterLookup(vm) {
                    SeriesHeader(
                        row = rows.first(),
                        title = title,
                        sourceName = sourceName,
                        doneCount = doneCount,
                        episodeCount = rows.size,
                        totalBytes = totalBytes,
                        showPauseAll = hasRunnable,
                        allDone = allDone,
                        onPlayAll = {
                            // 离开本页去播放：多选/拖拽是就地编辑态，留着会让返回后
                            // 顶栏按钮与勾选残留，用户还得手动退出一次（需求：进播放页自动退出）。
                            val index = rows.firstOrNull {
                                it.episode.status == OfflineEpisode.STATUS_DONE
                            }?.episode?.episodeIndex
                            if (index != null) {
                                vm.exitTransientModes()
                                onPlay(groupKey, index)
                            }
                        },
                        onCoverClick = {
                            // 头部卡片本身带全量标识：sourceKey / vodId / 片名 / 封面。
                            // 进详情页同样属于「离开本页的导航」，先退出就地编辑态。
                            val header = rows.first().episode
                            vm.exitTransientModes()
                            onOpenDetail(header.sourceKey, header.vodId, title, header.vodPic)
                        },
                        onResumeAll = { vm.resumeAll() },
                        onPauseAll = { vm.pauseAll() },
                    )
                    }
                }
                itemsIndexed(displayRows, key = { _, row -> row.episode.id }) { _, row ->
                    ReorderableItem(
                        reorderState,
                        key = row.episode.id,
                        // 换位让位动画：刚度高保证跟手，阻尼略低于临界值让尾部有减速（不生硬）
                        animateItemModifier = Modifier.animateItem(
                            placementSpec = spring(
                                dampingRatio = ReorderShiftDamping,
                                stiffness = ReorderShiftStiffness,
                            ),
                            fadeInSpec = null,
                            fadeOutSpec = null,
                        ),
                    ) { isDragging ->
                        EpisodeCacheRow(
                            row = row,
                            reorderMode = reorderMode,
                            editMode = selectMode,
                            selected = row.episode.id in selectedIds,
                            dragging = isDragging,
                            // 拖拽手势交给库；这里传自定义 DragGestureDetector，
                            // 用来把「累计位移」夹在列表可视区高度内 —— 库本身不限制位移，
                            // 只限制重排，所以不夹的话行能一直拖到屏幕外（需求 0）。
                            dragModifier = if (reorderMode) {
                                Modifier.draggableHandle(
                                    onDragStarted = {
                                        dragAccum = 0f
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragStopped = {
                                        dragOrder?.let { vm.applyReorder(it) }
                                        dragOrder = null
                                    },
                                    dragGestureDetector = clampedDragDetector(
                                        listState = listState,
                                        draggedKey = { row.episode.id },
                                        topBoundaryKey = HEADER_KEY,
                                        rowGapPx = rowGapPx,
                                        accumulated = { dragAccum },
                                        onAccumulate = { dragAccum = it },
                                    ),
                                )
                            } else {
                                Modifier
                            },
                            onClick = {
                                when {
                                    selectMode -> vm.toggleSelected(row.episode.id)
                                    !reorderMode && !isDragging -> {
                                        if (row.episode.status == OfflineEpisode.STATUS_DONE) {
                                            onPlay(groupKey, row.episode.episodeIndex)
                                        } else {
                                            handleAction(vm, row)
                                        }
                                    }
                                }
                            },
                            onLongClick = {
                                when {
                                    selectMode -> vm.toggleSelected(row.episode.id)
                                    !reorderMode -> confirmDeleteEpisode = row
                                    else -> Unit
                                }
                            },
                            onAction = { handleAction(vm, row) },
                        )
                    }
                }
            }
            // 顶栏底衬交给 AppTopBarScaffold 的模糊渐变（TopScrim）：
            // 这里不再自绘纯色块，否则会把共享组件那层模糊整块盖掉。
            }
            }
        }
    }

    if (confirmDeleteSelected) {
        AVBoxAlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = { Text(stringResource(R.string.common_delete_selected)) },
            text = { Text(stringResource(R.string.offline_delete_selected_episodes_message, selectedIds.size)) },
            confirmButton = {
                val dismissThen = LocalSheetDismissThen.current
                AVBoxDialogButton(
                    text = stringResource(R.string.common_delete),
                    onClick = {
                        val targets = selectedIds
                        dismissThen {
                            vm.deleteSelected(targets)
                            confirmDeleteSelected = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    emphasized = true,
                )
            },
            dismissButton = {
                val dismissAnimated = LocalSheetDismiss.current
                AVBoxDialogButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = { dismissAnimated() },
                    modifier = Modifier.fillMaxWidth(),
                )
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
                AVBoxDialogButton(
                    text = stringResource(R.string.common_delete),
                    onClick = {
                        val id = row.episode.id
                        dismissThen {
                            vm.delete(id)
                            confirmDeleteEpisode = null
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    emphasized = true,
                )
            },
            dismissButton = {
                val dismissAnimated = LocalSheetDismiss.current
                AVBoxDialogButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = { dismissAnimated() },
                    modifier = Modifier.fillMaxWidth(),
                )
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
    onCoverClick: () -> Unit,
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
                    .aspectRatio(2f / 3f)
                    // 点封面进详情页（不拦整张卡片：右侧还有全部播放/暂停等按钮）。
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onCoverClick),
            ) {
                VodPoster(
                    name = title,
                    pic = row.episode.vodPic,
                    year = 0,
                    sourceKey = row.episode.sourceKey,
                    tmdbCacheOnly = true,
                    altName = null,
                    modifier = Modifier.fillMaxSize(),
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
    modifier: Modifier = Modifier,
    reorderMode: Boolean = false,
    editMode: Boolean = false,
    selected: Boolean = false,
    dragging: Boolean = false,
    /** 由拖拽库提供的长按拖拽手柄修饰符（只在拖拽模式下非空） */
    dragModifier: Modifier = Modifier,
) {
    val episode = row.episode
    Surface(
        modifier = modifier
            .fillMaxWidth()
            // 拖拽手势挂在**整行**：按住卡片任意位置都能拖，不再只限左侧手柄
            .then(dragModifier)
            // 拖拽中的行抬到最上层，跟随手指的位移与让位动画由库的 ReorderableItem 负责
            .zIndex(if (dragging) 1f else 0f),
        shape = RoundedCornerShape(18.dp),
        color = if (dragging) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.cardContainer
        },
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .then(
                    if (reorderMode) {
                        Modifier
                    } else {
                        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                    },
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (editMode) {
                // 多选态：左侧选择圈，点按整行即可切换（与记录页一致）
                SelectCircle(selected = selected)
                Spacer(modifier = Modifier.width(10.dp))
            }
            if (reorderMode) {
                // 尺寸必须与不开拖拽时的内容高度一致 —— 早先用 40dp 反而比右侧 34dp
                // 徽章更高，导致开启拖拽模式后每行都被撑高（列表整体变高）。
                Box(
                    modifier = Modifier.size(OfflineDragHandleSize),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_drag_handle),
                        contentDescription = stringResource(R.string.offline_reorder_enter),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(OfflineDragHandleIconSize),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = episode.episodeName ?: (episode.episodeIndex + 1).toString(),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val status = statusText(row)
                val watchedPercent = row.watchedPercent
                Text(
                    text = if (watchedPercent == null) {
                        AnnotatedString(status)
                    } else {
                        // 「已观看 10%」紧跟状态文案后面拼在同一行，不靠右对齐
                        buildAnnotatedString {
                            append(status)
                            append(" · ")
                            withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary)) {
                                append(stringResource(R.string.offline_watched_percent, watchedPercent))
                            }
                        }
                    },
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
            // 拖拽 / 多选模式下不显示右侧操作徽章：避免误触暂停/播放
            if (!reorderMode && !editMode) {
            Spacer(modifier = Modifier.width(8.dp))
            when (row.displayStatus) {
                // 下载中 / 解析中 / 等待中**统一同一个图标与配色**，只用文案区分。
                // 一旦给等待态单独换图标，「等待 → 开始下载」那一帧就会闪一下
                //（status 依次经过 WAITING → RESOLVING → DOWNLOADING，换图标必然可见）。
                OfflineEpisode.STATUS_DOWNLOADING,
                OfflineEpisode.STATUS_RESOLVING,
                OfflineEpisode.STATUS_WAITING,
                -> ActionBadge(
                    R.drawable.ic_offline_downloading,
                    R.string.offline_action_pause,
                    onAction,
                    tint = MaterialTheme.colorScheme.primary,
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
}

@Composable
private fun ActionBadge(
    iconRes: Int,
    labelRes: Int,
    onClick: () -> Unit,
    /** 下载中：用主题色区分「真的在跑」；等待中走 onSurfaceVariant */
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.IconButton(onClick = onClick, modifier = Modifier.size(34.dp)) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = stringResource(labelRes),
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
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
    return when (row.displayStatus) {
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
        "CONFIG_NOT_READY" -> R.string.offline_fail_config_not_ready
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
