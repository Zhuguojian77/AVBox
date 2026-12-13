package com.zpro.avbox.ui.player

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.stringResource
import com.zpro.avbox.R
import com.zpro.avbox.ui.components.SettingsCardPosition
import com.zpro.avbox.bean.SourceSubtitle
import com.zpro.avbox.player.state.SubtitleSearchSheetState
import com.zpro.avbox.player.state.SubtitleSheetState
import com.zpro.avbox.util.SubtitleHelper
import com.zpro.avbox.sourcedata.SubtitleViewModel

@Composable
fun SubtitleSheet(sheet: SubtitleSheetState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val exo = sheet.exoInternal
    var sizeText by remember {
        mutableStateOf(if (exo) SubtitleHelper.exoSubtitleScale.toString() + "%"
        else SubtitleHelper.getTextSize(context.findActivityOrNull()).toString())
    }
    var posText by remember {
        mutableStateOf(if (exo) {
            val p = SubtitleHelper.exoSubtitlePosition
            if (p == 0.0f) "0" else "$p%"
        } else "")
    }
    var delayText by remember {
        val d = SubtitleHelper.timeDelay
        mutableStateOf(if (d == 0) "0" else (d / 1000.0).toString())
    }
    // 样式二选一的当前选中项：0=白 1=粉。只在 !exo（外挂字幕）时使用。
    // 没有持久化的读取接口，进面板默认白（与播放器默认样式一致）。
    var styleIdx by remember { mutableIntStateOf(0) }

    val resetAll: () -> Unit = {
        sheet.onReset()
        sizeText = if (exo) SubtitleHelper.exoSubtitleScale.toString() + "%"
        else SubtitleHelper.getTextSize(context.findActivityOrNull()).toString()
        val position = SubtitleHelper.exoSubtitlePosition
        posText = if (position == 0.0f) "0" else "$position%"
        delayText = SubtitleHelper.timeDelay.let { if (it == 0) "0" else (it / 1000.0).toString() }
    }

    PlayerDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.player_menu_subtitle),
        // 重置移到标题行右侧，取消在左侧：面板内容因此只剩入口与参数两组卡片。
        actionText = stringResource(R.string.theme_reset),
        onAction = resetAll,
        cancelEnabled = true,
    ) {
        val dismiss = LocalPlayerSheetDismiss.current
        val dismissThen = LocalPlayerSheetDismissThen.current
        SheetPanel(scrollable = true) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = playerDim(R.dimen.vs_30)),
                ) {
                    // 入口行 + 参数行合成**一整张卡**：中间不留分组间距，
                    // 靠 SettingsCardPosition 首/中/尾拼出连续的圆角与细缝。
                    SheetSettingsGroup {
                        val entryCount = if (sheet.hasInternal) 3 else 2
                        if (sheet.hasInternal) {
                            SheetSettingsRow(
                                title = stringResource(R.string.subtitle_builtin),
                                position = SettingsCardPosition.FIRST,
                                trailing = { EntryChevron() },
                                onClick = { dismissThen { sheet.onSelectInternal() } },
                            )
                        }
                        SheetSettingsRow(
                            title = stringResource(R.string.subtitle_local),
                            position = when {
                                entryCount == 1 -> SettingsCardPosition.SINGLE
                                !sheet.hasInternal -> SettingsCardPosition.FIRST
                                else -> SettingsCardPosition.MIDDLE
                            },
                            trailing = { EntryChevron() },
                            onClick = { dismissThen { sheet.onSelectLocal() } },
                        )
                        SheetSettingsRow(
                            title = stringResource(R.string.subtitle_online),
                            position = SettingsCardPosition.MIDDLE,
                            trailing = { EntryChevron() },
                            onClick = { dismissThen { sheet.onSelectRemote() } },
                        )
                        SheetSettingsRow(
                            title = stringResource(R.string.subtitle_size),
                            position = SettingsCardPosition.MIDDLE,
                            trailing = {
                                SheetValueStepper(
                                    valueText = sizeText,
                                    onMinus = {
                                        if (exo) {
                                            val scale = (SubtitleHelper.exoSubtitleScale - 5).coerceAtLeast(50)
                                            sizeText = "$scale%"
                                            SubtitleHelper.exoSubtitleScale = scale
                                        } else {
                                            val cur = (sizeText.toIntOrNull() ?: 16) - 2
                                            val next = cur.coerceAtLeast(12)
                                            sizeText = next.toString()
                                            SubtitleHelper.setTextSize(next)
                                            sheet.onTextSizeChange()
                                        }
                                    },
                                    onPlus = {
                                        if (exo) {
                                            val scale = (SubtitleHelper.exoSubtitleScale + 5).coerceAtMost(200)
                                            sizeText = "$scale%"
                                            SubtitleHelper.exoSubtitleScale = scale
                                        } else {
                                            val cur = (sizeText.toIntOrNull() ?: 16) + 2
                                            val next = cur.coerceAtMost(60)
                                            sizeText = next.toString()
                                            SubtitleHelper.setTextSize(next)
                                            sheet.onTextSizeChange()
                                        }
                                    },
                                )
                            },
                        )
                        SheetSettingsRow(
                            title = stringResource(
                                if (exo) R.string.subtitle_position else R.string.subtitle_style
                            ),
                            position = SettingsCardPosition.MIDDLE,
                            trailing = {
                                if (exo) {
                                    SheetValueStepper(
                                        valueText = posText,
                                        onMinus = {
                                            val position = (SubtitleHelper.exoSubtitlePosition - 0.5f).coerceAtLeast(-80.0f)
                                            SubtitleHelper.exoSubtitlePosition = position
                                            posText = if (position == 0.0f) "0" else "$position%"
                                        },
                                        onPlus = {
                                            val position = (SubtitleHelper.exoSubtitlePosition + 0.5f).coerceAtMost(80.0f)
                                            SubtitleHelper.exoSubtitlePosition = position
                                            posText = if (position == 0.0f) "0" else "$position%"
                                        },
                                    )
                                } else {
                                    // 样式二选一：白色 / 粉色，两个色块直接表达结果，比加减更直观
                                    Row(horizontalArrangement = Arrangement.spacedBy(SubtitleStyleGap)) {
                                        SubtitleStyleDot(color = Color.White, selected = styleIdx == 0) {
                                            styleIdx = 0
                                            sheet.onSelectStyle(0)
                                            dismiss()
                                            Toast.makeText(context, context.getString(R.string.toast_subtitle_style_ok), Toast.LENGTH_SHORT).show()
                                        }
                                        SubtitleStyleDot(color = SubtitlePinkDot, selected = styleIdx == 1) {
                                            styleIdx = 1
                                            sheet.onSelectStyle(1)
                                            dismiss()
                                            Toast.makeText(context, context.getString(R.string.toast_subtitle_style_ok), Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                        )
                        SheetSettingsRow(
                            title = stringResource(R.string.subtitle_delay_label),
                            position = SettingsCardPosition.LAST,
                            trailing = {
                                SheetValueStepper(
                                    valueText = delayText,
                                    onMinus = {
                                        val time = (delayText.toDoubleOrNull() ?: 0.0) - 0.5
                                        SubtitleHelper.timeDelay = (time * 1000).toInt()
                                        delayText = if (time == 0.0) "0" else time.toString()
                                    },
                                    onPlus = {
                                        val time = (delayText.toDoubleOrNull() ?: 0.0) + 0.5
                                        SubtitleHelper.timeDelay = (time * 1000).toInt()
                                        delayText = if (time == 0.0) "0" else time.toString()
                                    },
                                )
                            },
                        )
                    }
                }
            }
    }
}

@Composable
fun SubtitleSearchSheet(sheet: SubtitleSearchSheetState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val viewModel: SubtitleViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    var word by remember { mutableStateOf("") }
    var items by remember { mutableStateOf(emptyList<SourceSubtitle>()) }
    var loading by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf("search") }
    var page by remember { mutableIntStateOf(1) }
    var canLoadMore by remember { mutableStateOf(false) }
    val zipCache = remember { mutableListOf<SourceSubtitle>() }
    var release by remember { mutableStateOf<SourceSubtitle?>(null) }
    val maxPage = 5
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val search: (String) -> Unit = { raw ->
        val w = raw.trim()
        if (w.isEmpty()) {
            Toast.makeText(context, context.getString(R.string.toast_input_empty), Toast.LENGTH_SHORT).show()
        } else {
            mode = "search"
            release = null
            items = emptyList()
            loading = true
            word = w
            page = 1
            viewModel.searchResult(w, 1)
        }
    }

    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.searchResult.flow.collect { data ->
                mainHandler.post {
                    loading = false
                    val result = data
                    val list = result?.subtitleList
                    if (result == null || list == null) {
                        Toast.makeText(context, context.getString(R.string.toast_subtitle_not_found), Toast.LENGTH_SHORT).show()
                        return@post
                    }
                    if (list.isNotEmpty()) {
                        if (result.isZip == true) {
                            if (result.isNew == true) {
                                items = list
                                zipCache.clear()
                                zipCache.addAll(list)
                            } else {
                                items = items + list
                                zipCache.addAll(list)
                            }
                            page++
                            if (page > maxPage) {
                                canLoadMore = false
                            } else {
                                canLoadMore = true
                            }
                        } else {
                            items = list
                            canLoadMore = false
                        }
                    } else {
                        canLoadMore = false
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        var wd = sheet.searchWord
        wd = wd.replace(Regex("(?:（|\\(|\\[|【|\\.mp4|\\.mkv|\\.avi|\\.MP4|\\.MKV|\\.AVI)"), "")
        wd = wd.replace(Regex("(?:：|\\:|）|\\)|\\]|】|\\.)"), " ")
        wd = wd.take(36).trim()
        word = wd
        if (wd.isNotEmpty()) search(wd)
    }

    BackHandler(enabled = mode == "zipfiles") {
        mode = "search"
        release = null
        items = zipCache.toList()
        canLoadMore = page < maxPage
        loading = false
    }

    val listState = rememberLazyListState()
    LaunchedEffect(listState, canLoadMore, mode, items) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .collect { last ->
                if (canLoadMore && mode == "search" && items.isNotEmpty() &&
                    items.firstOrNull()?.isZip == true && last != null && last >= items.size - 3
                ) {
                    canLoadMore = false
                    viewModel.searchResult(word, page)
                }
            }
    }

    PlayerDialog(onDismiss = onDismiss, title = stringResource(R.string.subtitle_search_title)) {
        val dismiss = LocalPlayerSheetDismiss.current
        SheetPanel(modifier = Modifier.height(playerDim(R.dimen.vs_480))) {
                SheetSearchField(
                    query = word,
                    onQueryChange = { word = it },
                    onSearch = { search(word) },
                    hint = stringResource(R.string.subtitle_search_hint),
                )
                Spacer(Modifier.height(playerDim(R.dimen.vs_10)))
                Box(Modifier.weight(1f)) {
                    when {
                        loading -> SheetLoading(size = playerDim(R.dimen.vs_70))
                        items.isEmpty() -> SheetSearchEmpty(
                            iconRes = R.drawable.player_ic_menu_subtitle,
                            title = stringResource(R.string.toast_subtitle_not_found),
                            hint = stringResource(R.string.subtitle_search_empty_hint),
                        )
                        else -> SheetSearchResultList(count = items.size) { index, position ->
                            val item = items[index]
                            SheetSearchResultRow(
                                title = item.name.orEmpty(),
                                // 只显示标题：压缩包/文件的副标题对选择没帮助，反而占一行
                                position = position,
                                onClick = {
                                    if (item.isZip) {
                                        mode = "zipfiles"
                                        release = item
                                        loading = true
                                        viewModel.searchResultSubtitleUrls(item)
                                    } else {
                                        val releaseUrl = release?.url.orEmpty()
                                        viewModel.getSubtitleUrl(item) { subtitle ->
                                            mainHandler.post {
                                                if (subtitle.url != null) sheet.onLoadSubtitle(subtitle, releaseUrl)
                                            }
                                        }
                                        dismiss()
                                    }
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(playerDim(R.dimen.vs_30)))
            }
    }
}

/** 字幕样式色块：白色 / 粉色。选中时加主题色描边。 */
@Composable
private fun SubtitleStyleDot(
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(SheetSmallButtonHeight)
            .clip(CircleShape)
            .background(color)
            .then(
                if (selected) {
                    Modifier.border(SubtitleStyleSelectedBorder, MaterialTheme.colorScheme.primary, CircleShape)
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onClick),
    )
}

/** 字幕样式的粉色取值：偏暖的浅粉，在深色视频画面上也清晰。 */
private val SubtitlePinkDot = Color(0xFFFF9EC4)

private val SubtitleStyleGap = 10.dp

private val SubtitleStyleSelectedBorder = 2.dp
