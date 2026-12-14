package com.zpro.avbox.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.ui.player.SheetSettingsRow
import com.zpro.avbox.ui.player.SheetSettingsRowMinHeight
import com.zpro.avbox.ui.player.SheetSettingsTitleSize
import com.zpro.avbox.ui.components.SettingsCard
import com.zpro.avbox.ui.components.SettingsCardPosition

private val ReminderHours = 0..23

/** 整点按钮每行个数：沿用「更新日」那排同款小按钮，但一行排六个（24 项正好四行排满）。 */
private const val HourPerRow = 6

private const val ReminderSheetHeightFraction = 0.6f

/**
 * 卡内展开的整点按钮：**与「更新日」同款小按钮，一行六个**。
 *
 * 24 项正好四行排满（6 × 4），不留空位、也不需要内部滚动，面板高度可预期。
 *
 * 复用 `WeekdayChip(sheetStyle = true)`：底色、圆角、字号、字重都跟更新日一模一样。
 */
@Composable
private fun HourChipRows(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.chunked(HourPerRow).forEachIndexed { rowIndex, row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                row.forEachIndexed { columnIndex, label ->
                    val index = rowIndex * HourPerRow + columnIndex
                    WeekdayChip(
                        label = label,
                        selected = index == selectedIndex,
                        onClick = { onSelect(index) },
                        modifier = Modifier.weight(1f),
                        sheetStyle = true,
                    )
                }
                // 末行不满时用等宽占位顶住，否则 weight 会把最后几格摊宽。
                repeat(HourPerRow - row.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
fun FollowReminderSheet(
    initialDays: Set<Int>,
    initialHour: Int,
    onDismissRequest: () -> Unit,
    onSave: (days: Set<Int>, hour: Int) -> Unit,
) {
    var selectedDays by rememberSaveable { mutableStateOf(initialDays) }
    var selectedHour by rememberSaveable { mutableStateOf(initialHour) }
    var timeMenuOpen by rememberSaveable { mutableStateOf(false) }

    val separator = stringResource(R.string.follow_days_separator)
    val timeText = formatReminderTime(selectedHour)
    val hourOptions = remember { ReminderHours.map { formatReminderTime(it) } }
    val dayLabels = WeekdayRes.map { stringResource(it) }
    val daysText = joinedDaysText(dayLabels, selectedDays, separator)

    AVBoxBottomSheet(
        onDismissRequest = onDismissRequest,
        title = stringResource(R.string.follow_reminder_title),
        modifier = Modifier.fillMaxHeight(ReminderSheetHeightFraction),
        cancelText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.common_save),
        onConfirm = { onSave(selectedDays, selectedHour) },
    ) {
        // 与播放页设置面板同一套卡片行：统一最小高度、统一标题字号、统一内边距。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // ① 更新日：标题一行、七个星期按钮一行
            SheetSettingsRow(
                title = stringResource(R.string.follow_update_day),
                position = SettingsCardPosition.FIRST,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    WeekdayRes.forEachIndexed { index, nameRes ->
                        WeekdayChip(
                            label = stringResource(nameRes),
                            selected = index in selectedDays,
                            onClick = {
                                selectedDays = if (index in selectedDays) {
                                    if (selectedDays.size > 1) selectedDays - index else selectedDays
                                } else {
                                    selectedDays + index
                                }
                            },
                            modifier = Modifier.weight(1f),
                            sheetStyle = true,
                        )
                    }
                }
            }

            // ② 更新时间：点一下在卡内**内联展开**整点列表
            //
            // ⚠️ 不要改用 `AVBoxOptionMenu`（DropdownMenu）：那是独立 Popup 窗口，
            // 打开时会让详情页小窗播放器的 SurfaceView 掉帧/变黑（用户实测反馈）。
            // 规范也一直是「点一下内联展开」（见 avbox-mobile-ui-spec §4 追剧提醒面板）。
            SettingsCard(position = SettingsCardPosition.MIDDLE) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = SheetSettingsRowMinHeight)
                            .clickable { timeMenuOpen = !timeMenuOpen }
                            .padding(horizontal = 16.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.follow_reminder_time),
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = SheetSettingsTitleSize,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = timeText,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = SheetSettingsTitleSize,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Filled.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(22.dp)
                                .rotate(if (timeMenuOpen) 90f else 0f),
                        )
                    }
                    if (timeMenuOpen) {
                        // 与上面的标题行同样左右 16dp 内缩，网格两边才和「更新日」那排对齐。
                        Box(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                            HourChipRows(
                                options = hourOptions,
                                selectedIndex = selectedHour,
                                onSelect = { index ->
                                    selectedHour = index
                                    timeMenuOpen = false
                                },
                            )
                        }
                    }
                }
            }

            // ③ 更新规则：标题在左、规则文字在右（同一字号、同一行高）
            SettingsCard(position = SettingsCardPosition.LAST) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = SheetSettingsRowMinHeight)
                        .padding(horizontal = 16.dp),
                ) {
                    Text(
                        text = stringResource(R.string.follow_reminder_rule),
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = SheetSettingsTitleSize,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.follow_summary, daysText, timeText),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = SheetSettingsTitleSize,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}
