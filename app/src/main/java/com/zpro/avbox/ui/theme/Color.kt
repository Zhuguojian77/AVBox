package com.zpro.avbox.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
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
 * 筛选 chip 的「白底」配色（首页分类筛选 / 筛选弹窗共用）。
 *
 * 未选中 = **浅色主题纯白实底 + 黑字，深色主题退一档到 `surfaceContainerHighest` + `onSurface`**。
 * 深色下不能直接用纯白：白底在深色面板上会亮成一片、压过选中态；这里取比面板亮一档的深灰，
 * 既能看出边界，也不会抢走 `primaryContainer` 选中态的视觉重心。
 * 判据看 `surface` 亮度而不是 `isSystemInDarkTheme()` —— 主题可被用户强制成浅/深。
 *
 * 调用点配合 [ChipNoBorder] 压掉 M3 默认那条 `outlineVariant` 灰描边。选中态保持全项目口径不变。
 */
@Composable
fun ColorScheme.filterChipColorsOnWhite(): SelectableChipColors =
    FilterChipDefaults.filterChipColors(
        containerColor = filterChipNeutralContainer(),
        labelColor = filterChipNeutralLabel(),
        selectedContainerColor = primaryContainer,
        selectedLabelColor = onPrimaryContainer,
        disabledContainerColor = filterChipNeutralContainer().copy(alpha = 0.4f),
        disabledLabelColor = filterChipNeutralLabel().copy(alpha = 0.5f),
    )

/**
 * 坐在卡片上的筛选 chip 配色（主题设置页「配色风格」那排）。
 *
 * 与 [filterChipColorsOnWhite] 的唯一差别是未选中底色走 [filterChipOnCardContainer]：
 * 卡片底色本身已接近纯白，chip 不能再给纯白。其余（选中态、禁用态、无描边）完全一致。
 */
@Composable
fun ColorScheme.filterChipColorsOnCard(): SelectableChipColors =
    FilterChipDefaults.filterChipColors(
        containerColor = filterChipOnCardContainer(),
        labelColor = filterChipNeutralLabel(),
        selectedContainerColor = primaryContainer,
        selectedLabelColor = onPrimaryContainer,
        disabledContainerColor = filterChipOnCardContainer().copy(alpha = 0.4f),
        disabledLabelColor = filterChipNeutralLabel().copy(alpha = 0.5f),
    )

/**
 * 未选中筛选 chip 的底色 / 文字色。
 *
 * 抽成一对函数供 `FilterChip` 与自绘胶囊（首页 `HomeFilterChip`）共用，
 * 保证两处形态在深浅主题下都一致：浅色 = 白底黑字，深色 = 面板上一档深灰 + `onSurface`。
 */
@Composable
fun ColorScheme.filterChipNeutralContainer(): Color =
    if (surface.luminance() < 0.5f) surfaceContainerHighest else Color.White

@Composable
fun ColorScheme.filterChipNeutralLabel(): Color =
    if (surface.luminance() < 0.5f) onSurface else Color.Black

/**
 * 坐在卡片上的筛选 chip 中性底色（主题设置页「配色风格」那排）。
 *
 * 这些 chip 的父级是 `SettingsCard`，底色 `cardContainer`(=`surfaceBright`)：浅色主题下
 * 卡片本身就接近纯白，chip 再给纯白会直接融进卡片、只剩文字浮着。所以底色不写死，
 * 而是从卡片色**朝反方向推一档** —— 浅色压暗、深色提亮，深浅两套主题都保证有边界。
 *
 * 与 [filterChipNeutralContainer] 的区别：那个是给「页面底 / 弹窗底」用的（直接给白/深灰），
 * 这个是给「卡面」用的（相对卡面推导）。不要把两者合并。
 */
@Composable
fun ColorScheme.filterChipOnCardContainer(): Color {
    val card = cardContainer
    return if (card.luminance() < 0.5f) {
        lerp(card, Color.White, 0.12f)
    } else {
        lerp(card, Color.Black, 0.06f)
    }
}

/**
 * 播放器 / 下载面板里的小按钮统一配色：实底 + 深色文字，选中态用主题色实底。
 *
 * 这些面板的背景偏灰（`sheetContainerColor` 压过一档明度），透明底芯片几乎看不出边界。
 * 与筛选 chip 同一口径：浅色 = 白实底黑字，深色 = 面板上一档深灰 + `onSurface`。
 *
 * ⚠️ 不要给未选中态加灰边框：面板底已经偏灰，再加一圈描边会显得脏（用户明确要求去掉）。
 * 选中态靠**实色填充**区分，而不是描边。
 */
@Composable
fun chipWhite(): SelectableChipColors = FilterChipDefaults.filterChipColors(
    containerColor = MaterialTheme.colorScheme.filterChipNeutralContainer(),
    labelColor = MaterialTheme.colorScheme.filterChipNeutralLabel(),
    selectedContainerColor = MaterialTheme.colorScheme.primary,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
    disabledContainerColor = MaterialTheme.colorScheme.filterChipNeutralContainer().copy(alpha = 0.4f),
    disabledLabelColor = MaterialTheme.colorScheme.filterChipNeutralLabel().copy(alpha = 0.5f),
)

/**
 * 芯片用的「无边框」。
 *
 * 不传 `border` 时 M3 会画一条默认的 `outlineVariant` 描边，在白底芯片外圈形成灰边
 * （用户明确要求去掉）。传 0 宽透明描边即可压掉，同时保持 `FilterChip` 的尺寸不变。
 */
val ChipNoBorder = BorderStroke(0.dp, Color.Transparent)
