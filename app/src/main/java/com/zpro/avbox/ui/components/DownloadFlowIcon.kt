package com.zpro.avbox.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** 箭头在自身高度内上下移动的幅度 */
private const val ArrowTravelFraction = 0.35f

/** 箭头下移一个周期的时长 */
private const val ArrowFlowPeriodMs = 900

/**
 * 「正在下载」图标：箭头自上而下流动。
 *
 * 位移单向循环，透明度走三角波（0 → 1 → 0），保证 t=0 与 t=1 时状态一致，
 * 循环接缝处不会出现硬跳 —— 早先位移与 alpha 各用一套周期，重启瞬间能看见跳动。
 *
 * 缓存集数页与缓存卡片共用它，保证同一个「下载中」在两处是同一个视觉语言。
 */
@Composable
fun DownloadFlowIcon(
    iconRes: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    iconSize: Dp = 18.dp,
) {
    val transition = rememberInfiniteTransition(label = "downloadFlow")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(ArrowFlowPeriodMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "downloadFlowProgress",
    )
    val alpha = 1f - abs(progress * 2f - 1f)
    Icon(
        painter = painterResource(iconRes),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier
            .size(iconSize)
            .graphicsLayer {
                translationY = (progress * 2f - 1f) * size.height * ArrowTravelFraction
                this.alpha = alpha
            },
    )
}
