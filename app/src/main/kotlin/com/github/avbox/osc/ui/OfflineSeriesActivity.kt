@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.github.avbox.osc.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import com.github.avbox.osc.R
import com.github.avbox.osc.offline.OfflineStorage
import com.github.avbox.osc.ui.base.BaseActivity
import com.github.avbox.osc.ui.components.CouiLoadStateBox
import com.github.avbox.osc.ui.components.CouiMediaProgressBar
import com.github.avbox.osc.ui.components.CouiMediaProgressHeight
import com.github.avbox.osc.ui.components.CouiMediaProgressLabel
import com.github.avbox.osc.ui.components.CouiSelectBadge
import com.github.avbox.osc.ui.components.LoadState
import com.github.avbox.osc.ui.components.VodPoster
import com.github.avbox.osc.ui.components.couiOnAccent
import com.github.avbox.osc.ui.components.couiSettingsPageColors
import com.github.avbox.osc.ui.page.CouiConfirmDialog
import com.github.avbox.osc.ui.page.OfflineEpisodeRow
import com.github.avbox.osc.ui.page.OfflineSeriesViewModel
import com.github.avbox.osc.ui.page.jumpToDetail
import com.github.avbox.osc.ui.page.jumpToOfflinePlay
import com.github.avbox.osc.ui.platform.PlatformBackHandler
import com.github.avbox.osc.ui.platform.statusBarInsetsIgnoringVisibility
import com.github.avbox.osc.ui.settings.AppThemeHost
import com.github.avbox.shared.ui.resources.*
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.layout.Scaffold
import com.itos.coui.overlay.CouiOverlayHost
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text as CouiText
import com.itos.coui.theme.CouiTheme
import com.itos.coui.theme.LocalCouiTextStyle
import com.itos.coui.topappbar.CouiTopAppBarDefaults
import com.itos.coui.topappbar.TopAppBar
import com.itos.coui.topappbar.TopAppBarButton
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private val SeriesCardShape = CouiShape(24.dp, 2.5f)

private val SeriesPosterShape = CouiShape(12.dp, 2.5f)

private val SeriesRowShape = CouiShape(18.dp, 2.5f)

private val SeriesPlayBadgeSize = 34.dp

private val SeriesPlayIconSize = 20.dp

private const val SeriesMetaSeparator = " · "

class OfflineSeriesActivity : BaseActivity() {

    private val vm: OfflineSeriesViewModel by lazy {
        ViewModelProvider(this)[OfflineSeriesViewModel::class.java]
    }

    private var groupKey: String = ""

    companion object {
        private const val EXTRA_GROUP_KEY = "group_key"
        private const val EXTRA_GROUP_TITLE = "group_title"

        fun start(context: Context, groupKey: String, title: String) {
            val intent = Intent(context, OfflineSeriesActivity::class.java)
                .putExtra(EXTRA_GROUP_KEY, groupKey)
                .putExtra(EXTRA_GROUP_TITLE, title)
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    override fun shouldRefreshAutoSize(): Boolean = true

    override fun hideSysBar() {
    }

    override fun init() {
        enableTransparentEdgeToEdge()
        groupKey = intent.getStringExtra(EXTRA_GROUP_KEY).orEmpty()
        val title = intent.getStringExtra(EXTRA_GROUP_TITLE).orEmpty()
        vm.bind(groupKey, title)
        vm.onEmpty = { finish() }
        findViewById<ComposeView>(R.id.compose_view).setContent {
            AppThemeHost {
                CouiOverlayHost(isolateSampling = false) {
                    OfflineSeriesScreen(
                        vm = vm,
                        onBack = { finish() },
                        onPlay = { episodeIndex ->
                            this@OfflineSeriesActivity.jumpToOfflinePlay(groupKey, episodeIndex)
                        },
                    )
                }
            }
        }
    }
}

private sealed interface SeriesDialog {
    data object DeleteGroup : SeriesDialog
    data object DeleteSelected : SeriesDialog
    data class DeleteEpisode(val row: OfflineEpisodeRow) : SeriesDialog
}

@Composable
private fun OfflineSeriesScreen(
    vm: OfflineSeriesViewModel,
    onBack: () -> Unit,
    onPlay: (Int) -> Unit,
) {
    val context = LocalContext.current
    val rows by vm.rows.collectAsState()
    val title by vm.title.collectAsState()
    val sourceName by vm.sourceName.collectAsState()
    val doneCount by vm.doneCount.collectAsState()
    val totalBytes by vm.totalBytes.collectAsState()
    val selectedMode by vm.selectedMode.collectAsState()
    val selected by vm.selected.collectAsState()

    var dialog by remember { mutableStateOf<SeriesDialog?>(null) }
    var lastDialog by remember { mutableStateOf<SeriesDialog?>(null) }
    var reorderMode by remember { mutableStateOf(false) }
    var dragAccum by remember { mutableStateOf(0f) }
    val rowHeightPx = with(LocalDensity.current) { 76.dp.toPx() }

    LaunchedEffect(dialog) {
        if (dialog != null) lastDialog = dialog
    }

    LaunchedEffect(rows) {
        if (rows.isEmpty()) vm.exitSelect()
    }

    PlatformBackHandler(enabled = selectedMode || reorderMode) {
        if (selectedMode) vm.exitSelect() else reorderMode = false
    }

    val dark = CouiTheme.isDark
    val colors = couiSettingsPageColors(dark)
    val topBarInsets = statusBarInsetsIgnoringVisibility().union(WindowInsets.displayCutout)
    val listState = rememberLazyListState()

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = colors.background,
        windowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    BasicText(
                        text = title.ifEmpty { stringResource(Res.string.offline_tab) },
                        style = LocalCouiTextStyle.current.copy(fontSize = 20.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    TopAppBarButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_arrow_left),
                            contentDescription = stringResource(Res.string.common_back),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                },
                actions = {
                    if (rows.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            when {
                                reorderMode -> {
                                    TopAppBarButton(onClick = { vm.reverseOrder() }, enabled = rows.size > 1) {
                                        Icon(
                                            painter = painterResource(Res.drawable.ic_episode_reverse),
                                            contentDescription = stringResource(Res.string.offline_reorder_reverse),
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                    TopAppBarButton(onClick = { reorderMode = false }) {
                                        Icon(
                                            painter = painterResource(Res.drawable.ic_check),
                                            contentDescription = stringResource(Res.string.common_done),
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                }

                                selectedMode -> {
                                    TopAppBarButton(onClick = { vm.exitSelect() }) {
                                        Icon(
                                            painter = painterResource(Res.drawable.ic_check),
                                            contentDescription = stringResource(Res.string.common_done),
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                    TopAppBarButton(
                                        onClick = { dialog = SeriesDialog.DeleteSelected },
                                        enabled = selected.isNotEmpty(),
                                    ) {
                                        Icon(
                                            painter = painterResource(Res.drawable.ic_delete),
                                            contentDescription = stringResource(Res.string.common_delete_selected),
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                }

                                else -> {
                                    TopAppBarButton(onClick = { vm.enterSelect() }) {
                                        Icon(
                                            painter = painterResource(Res.drawable.ic_edit),
                                            contentDescription = stringResource(Res.string.common_edit),
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                    TopAppBarButton(onClick = { reorderMode = true }) {
                                        Icon(
                                            painter = painterResource(Res.drawable.ic_drag_handle),
                                            contentDescription = stringResource(Res.string.offline_reorder_enter),
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                dark = dark,
                colors = CouiTopAppBarDefaults.colors(
                    backgroundColor = colors.background,
                    titleColor = colors.title,
                    actionIconColor = colors.title,
                    dark = dark,
                ),
                windowInsets = topBarInsets,
            )
        },
    ) { padding ->
        val currentPadding = padding
        if (rows.isEmpty()) {
            CouiLoadStateBox(
                state = LoadState.Empty,
                emptyText = stringResource(Res.string.offline_empty),
                errorText = "",
                retryText = "",
                emptyIconRes = Res.drawable.ic_empty_record,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = currentPadding.calculateTopPadding() + 4.dp,
                    bottom = 24.dp + currentPadding.calculateBottomPadding(),
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "header") {
                    val hasRunnable = rows.any { row -> row.running || row.waiting }
                    val allDone = rows.all { it.done }
                    SeriesHeader(
                        header = rows.first(),
                        title = title.ifEmpty { rows.first().episode.vodName.orEmpty() },
                        sourceName = sourceName,
                        doneCount = doneCount,
                        episodeCount = rows.size,
                        totalBytes = totalBytes,
                        showPauseAll = hasRunnable,
                        allDone = allDone,
                        onPlayAll = {
                            val target = rows.firstOrNull { it.done }
                            if (target != null) onPlay(target.episode.episodeIndex)
                        },
                        onCoverClick = {
                            val header = rows.first().episode
                            context.jumpToDetail(
                                header.vodId,
                                header.sourceKey,
                                title.ifEmpty { header.vodName },
                                header.vodPic,
                            )
                        },
                        onResumeAll = vm::resumeAll,
                        onPauseAll = vm::pauseAll,
                    )
                }
                itemsIndexed(rows, key = { _, row -> row.episode.id }) { _, row ->
                    val dragModifier = if (reorderMode) {
                        Modifier.pointerInput(rows, row.episodeId) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragAccum = 0f },
                                onDragEnd = { dragAccum = 0f },
                                onDragCancel = { dragAccum = 0f },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragAccum += amount.y
                                    val step = (dragAccum / rowHeightPx).toInt()
                                    if (step != 0) {
                                        val from = rows.indexOfFirst { it.episodeId == row.episodeId }
                                        val to = (from + step).coerceIn(0, rows.lastIndex)
                                        if (from >= 0 && to != from) {
                                            vm.moveEpisode(from, to)
                                            dragAccum = 0f
                                        }
                                    }
                                },
                            )
                        }
                    } else {
                        Modifier
                    }
                    EpisodeCacheRow(
                        row = row,
                        reorderMode = reorderMode,
                        editMode = selectedMode,
                        selected = row.episode.id in selected,
                        modifier = dragModifier,
                        onClick = {
                            when {
                                selectedMode -> vm.toggleSelected(row.episode.id)
                                reorderMode -> Unit
                                row.done -> onPlay(row.episode.episodeIndex)
                                else -> handleAction(vm, row)
                            }
                        },
                        onLongClick = {
                            when {
                                selectedMode -> vm.toggleSelected(row.episode.id)
                                !reorderMode -> dialog = SeriesDialog.DeleteEpisode(row)
                                else -> Unit
                            }
                        },
                        onAction = { handleAction(vm, row) },
                    )
                }
            }
        }
    }

    val active = dialog ?: lastDialog
    val deleteTitle = stringResource(Res.string.offline_delete_title)
    val deleteEpisodeLabel = stringResource(Res.string.offline_delete_title)
    CouiConfirmDialog(
        visible = dialog != null,
        dark = dark,
        title = if (active is SeriesDialog.DeleteEpisode) deleteEpisodeLabel else deleteTitle,
        message = when (active) {
            null -> null
            SeriesDialog.DeleteGroup -> stringResource(Res.string.offline_delete_message, title)
            SeriesDialog.DeleteSelected -> stringResource(
                Res.string.offline_delete_selected_episodes_message,
                selected.size,
            )
            is SeriesDialog.DeleteEpisode -> stringResource(
                Res.string.offline_delete_episode_message,
                active.row.episode.episodeName ?: stringResource(Res.string.common_unnamed),
            )
        },
        confirmText = stringResource(Res.string.common_delete),
        dismissText = stringResource(Res.string.common_cancel),
        onConfirm = {
            when (active) {
                null -> Unit
                SeriesDialog.DeleteGroup -> vm.deleteGroup()
                SeriesDialog.DeleteSelected -> vm.deleteSelected(selected)
                is SeriesDialog.DeleteEpisode -> vm.delete(active.row.episode.id)
            }
            dialog = null
        },
        onDismiss = { dialog = null },
    )
}

private fun handleAction(vm: OfflineSeriesViewModel, row: OfflineEpisodeRow) {
    when {
        row.running || row.waiting -> vm.pause(row.episode.id)
        row.resumable -> vm.resume(row.episode.id)
        else -> Unit
    }
}

@Composable
private fun SeriesHeader(
    header: OfflineEpisodeRow,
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
    val dark = CouiTheme.isDark
    val colors = couiSettingsPageColors(dark)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(SeriesCardShape)
            .background(colors.card)
            .padding(12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(72.dp)
                .aspectRatio(2f / 3f)
                .clip(SeriesPosterShape)
                .clickable(onClick = onCoverClick),
        ) {
            VodPoster(
                name = title,
                pic = header.episode.vodPic,
                year = 0,
                sourceKey = header.episode.sourceKey,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                CouiText(
                    text = title,
                    kind = CouiTextKind.ItemTitle,
                    color = colors.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(sourceName, header.episode.flag.orEmpty())
                    .filter { it.isNotEmpty() }
                    .joinToString(SeriesMetaSeparator)
                if (meta.isNotEmpty()) {
                    CouiText(
                        text = meta,
                        kind = CouiTextKind.ItemSummary,
                        color = colors.summary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                CouiText(
                    text = stringResource(
                        Res.string.offline_header_summary,
                        doneCount,
                        episodeCount,
                        OfflineStorage.formatSize(totalBytes),
                    ),
                    kind = CouiTextKind.ItemSummary,
                    color = colors.summary,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    allDone -> HeaderAction(
                        iconRes = Res.drawable.player_ic_play,
                        label = stringResource(Res.string.offline_play_all),
                        onClick = onPlayAll,
                    )

                    showPauseAll -> HeaderAction(
                        iconRes = Res.drawable.player_ic_pause,
                        label = stringResource(Res.string.offline_pause_all),
                        onClick = onPauseAll,
                    )

                    else -> HeaderAction(
                        iconRes = Res.drawable.player_ic_play,
                        label = stringResource(Res.string.offline_start_all),
                        onClick = onResumeAll,
                    )
                }
            }
        }
    }
}

@Composable
private fun HeaderAction(
    iconRes: org.jetbrains.compose.resources.DrawableResource,
    label: String,
    onClick: () -> Unit,
) {
    val dark = CouiTheme.isDark
    val colors = couiSettingsPageColors(dark)
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .clip(CouiShape(8.dp, 2.5f))
            .couiButtonFeedback(dark, interaction, true)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        CouiText(
            text = label,
            kind = CouiTextKind.ItemSummary,
            color = colors.accent,
            maxLines = 1,
        )
    }
}

@Composable
private fun EpisodeCacheRow(
    row: OfflineEpisodeRow,
    reorderMode: Boolean,
    editMode: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAction: () -> Unit,
) {
    val episode = row.episode
    val dark = CouiTheme.isDark
    val colors = couiSettingsPageColors(dark)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(SeriesRowShape)
            .background(if (pressed) colors.divider else colors.card)
            .then(
                if (reorderMode) {
                    Modifier
                } else {
                    Modifier
                        .couiButtonFeedback(dark, interaction, true)
                        .combinedClickable(
                            interactionSource = interaction,
                            indication = null,
                            onClick = onClick,
                            onLongClick = onLongClick,
                        )
                },
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (editMode) {
            CouiSelectBadge(selected = selected)
            Spacer(modifier = Modifier.width(10.dp))
        }
        if (reorderMode) {
            Box(
                modifier = Modifier.size(34.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_drag_handle),
                    contentDescription = stringResource(Res.string.offline_reorder_enter),
                    tint = colors.summary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            CouiText(
                text = episode.episodeName?.takeIf { it.isNotBlank() } ?: (episode.episodeIndex + 1).toString(),
                kind = CouiTextKind.ItemTitle,
                color = colors.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CouiText(
                    text = statusText(row),
                    kind = CouiTextKind.ItemSummary,
                    color = colors.summary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                row.watchedPercent?.let { pct ->
                    Spacer(modifier = Modifier.width(6.dp))
                    CouiMediaProgressLabel(stringResource(Res.string.offline_watched_percent, pct))
                }
            }
            if (row.showsProgressBar) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CouiMediaProgressBar(
                        progress = if (row.indeterminate) 0f else row.progress,
                        modifier = Modifier
                            .weight(1f)
                            .height(CouiMediaProgressHeight),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    CouiMediaProgressLabel(
                        text = if (row.indeterminate) {
                            stringResource(Res.string.offline_progress_unknown)
                        } else {
                            (row.progress * 100).roundToInt().toString() + "%"
                        },
                    )
                }
            }
        }
        if (!reorderMode && !editMode) {
            Spacer(modifier = Modifier.width(8.dp))
            when {
                row.running || row.waiting -> Box(
                    modifier = Modifier
                        .size(SeriesPlayBadgeSize)
                        .clip(CircleShape)
                        .background(colors.divider)
                        .clickable(onClick = onAction),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_offline_downloading),
                        contentDescription = stringResource(Res.string.offline_action_pause),
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }

                row.resumable -> Box(
                    modifier = Modifier
                        .size(SeriesPlayBadgeSize)
                        .clip(CircleShape)
                        .background(colors.divider)
                        .clickable(onClick = onAction),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(Res.drawable.player_ic_play),
                        contentDescription = stringResource(Res.string.offline_action_resume),
                        tint = colors.title,
                        modifier = Modifier.size(18.dp),
                    )
                }

                row.done -> Box(
                    modifier = Modifier
                        .size(SeriesPlayBadgeSize)
                        .clip(CircleShape)
                        .background(colors.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(Res.drawable.player_ic_play),
                        contentDescription = stringResource(Res.string.common_play),
                        colorFilter = ColorFilter.tint(couiOnAccent(colors.accent)),
                        modifier = Modifier.size(SeriesPlayIconSize),
                    )
                }

                else -> Unit
            }
        }
    }
}

@Composable
private fun statusText(row: OfflineEpisodeRow): String {
    val bytes = row.liveBytes
    val size = OfflineStorage.formatSize(bytes)
    val speed = OfflineStorage.formatSpeedText(row.speed)
    return when {
        row.waiting -> stringResource(Res.string.offline_state_waiting)
        row.resolving -> stringResource(Res.string.offline_state_resolving)
        row.running -> when {
            row.speed > 0 -> stringResource(Res.string.offline_state_downloading_speed, size, speed)
            bytes > 0 -> stringResource(Res.string.offline_state_downloading_size, size)
            else -> stringResource(Res.string.offline_state_downloading)
        }

        row.paused -> if (bytes > 0) {
            stringResource(Res.string.offline_state_paused_size, size)
        } else {
            stringResource(Res.string.offline_state_paused)
        }

        row.failed -> {
            val reason = row.errorReason?.let { offlineFailureText(it) }
            if (reason.isNullOrEmpty()) {
                stringResource(Res.string.offline_state_failed)
            } else {
                stringResource(Res.string.offline_state_failed_reason, reason)
            }
        }

        row.done -> stringResource(
            Res.string.offline_state_done_size,
            row.sizeText,
        )

        else -> stringResource(Res.string.offline_state_unknown)
    }
}

/** 引擎只落枚举名，这里映射为本地化文案。 */
@Composable
private fun offlineFailureText(name: String): String {
    val res = when (name) {
        "SOURCE_MISSING" -> Res.string.offline_fail_source_missing
        "CONFIG_NOT_READY" -> Res.string.offline_fail_config_not_ready
        "SPIDER_UNAVAILABLE" -> Res.string.offline_fail_spider
        "RAW_URL_EMPTY" -> Res.string.offline_fail_raw_url_empty
        "PLAY_INFO_EMPTY" -> Res.string.offline_fail_play_info_empty
        "RESOLVE_TIMEOUT" -> Res.string.offline_fail_resolve_timeout
        "RESOLVE_ERROR" -> Res.string.offline_fail_resolve_error
        "SNIFF_UNSUPPORTED" -> Res.string.offline_fail_sniff_unsupported
        "PARSE_UNAVAILABLE" -> Res.string.offline_fail_parse_unavailable
        "PARSE_HTTP_FAILED" -> Res.string.offline_fail_parse_http
        "PARSE_RESULT_INVALID" -> Res.string.offline_fail_parse_invalid
        "PLAYLIST_FETCH_FAILED" -> Res.string.offline_fail_playlist_fetch
        "PLAYLIST_INVALID" -> Res.string.offline_fail_playlist_invalid
        "PLAYLIST_LIVE_UNSUPPORTED" -> Res.string.offline_fail_playlist_live
        "PLAYLIST_BYTERANGE_UNSUPPORTED" -> Res.string.offline_fail_playlist_byterange
        "PLAYLIST_SAMPLE_AES_UNSUPPORTED" -> Res.string.offline_fail_playlist_sample_aes
        "PLAYLIST_NO_SEGMENTS" -> Res.string.offline_fail_playlist_no_segments
        "KEY_FETCH_FAILED" -> Res.string.offline_fail_key_fetch
        "INIT_SEGMENT_FAILED" -> Res.string.offline_fail_init_segment
        "SEGMENT_FAILED" -> Res.string.offline_fail_segment
        "CONCAT_FAILED" -> Res.string.offline_fail_concat
        "HTTP_FAILED" -> Res.string.offline_fail_http
        "PLAYLIST_EXPIRED" -> Res.string.offline_fail_playlist_expired
        "CONTENT_INVALID" -> Res.string.offline_fail_content_invalid
        "STORAGE_UNAVAILABLE" -> Res.string.offline_fail_storage
        "WIFI_REQUIRED" -> Res.string.offline_wifi_required
        else -> Res.string.offline_fail_unknown
    }
    return stringResource(res)
}
