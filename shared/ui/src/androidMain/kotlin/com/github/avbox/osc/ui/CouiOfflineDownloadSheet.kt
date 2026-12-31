package com.github.avbox.osc.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.ui.components.CouiSelectableChip
import com.github.avbox.osc.ui.components.EpisodeSheetPagerContent
import com.github.avbox.osc.ui.components.SheetHeightFraction
import com.github.avbox.osc.ui.components.couiSheetColors
import com.github.avbox.osc.ui.components.couiSheetMaterial
import com.github.avbox.osc.ui.components.motionSpatialSpec
import com.github.avbox.osc.ui.theme.AVBoxTheme
import com.github.avbox.shared.ui.resources.*
import com.itos.coui.dialog.CouiDialogDefaults
import com.itos.coui.sheet.BottomSheet
import com.itos.coui.sheet.CouiSheetButton
import com.itos.coui.sheet.CouiSheetOrientation
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text as CouiText
import com.itos.coui.theme.CouiTheme
import org.jetbrains.compose.resources.stringResource

private const val DownloadSheetHeightFraction = 0.62f

/**
 * 详情页「下载」弹层：多选集数入队离线缓存。
 *
 * 整体复用「全部选集」弹层（同一 BottomSheet 骨架 + 分组 chip + 分页网格），
 * 额外在顶部提供「全选 / 反选 / 仅当前集」多选操作；已缓存完成与已入队未完成的集置灰不可选。
 * 展示名跟随净化开关；网格展示顺序跟随倒序开关（只反转排列，集号仍是源站下标）。
 */
@Composable
fun CouiOfflineDownloadSheet(
    visible: MutableState<Boolean>,
    info: VodInfo,
    clean: Boolean,
    cleanEpoch: Int,
    cachedIndices: Set<Int>,
    queuedIndices: Set<Int>,
    onConfirm: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    AVBoxTheme(manageStatusBarIcons = false) {
        CouiOfflineDownloadSheetContent(
            visible = visible,
            info = info,
            clean = clean,
            cleanEpoch = cleanEpoch,
            cachedIndices = cachedIndices,
            queuedIndices = queuedIndices,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun CouiOfflineDownloadSheetContent(
    visible: MutableState<Boolean>,
    info: VodInfo,
    clean: Boolean,
    cleanEpoch: Int,
    cachedIndices: Set<Int>,
    queuedIndices: Set<Int>,
    onConfirm: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    val episodes = info.seriesMap?.get(info.playFlag).orEmpty()
    if (episodes.isEmpty()) return
    val playIndex = info.playIndex
    val dark = CouiTheme.isDark
    val dialogColors = CouiDialogDefaults.themeColors(dark)

    var selected by remember(info.playFlag, info.id) { mutableStateOf(emptySet<Int>()) }
    // 可选集：已缓存完成与已入队未完成的都不再参与全选/反选。
    val selectable = remember(episodes.size, cachedIndices, queuedIndices) {
        episodes.indices.filter { it !in cachedIndices && it !in queuedIndices }
    }

    BottomSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        dark = dark,
        material = couiSheetMaterial(CouiSheetOrientation.Bottom, dark),
        colors = couiSheetColors(dark),
        sheetHeight = (LocalConfiguration.current.screenHeightDp * DownloadSheetHeightFraction).dp,
        showDragHandle = true,
        scrollableContent = false,
        titleContent = {
            CouiText(
                text = if (info.name.isNullOrEmpty()) {
                    stringResource(Res.string.offline_download_title)
                } else {
                    stringResource(Res.string.offline_download_title_of, info.name.orEmpty())
                },
                kind = CouiTextKind.SheetTitle,
                color = dialogColors.title,
            )
        },
        leadingButton = CouiSheetButton(
            onClick = onDismiss,
            label = stringResource(Res.string.common_cancel),
            enabled = visible.value,
        ),
        trailingButton = CouiSheetButton(
            onClick = { onConfirm(selected) },
            label = if (selected.isEmpty()) {
                stringResource(Res.string.offline_download_confirm)
            } else {
                stringResource(Res.string.offline_download_confirm_count, selected.size)
            },
            // 未选择剧集时显示为禁用态。
            enabled = visible.value && selected.isNotEmpty(),
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    CouiSelectableChip(
                        text = stringResource(Res.string.offline_select_all),
                        selected = selectable.isNotEmpty() && selectable.all { it in selected },
                        onClick = {
                            selected = if (selectable.isNotEmpty() && selectable.all { it in selected }) {
                                emptySet()
                            } else {
                                selectable.toSet()
                            }
                        },
                    )
                }
                item {
                    CouiSelectableChip(
                        text = stringResource(Res.string.offline_select_invert),
                        selected = false,
                        onClick = { selected = selectable.filterNot { it in selected }.toSet() },
                    )
                }
                item {
                    CouiSelectableChip(
                        text = stringResource(Res.string.offline_select_current),
                        selected = playIndex in selected,
                        onClick = {
                            selected = if (playIndex in selectable) setOf(playIndex) else emptySet()
                        },
                    )
                }
            }
            EpisodeSheetPagerContent(
                info = info,
                visible = visible.value,
                flagKey = "${info.playFlag}|${info.id}",
                clean = clean,
                cleanEpoch = cleanEpoch,
                selectedFor = { index -> index in selected },
                lockedFor = { index -> index in cachedIndices || index in queuedIndices },
                cachedIndices = cachedIndices,
                onEpisodeTap = { index ->
                    selected = if (index in selected) selected - index else selected + index
                },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            androidx.compose.foundation.layout.Spacer(
                modifier = Modifier.height(
                    WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues()
                        .calculateBottomPadding() + 12.dp,
                ),
            )
        }
    }
}
