package com.zpro.avbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.ui.player.SheetSettingsRow
import com.zpro.avbox.ui.player.SheetSettingsRowMinHeight
import com.zpro.avbox.ui.player.SheetSettingsTitleSize
import androidx.compose.ui.text.font.FontWeight
import com.zpro.avbox.ui.components.SettingsCard
import com.zpro.avbox.ui.components.SettingsCardPosition

private val ReminderHours = 0..23

private val HourMenuMaxHeight = 280.dp

private const val ReminderSheetHeightFraction = 0.6f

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

            // ② 更新时间：点击展开小时菜单
            SettingsCard(position = SettingsCardPosition.MIDDLE) {
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = SheetSettingsRowMinHeight)
                            .clickable { timeMenuOpen = true }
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
                    Box(modifier = Modifier.align(Alignment.BottomEnd)) {
                        AVBoxOptionMenu(
                            expanded = timeMenuOpen,
                            options = hourOptions,
                            selectedIndex = selectedHour,
                            onSelect = { index ->
                                timeMenuOpen = false
                                selectedHour = index
                            },
                            onDismissRequest = { timeMenuOpen = false },
                            modifier = Modifier.heightIn(max = HourMenuMaxHeight),
                        )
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
