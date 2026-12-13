package com.zpro.avbox.ui.player

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.zpro.avbox.R
import com.zpro.avbox.ui.components.SettingsCardPosition
import com.zpro.avbox.player.state.ParamsChoice
import com.zpro.avbox.player.state.ParamsSheetState
import com.zpro.avbox.player.state.ParamsTab
import com.zpro.avbox.ui.components.AVBoxBottomSheet
import com.zpro.avbox.ui.components.CapsuleSegmentedButton
import com.zpro.avbox.ui.components.LocalSheetDismissThen
import com.zpro.avbox.ui.components.SegmentOption
import com.zpro.avbox.ui.components.SegmentStyle
import kotlin.math.roundToInt

@Composable
internal fun PlayerParamsSheet(
    sheet: ParamsSheetState,
    decodeChoice: ParamsChoice,
    tab: ParamsTab,
    onTabSelected: (ParamsTab) -> Unit,
    osdVisible: Boolean,
    onToggleOsd: () -> Unit,
    slideFromEnd: Boolean,
    onDismiss: () -> Unit,
) {
    AVBoxBottomSheet(
        onDismissRequest = onDismiss,
        slideFromEnd = slideFromEnd,
        title = stringResource(R.string.player_menu_more),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        // 叠在视频上：采样层抓不到视频像素，竖屏贴底必须用纯色底，磨砂只会退化成半透明盖板
        opaque = true,
        cancelEnabled = false,
        confirmEnabled = false,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                // ⚠️ 外层面板是 wrapContentHeight，传给子项的是**无界高度**；
                // 直接在里面放 verticalScroll 会抛
                // "Vertically scrollable component was measured with an infinity maximum height"
                // 而崩溃（真机：点「参数」→ 进程崩溃 → 回到详情页显示「暂无片源」）。
                // 这里给一个确定的高度上限，滚动容器才有界。
                .heightIn(max = playerDim(R.dimen.vs_640))
                .verticalScroll(rememberScrollState())
                .padding(
                    start = playerDim(R.dimen.vs_30),
                    end = playerDim(R.dimen.vs_30),
                    bottom = playerDim(R.dimen.vs_30),
                ),
        ) {
            // tab 与内容**一起滚动**（不固定在顶部）：面板本身高度有限，
            // 固定 tab 会额外占一行，小屏下留给内容的可见区域太少。
            CapsuleSegmentedButton(
                options = listOf(
                    SegmentOption(
                        label = stringResource(R.string.player_menu_params),
                        value = ParamsTab.Playback,
                        iconPainter = painterResource(R.drawable.player_ic_params_playback),
                    ),
                    SegmentOption(
                        label = stringResource(R.string.player_menu_picture),
                        value = ParamsTab.Picture,
                        iconPainter = painterResource(R.drawable.player_ic_params_picture),
                    ),
                ),
                selectedValue = tab,
                onOptionSelected = onTabSelected,
                modifier = Modifier.fillMaxWidth(),
                style = SegmentStyle.Separated,
                containerColor = MaterialTheme.colorScheme.surfaceBright,
                pressMorph = true,
            )
            // tab 与卡片之间用小间距（12dp）：原来 vs_30 在 1080p 上约 15dp，
            // 叠加卡片自身留白后显得很空，与卡片之间的 2dp 细缝不在一个量级。
            Spacer(Modifier.height(12.dp))
            when (tab) {
                ParamsTab.Playback -> PlaybackParams(sheet, decodeChoice, osdVisible, onToggleOsd, onDismiss)
                ParamsTab.Picture -> PictureParams(sheet.picture)
            }
        }
    }
}

@Composable
private fun PlaybackParams(
    sheet: ParamsSheetState,
    decodeChoice: ParamsChoice,
    osdVisible: Boolean,
    onToggleOsd: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        // 整块设置卡片：与设置页同构，逐行拼首/中/尾圆角。
        // 所有行都不带图标（纯文字标题 + 右侧控件），行高统一走 SheetSettingsRowMinHeight。
        SheetSettingsGroup {
            ParamsChoiceGroup(
                R.string.player_params_player,
                sheet.player,
                position = SettingsCardPosition.FIRST,
            )
            ParamsChoiceGroup(
                R.string.settings_play_decode,
                decodeChoice,
                position = SettingsCardPosition.MIDDLE,
            )
            ParamsSliderGroup(R.string.player_params_speed, sheet.speed, position = SettingsCardPosition.MIDDLE)
            // 片头片尾：标题一行、三个操作按钮一行
            ParamsTimeGroup(sheet, SettingsCardPosition.MIDDLE)
            ParamsChoiceGroup(
                R.string.live_group_scale,
                sheet.scale,
                position = SettingsCardPosition.MIDDLE,
                // 画面比例选项多（6 档），单行会挤，保持两行形态
                singleLine = false,
            )
            // 末行必须给 LAST 才能收下圆角。是否有弹幕入口决定谁是末行。
            val hasDanmuEntry = sheet.onSearchDanmu != null
            SheetSettingsRow(
                title = stringResource(R.string.player_info),
                position = if (hasDanmuEntry) {
                    SettingsCardPosition.MIDDLE
                } else {
                    SettingsCardPosition.LAST
                },
                trailing = {
                    Switch(checked = osdVisible, onCheckedChange = { onToggleOsd() })
                },
            )
            if (hasDanmuEntry) {
                val dismissThen = LocalSheetDismissThen.current
                SheetSettingsRow(
                    title = stringResource(R.string.player_menu_search_danmu),
                    position = SettingsCardPosition.LAST,
                    trailing = { EntryChevron() },
                    onClick = {
                        dismissThen {
                            sheet.onSearchDanmu?.invoke()
                            onDismiss()
                        }
                    },
                )
            }
        }
        // 底部留白由外层 Column 的 `bottom = vs_30` 统一给，
        // 这里**不再叠加 Spacer**（之前两层相加导致与底部隔得过多）。
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ParamsChoiceGroup(
    @StringRes labelRes: Int,
    choice: ParamsChoice,
    position: SettingsCardPosition = SettingsCardPosition.MIDDLE,
    /** true：标题与选项同一行（选项放右侧）；false：标题一行、选项换行在下方 */
    singleLine: Boolean = true,
) {
    if (!singleLine) {
        // 两行形态：标题独占首行，选项换到下一行左对齐（选项多的组用这个）
        SheetSettingsRow(
            title = stringResource(labelRes),
            position = position,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(playerDim(R.dimen.vs_8)),
                verticalArrangement = Arrangement.spacedBy(playerDim(R.dimen.vs_8)),
            ) {
                choice.options.forEachIndexed { index, option ->
                    SheetButton(
                        text = option,
                        selected = index == choice.selected,
                        onClick = { choice.onSelect(index) },
                        contentPadding = playerDim(R.dimen.vs_15),
                    )
                }
            }
        }
        return
    }
    // 单行形态：标题与选项同一行，选项放 trailing（右侧）。
    SheetSettingsRow(
        title = stringResource(labelRes),
        position = position,
        trailing = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(playerDim(R.dimen.vs_8)),
                verticalArrangement = Arrangement.spacedBy(playerDim(R.dimen.vs_8)),
            ) {
                choice.options.forEachIndexed { index, option ->
                    SheetButton(
                        text = option,
                        selected = index == choice.selected,
                        onClick = { choice.onSelect(index) },
                        contentPadding = playerDim(R.dimen.vs_15),
                    )
                }
            }
        },
    )
}

@Composable
private fun ParamsSliderGroup(
    @StringRes labelRes: Int,
    choice: ParamsChoice,
    position: SettingsCardPosition = SettingsCardPosition.MIDDLE,
) {
    var index by remember(choice) { mutableFloatStateOf(choice.selected.toFloat()) }
    val stop = index.roundToInt().coerceIn(choice.options.indices)
    SheetSettingsRow(
        title = stringResource(labelRes),
        position = position,
        trailing = {
            Text(
                text = choice.options[stop],
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = SheetSmallButtonTextSize,
                fontWeight = SheetSmallButtonFontWeight,
                maxLines = 1,
            )
        },
    ) {
        // 滑条横跨整行：放在 content 里独占一行，避免和标题抢宽度
        Slider(
            value = index,
            onValueChange = { index = it },
            onValueChangeFinished = { choice.onSelect(index.roundToInt().coerceIn(choice.options.indices)) },
            valueRange = 0f..(choice.options.size - 1).toFloat(),
            steps = choice.options.size - 2,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 片头片尾设置：标题与三个操作按钮**同一行**（按钮放右侧 trailing）。
 */
@Composable
private fun ParamsTimeGroup(
    sheet: ParamsSheetState,
    position: SettingsCardPosition = SettingsCardPosition.MIDDLE,
) {
    val startActive = sheet.timeStartText.isNotEmpty()
    val endActive = sheet.timeEndText.isNotEmpty()
    SheetSettingsRow(
        title = stringResource(R.string.player_params_time),
        position = position,
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(playerDim(R.dimen.vs_8))) {
                SheetButton(
                    text = timeMarkText(sheet.timeStartText, R.string.player_time_start, R.string.player_params_set_start),
                    selected = startActive,
                    onClick = sheet.onSetTimeStart,
                    contentPadding = playerDim(R.dimen.vs_15),
                )
                SheetButton(
                    text = timeMarkText(sheet.timeEndText, R.string.player_time_end, R.string.player_params_set_end),
                    selected = endActive,
                    onClick = sheet.onSetTimeEnd,
                    contentPadding = playerDim(R.dimen.vs_15),
                )
                SheetActionButton(
                    text = stringResource(R.string.common_clear),
                    onClick = sheet.onResetTime,
                )
            }
        },
    )
}

@Composable
private fun timeMarkText(time: String, @StringRes labelRes: Int, @StringRes setRes: Int): String =
    if (time.isEmpty()) stringResource(setRes) else "${stringResource(labelRes)} $time"
