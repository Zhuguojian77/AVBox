package com.zpro.avbox.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.ui.player.SheetSmallButtonBg
import com.zpro.avbox.ui.player.SheetSmallButtonHeight
import com.zpro.avbox.ui.player.SheetSmallButtonFontWeight
import com.zpro.avbox.ui.player.SheetSmallButtonShape
import com.zpro.avbox.ui.player.SheetSmallButtonTextSize
import com.zpro.avbox.ui.theme.cardContainer

internal val WeekdayRes = listOf(
    R.string.weekday_mon,
    R.string.weekday_tue,
    R.string.weekday_wed,
    R.string.weekday_thu,
    R.string.weekday_fri,
    R.string.weekday_sat,
    R.string.weekday_sun,
)

internal fun formatReminderTime(hour: Int): String =
    hour.toString().padStart(2, '0') + ":00"

internal fun joinedDaysText(labels: List<String>, days: Set<Int>, separator: String): String =
    labels.filterIndexed { index, _ -> index in days }.joinToString(separator)

@Composable
internal fun WeekdayChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badgeCount: Int = 0,
    todayOutline: Boolean = false,
    /** 紧凑形态：纵向内边距更小、字号更小 —— 用于「更新日」一行排满七个的场景 */
    compact: Boolean = false,
    /** 外观跟随播放面板的小按钮规格（浅灰底 / 小圆角 / 小字号 / 轻字重） */
    sheetStyle: Boolean = false,
) {
    val shape = if (sheetStyle) SheetSmallButtonShape else RoundedCornerShape(12.dp)
    val container = when {
        selected -> MaterialTheme.colorScheme.primaryContainer
        sheetStyle -> SheetSmallButtonBg()
        else -> MaterialTheme.colorScheme.cardContainer
    }
    Box(modifier = modifier) {
        Surface(
            onClick = onClick,
            shape = shape,
            color = container,
            border = if (todayOutline) {
                BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            } else {
                null
            },
            // sheetStyle 时高度与播放面板小按钮完全一致（不再靠文字 padding 撑开，
            // 否则七个小格子会比其它面板的按钮高出一截）
            modifier = if (sheetStyle) {
                Modifier.fillMaxWidth().height(SheetSmallButtonHeight)
            } else {
                Modifier.fillMaxWidth()
            },
        ) {
            Text(
                text = label,
                style = if (compact) {
                    MaterialTheme.typography.labelSmall
                } else {
                    MaterialTheme.typography.labelMedium
                },
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                textAlign = TextAlign.Center,
                maxLines = 1,
                // sheetStyle 时用播放面板小按钮的字号/字重（更小更轻）
                fontSize = if (sheetStyle) SheetSmallButtonTextSize else TextUnit.Unspecified,
                fontWeight = if (sheetStyle) SheetSmallButtonFontWeight else null,
                modifier = Modifier
                    .fillMaxWidth()
                    // ⚠️ sheetStyle 下高度已由 Surface 固定，这里**不能再加纵向 padding**：
                    // 内外相加会超过按钮高度，文字被裁掉（真机：更新日的字被挡了一半）。
                    .then(
                        if (sheetStyle) {
                            Modifier.wrapContentHeight()
                        } else {
                            Modifier.padding(vertical = if (compact) 8.dp else 12.dp)
                        }
                    ),
            )
        }
        if (badgeCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (badgeCount > 9) "9+" else badgeCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}
