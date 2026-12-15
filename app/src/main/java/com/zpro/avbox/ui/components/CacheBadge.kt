package com.zpro.avbox.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R

/**
 * 小圆角方块 + 缓存图标：标识「这一集本地已缓存」，不抢文字信息。
 *
 * 与 [CacheCornerBadge] 同色（次要主题色），两处缓存标识在全项目保持同一身份色。
 */
@Composable
fun CacheBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(CacheBadgeSize)
            .clip(RoundedCornerShape(CacheBadgeCorner))
            .background(MaterialTheme.colorScheme.secondary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_play_cache),
            contentDescription = stringResource(R.string.history_cached_badge),
            tint = MaterialTheme.colorScheme.onSecondary,
            modifier = Modifier.size(CacheBadgeIconSize),
        )
    }
}

/**
 * 贴边角标：左上角一块实底直角三角形（斜边朝右下），里面放缓存图标。
 *
 * 用于选集芯片这类「没有图片可压」的小卡片 —— 贴边折角比方块图标更轻，
 * 又能在有限空间里带上标识。圆角与芯片左上角一致（[cornerRadius]），
 * 不裁会溢出芯片圆角、在透明区露出一块直角。
 *
 * 颜色用**次要色系**（[MaterialTheme.colorScheme].secondary 家族），不是 primary：
 * 芯片选中态本身就是 primary 实底，同色折角会融进去。且选中态必须换用
 * `secondaryContainer` 这一档：`secondary` 与 `primary` 在 M3 里**同一明度**、只差彩度，
 * 压在选中芯片上还是不够醒目；`secondaryContainer` 在浅色主题是浅粉（亮）、深色主题是深红（暗），
 * 与 primary 实底明度拉开，白底芯片下仍用常规 `secondary` 保持清楚。
 * 纯直角折角、不加投影/折痕。
 */
@Composable
fun CacheCornerBadge(
    modifier: Modifier = Modifier,
    /** 脚下的芯片是否处于选中态（primary 实底）：是则改用 secondaryContainer 色阶保证对比。 */
    chipSelected: Boolean = false,
    badgeSize: Dp = CacheCornerBadgeSize,
    cornerRadius: Dp = CacheCornerBadgeCorner,
    iconSize: Dp = CacheCornerBadgeIconSize,
    iconInset: Dp = CacheCornerBadgeIconInset,
) {
    val scheme = MaterialTheme.colorScheme
    val fill = if (chipSelected) scheme.secondaryContainer else scheme.secondary
    val foreground = if (chipSelected) scheme.onSecondaryContainer else scheme.onSecondary
    val description = stringResource(R.string.history_cached_badge)
    Box(
        modifier = modifier
            .size(badgeSize)
            .clip(RoundedCornerShape(topStart = cornerRadius))
            .semantics { contentDescription = description },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val path = Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width, 0f)
                lineTo(0f, size.height)
                close()
            }
            drawPath(path, fill)
        }
        // 图标放在折角的直角内侧：折角是 45° 斜边，居中会压到斜边外，所以偏移到左上角。
        Icon(
            painter = painterResource(R.drawable.ic_play_cache),
            contentDescription = null,
            tint = foreground,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = iconInset, top = iconInset)
                .size(iconSize),
        )
    }
}

private val CacheBadgeSize = 20.dp

private val CacheBadgeCorner = 6.dp

private val CacheBadgeIconSize = 14.dp

/**
 * 贴边角标尺寸。
 *
 * 两个几何约束（否则图标会被裁掉或落到折角外）：
 */
private val CacheCornerBadgeSize = 26.dp
private val CacheCornerBadgeCorner = 12.dp
private val CacheCornerBadgeIconSize = 12.dp
private val CacheCornerBadgeIconInset = 1.5.dp