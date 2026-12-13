package com.zpro.avbox.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

val ColorScheme.cardContainer: Color
    get() = surfaceBright

val SuccessGreen: Color = Color(0xFF4CAF50)

fun ColorScheme.toPureBlack(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainer = Color.Black,
    surfaceContainerLow = Color(0xFF060606),
    surfaceContainerHigh = Color(0xFF0B0B0B),
    surfaceContainerHighest = Color(0xFF121212),
    surfaceBright = Color(0xFF141414),
    surfaceVariant = Color(0xFF1A1A1A),
    surfaceTint = Color.Black,
)

@Composable
fun ColorScheme.filterChipColors(containerColor: Color = Color.Transparent): SelectableChipColors =
    FilterChipDefaults.filterChipColors(
        containerColor = containerColor,
        selectedContainerColor = primaryContainer,
        selectedLabelColor = onPrimaryContainer,
    )

/**
 * 播放器 / 下载面板里的小按钮统一配色：**白色实底 + 深色文字**，选中态用主题色实底。
 *
 * 这些面板的背景偏灰（`sheetContainerColor` 压过一档明度），透明底芯片几乎看不出边界。
 * 白实底在深浅两套配色下都是最高对比，且与面板内其他白色按钮一致。
 *
 * ⚠️ 未选中时文字固定 `Color.Black` 而不是 `onSurface` —— 白底配 onSurface 在深色主题下是白字，看不见。
 * ⚠️ 不要给未选中态加灰边框：面板底已经偏灰，再加一圈描边会显得脏（用户明确要求去掉）。
 * 选中态靠**实色填充**区分，而不是描边。
 */
@Composable
fun chipWhite(): SelectableChipColors = FilterChipDefaults.filterChipColors(
    containerColor = Color.White,
    labelColor = Color.Black,
    selectedContainerColor = MaterialTheme.colorScheme.primary,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
    disabledContainerColor = Color.White.copy(alpha = 0.4f),
    disabledLabelColor = Color.Black.copy(alpha = 0.5f),
)

/**
 * 芯片用的「无边框」。
 *
 * 不传 `border` 时 M3 会画一条默认的 `outlineVariant` 描边，在白底芯片外圈形成灰边
 * （用户明确要求去掉）。传 0 宽透明描边即可压掉，同时保持 `FilterChip` 的尺寸不变。
 */
val ChipNoBorder = BorderStroke(0.dp, Color.Transparent)
