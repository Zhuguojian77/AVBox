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
 */
@Composable
fun CacheBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(CacheBadgeSize)
            .clip(RoundedCornerShape(CacheBadgeCorner))
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_play_cache),
            contentDescription = stringResource(R.string.history_cached_badge),
            tint = MaterialTheme.colorScheme.onPrimary,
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
 */
@Composable
fun CacheCornerBadge(
    modifier: Modifier = Modifier,
    badgeSize: Dp = CacheCornerBadgeSize,
    cornerRadius: Dp = CacheCornerBadgeCorner,
    iconSize: Dp = CacheCornerBadgeIconSize,
    iconInset: Dp = CacheCornerBadgeIconInset,
) {
    val color = MaterialTheme.colorScheme.primary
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
            drawPath(path, color)
        }
        // 图标放在折角的直角内侧：折角是 45° 斜边，居中会压到斜边外，所以偏移到左上角。
        Icon(
            painter = painterResource(R.drawable.ic_play_cache),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary,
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