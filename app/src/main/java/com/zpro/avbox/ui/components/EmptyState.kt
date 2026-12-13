@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.zpro.avbox.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R

private const val EmptyStateAppearMs = 220

private val EmptyStateRise = 10.dp

private val EmptyStateCardShape = RoundedCornerShape(28.dp)

private val EmptyStateCardCompactShape = RoundedCornerShape(20.dp)

/** 缺省页图标底：圆角矩形（系统风格的四分之一圆角，不用正圆）。 */
private val EmptyStateIconShape = RoundedCornerShape(percent = 32)

/** 缺省页上的操作按钮。 */
class EmptyStateAction(
    val label: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
)

/**
 * 统一的缺省页（空 / 失败）。
 *
 * 系统风格的三段结构：圆角矩形图标底 → 标题 → 说明 → 操作，进场做一次轻微上浮淡入。
 * 图标底与图标都取主题色（`primaryContainer` / `onPrimaryContainer`），换主题 / 动态取色即时跟随。
 * 数据与文案由调用方给，这里只负责呈现。
 *
 * @param compact 行内/分区内的轻量形态（小图标、小字号，默认自带卡片底）。
 * @param card 是否铺一层 `surfaceBright` 卡片底；页面级居中缺省一般关掉。
 */
@Composable
fun EmptyStateView(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    icon: ImageVector? = null,
    @DrawableRes iconRes: Int? = null,
    primaryAction: EmptyStateAction? = null,
    secondaryAction: EmptyStateAction? = null,
    compact: Boolean = false,
    card: Boolean = compact,
) {
    // 只有页面级缺省做进场动画：行内 compact 形态在列表里会被回收重建，
    // 每次滚回来都重播一次淡入，看起来像闪烁。
    val appear = remember { Animatable(if (compact) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!compact) appear.animateTo(1f, tween(EmptyStateAppearMs, easing = FastOutSlowInEasing))
    }
    Column(
        modifier = modifier
            .then(
                if (card) {
                    Modifier
                        .clip(if (compact) EmptyStateCardCompactShape else EmptyStateCardShape)
                        .background(MaterialTheme.colorScheme.surfaceBright)
                } else {
                    Modifier
                },
            )
            .graphicsLayer {
                alpha = appear.value
                translationY = (1f - appear.value) * EmptyStateRise.toPx()
            }
            .padding(
                horizontal = if (compact) 20.dp else 24.dp,
                vertical = if (compact) 18.dp else 24.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (icon != null || iconRes != null) {
            Box(
                modifier = Modifier
                    .size(if (compact) 44.dp else 72.dp)
                    .clip(EmptyStateIconShape)
                    // 图标底取主题色（primaryContainer），与标题/说明的灰阶拉开层次。
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                val tint = MaterialTheme.colorScheme.onPrimaryContainer
                val iconModifier = Modifier.size(if (compact) 22.dp else 34.dp)
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = iconModifier,
                    )
                } else {
                    Icon(
                        painter = painterResource(iconRes ?: R.drawable.ic_empty_record),
                        contentDescription = null,
                        tint = tint,
                        modifier = iconModifier,
                    )
                }
            }
            Spacer(Modifier.height(if (compact) 12.dp else 16.dp))
        }
        Text(
            text = title,
            style = if (compact) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.titleMedium
            },
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (!message.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = message,
                style = if (compact) {
                    MaterialTheme.typography.bodySmall
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 320.dp),
            )
        }
        if (primaryAction != null || secondaryAction != null) {
            Spacer(Modifier.height(if (compact) 12.dp else 18.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                primaryAction?.let { action ->
                    val interactionSource = remember { MutableInteractionSource() }
                    Button(
                        onClick = action.onClick,
                        modifier = Modifier.pressScale(interactionSource),
                        shapes = PressMorphButtonShapes,
                        // ⚠️ 必须用实底 primary：`filledTonalButtonColors` 的 container 是低对比的
                        // surface 色调，叠在同样是 surface 系的页面底上几乎看不出按钮形状，
                        // 真机上会被当成"文字按钮"（2026-12-12 用户两次反馈）。
                        colors = ButtonDefaults.buttonColors(),
                        interactionSource = interactionSource,
                    ) {
                        action.icon?.let {
                            Icon(imageVector = it, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(text = action.label, style = MaterialTheme.typography.labelLarge)
                    }
                }
                secondaryAction?.let { action ->
                    TextButton(onClick = action.onClick) {
                        Text(text = action.label, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/**
 * 加载失败缺省页。
 *
 * **统一一种文案**：不再区分「网络未连接」与「加载失败」—— 用户无法据此采取不同动作，
 * 细分只会让人以为是两套逻辑（2026-12-12 明确要求合并）。需要页面自己的措辞时传 [title]。
 */
@Composable
fun LoadFailureState(
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    title: String? = null,
    message: String? = null,
    retryLabel: String = stringResource(R.string.common_retry),
    compact: Boolean = false,
    card: Boolean = compact,
) {
    EmptyStateView(
        title = title ?: stringResource(R.string.common_load_failed_network),
        message = message,
        icon = Icons.Rounded.CloudOff,
        primaryAction = onRetry?.let {
            EmptyStateAction(label = retryLabel, onClick = it)
        },
        compact = compact,
        card = card,
        modifier = modifier,
    )
}