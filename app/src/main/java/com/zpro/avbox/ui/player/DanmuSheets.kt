package com.zpro.avbox.ui.player

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.ui.components.SettingsCardPosition
import com.zpro.avbox.api.DanmakuApi
import com.zpro.avbox.bean.DanmuSearchResult
import com.zpro.avbox.player.state.DanmuSearchSheetState
import com.zpro.avbox.player.state.DanmuSettingSheetState
import com.zpro.avbox.util.DanmuSettingsState
import kotlinx.coroutines.launch

private val DANMU_SPEEDS = listOf(2.4f, 1.8f, 1.5f, 1.0f)

@Composable
fun DanmuSettingSheet(sheet: DanmuSettingSheetState, onDismiss: () -> Unit) {
    var colorIdx by remember { mutableIntStateOf(if (DanmuSettingsState.config.randomColor) 1 else 0) }
    var speedIdx by remember {
        mutableIntStateOf(DANMU_SPEEDS.indexOf(DanmuSettingsState.config.speed).coerceAtLeast(0))
    }
    var size by remember { mutableIntStateOf(Math.round(DanmuSettingsState.config.sizeScale * 10)) }
    var line by remember { mutableIntStateOf(DanmuSettingsState.config.maxLine) }
    var alpha by remember { mutableIntStateOf(Math.round(DanmuSettingsState.config.alpha * 100)) }
    val resetAll: () -> Unit = {
        sheet.onReset()
        colorIdx = if (DanmuSettingsState.config.randomColor) 1 else 0
        speedIdx = DANMU_SPEEDS.indexOf(DanmuSettingsState.config.speed).coerceAtLeast(0)
        size = Math.round(DanmuSettingsState.config.sizeScale * 10)
        line = DanmuSettingsState.config.maxLine
        alpha = Math.round(DanmuSettingsState.config.alpha * 100)
    }
    PlayerDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.danmu_settings),
        actionText = stringResource(R.string.theme_reset),
        onAction = resetAll,
        cancelEnabled = true,
    ) {
        val dismissThen = LocalPlayerSheetDismissThen.current
        SheetPanel(scrollable = true) {
            val postSettings: (Boolean) -> Unit = { forColor ->
                sheet.onSettingsApplied(forColor)
            }
            // 整块设置卡片：行间 2dp 细缝、首尾各自圆角，与设置页完全同构
            SheetSettingsGroup {
                SheetSettingsRow(
                    title = stringResource(R.string.danmu_online_search),
                    position = SettingsCardPosition.FIRST,
                    trailing = { EntryChevron() },
                    onClick = { dismissThen { sheet.onOpenSearch() } },
                )
                SheetSettingsRow(
                    title = stringResource(R.string.danmu_color),
                    position = SettingsCardPosition.MIDDLE,
                    trailing = {
                        SheetChipRow(
                            listOf(
                                stringResource(R.string.common_default),
                                stringResource(R.string.danmu_color_random),
                            ),
                            colorIdx,
                            onSelect = { idx ->
                                colorIdx = idx
                                DanmuSettingsState.randomColor = idx == 1
                                postSettings(true)
                            },
                        )
                    },
                )
                SheetSettingsRow(
                    title = stringResource(R.string.danmu_speed),
                    position = SettingsCardPosition.MIDDLE,
                    trailing = {
                        SheetChipRow(
                            listOf(
                                stringResource(R.string.danmu_speed_very_slow),
                                stringResource(R.string.danmu_speed_slow),
                                stringResource(R.string.danmu_speed_normal),
                                stringResource(R.string.danmu_speed_fast),
                            ),
                            speedIdx,
                            onSelect = { idx ->
                                speedIdx = idx
                                DanmuSettingsState.speed = DANMU_SPEEDS[idx]
                                postSettings(false)
                            },
                        )
                    },
                )
                SheetSettingsRow(
                    title = stringResource(R.string.danmu_size),
                    position = SettingsCardPosition.MIDDLE,
                    trailing = {
                        SheetValueStepper(
                            valueText = stringResource(R.string.danmu_size_value, size),
                            onMinus = {
                                if (size > 6) {
                                    size--
                                    DanmuSettingsState.sizeScale = size / 10f
                                    postSettings(false)
                                }
                            },
                            onPlus = {
                                if (size < 20) {
                                    size++
                                    DanmuSettingsState.sizeScale = size / 10f
                                    postSettings(false)
                                }
                            },
                        )
                    },
                )
                SheetSettingsRow(
                    title = stringResource(R.string.danmu_lines),
                    position = SettingsCardPosition.MIDDLE,
                    trailing = {
                        SheetValueStepper(
                            valueText = stringResource(R.string.danmu_lines_value, line),
                            onMinus = {
                                if (line > 1) {
                                    line--
                                    DanmuSettingsState.maxLine = line
                                    postSettings(false)
                                }
                            },
                            onPlus = {
                                if (line < 15) {
                                    line++
                                    DanmuSettingsState.maxLine = line
                                    postSettings(false)
                                }
                            },
                        )
                    },
                )
                SheetSettingsRow(
                    title = stringResource(R.string.danmu_alpha),
                    position = SettingsCardPosition.LAST,
                    trailing = {
                        SheetValueStepper(
                            valueText = "$alpha%",
                            onMinus = {
                                if (alpha > 10) {
                                    alpha -= 10
                                    DanmuSettingsState.alpha = alpha / 100f
                                    postSettings(false)
                                }
                            },
                            onPlus = {
                                if (alpha < 100) {
                                    alpha += 10
                                    DanmuSettingsState.alpha = alpha / 100f
                                    postSettings(false)
                                }
                            },
                        )
                    },
                )
            }
            Spacer(Modifier.height(playerDim(R.dimen.vs_24)))
        }
    }
}

@Composable
fun DanmuSearchSheet(sheet: DanmuSearchSheetState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var word by remember { mutableStateOf(sheet.searchWord) }
    var results by remember { mutableStateOf(emptyList<DanmuSearchResult>()) }
    var loading by remember { mutableStateOf(false) }

    val search: (String) -> Unit = { raw ->
        val w = raw.trim()
        if (w.isEmpty()) {
            Toast.makeText(context, context.getString(R.string.toast_input_empty), Toast.LENGTH_SHORT).show()
        } else {
            loading = true
            results = emptyList()
            scope.launch {
                val list = try {
                    DanmakuApi.searchList(w, sheet.episode)
                } catch (e: DanmakuApi.DanmakuException) {
                    loading = false
                    results = emptyList()
                    Toast.makeText(context, e.message ?: "", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                loading = false
                results = list
                if (list.isEmpty()) {
                    Toast.makeText(context, context.getString(R.string.toast_danmu_not_found), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (sheet.searchWord.isNotBlank()) search(sheet.searchWord)
    }
    DisposableEffect(Unit) {
        onDispose { DanmakuApi.cancel() }
    }

    PlayerDialog(onDismiss = onDismiss, title = stringResource(R.string.danmu_search_title)) {
        val dismiss = LocalPlayerSheetDismiss.current
        SheetPanel(modifier = Modifier.height(playerDim(R.dimen.vs_480))) {
                SheetSearchField(
                    query = word,
                    onQueryChange = { word = it },
                    onSearch = { search(word) },
                    hint = stringResource(R.string.danmu_search_hint),
                )
                Spacer(Modifier.height(playerDim(R.dimen.vs_10)))
                Box(Modifier.weight(1f)) {
                    when {
                        loading -> SheetLoading(size = playerDim(R.dimen.vs_70))
                        results.isEmpty() -> SheetSearchEmpty(
                            iconRes = R.drawable.player_ic_menu_danmu,
                            title = stringResource(R.string.toast_danmu_not_found),
                            hint = stringResource(R.string.danmu_search_empty_hint),
                        )
                        else -> SheetSearchResultList(count = results.size) { index, position ->
                            val item = results[index]
                            SheetSearchResultRow(
                                title = item.name,
                                position = position,
                                onClick = {
                                    if (loading) return@SheetSearchResultRow
                                    loading = true
                                    scope.launch {
                                        val danmu = try {
                                            DanmakuApi.loadSearchResult(item)
                                        } catch (e: DanmakuApi.DanmakuException) {
                                            loading = false
                                            Toast.makeText(context, e.message ?: "", Toast.LENGTH_SHORT).show()
                                            return@launch
                                        }
                                        dismiss()
                                        sheet.onLoad(danmu)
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
