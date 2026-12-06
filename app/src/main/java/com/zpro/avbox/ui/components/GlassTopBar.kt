package com.zpro.avbox.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.zpro.avbox.ui.navbar.InteractiveHighlight
import com.zpro.avbox.ui.theme.LiquidGlassState
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.min

internal val LocalTopBarGlassBackdrop = compositionLocalOf<LayerBackdrop?> { null }

internal val LocalTopBarGlassPauseRecording = compositionLocalOf { { false } }

@Composable
fun Modifier.glassTopBarSurface(
    shape: Shape,
    fallbackColor: Color,
    pressEffect: Boolean = true,
): Modifier = glassSurface(LocalTopBarGlassBackdrop.current, shape, fallbackColor, pressEffect)

@Composable
fun Modifier.glassSurface(
    shape: Shape,
    fallbackColor: Color,
    pressEffect: Boolean = true,
): Modifier = glassSurface(emptyBackdrop(), shape, fallbackColor, pressEffect)

/** 磨砂模糊半径（普通模糊，不复用液态玻璃的折射/高光参数） */
private val FrostedBlurRadius = 26.dp

/**
 * 磨砂底的不透明度与模糊半径：**对齐详情页信息卡**（`DetailCardAlpha = 0.5f`、无高光渐变底）。
 *
 * 详情页信息卡在 0.5 之下仍清晰，是因为它压在半透明底 + 白色描边之上；
 * 弹窗/面板没有那两层，因此沿用 0.5 会糊字，这里用 0.70 作为对应观感
 * （比 0.86 透、比 0.62 实，配合更大的模糊半径能压住背景噪点）。
 */
private const val FrostedContainerAlpha = 0.70f

/**
 * 普通磨砂模糊：**只做高斯模糊 + 半透明底色**，不含液态玻璃的折射、高光、阴影与按压形变。
 *
 * 用于从底部弹出的面板（下载选集 / 追更设置 / 订阅源）：要的是「背后内容糊掉」，
 * 不是「液态玻璃质感」。
 */
@Composable
internal fun Modifier.frostedSurface(
    backdrop: Backdrop?,
    shape: Shape,
    fallbackColor: Color,
    containerAlpha: Float = FrostedContainerAlpha,
): Modifier {
    val config = LiquidGlassState.config
    val blurEnabled = backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    if (!blurEnabled) {
        return this.clip(shape).background(fallbackColor)
    }
    val density = LocalDensity.current
    val blurPx = with(density) { FrostedBlurRadius.toPx() }
    // 底色更实：磨砂只用来"让背后内容退到背景"，不能盖住面板上的文字，
    // 0.72 时下拉/弹窗里的文字对比明显偏弱。
    val containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = containerAlpha)
    return this.drawBackdrop(
        backdrop = requireNotNull(backdrop),
        shape = { shape },
        effects = { blur(blurPx) },
        onDrawSurface = { drawRect(containerColor) },
    )
}

@Composable
private fun Modifier.glassSurface(
    backdrop: Backdrop?,
    shape: Shape,
    fallbackColor: Color,
    pressEffect: Boolean,
): Modifier {
    val config = LiquidGlassState.config
    val glassEnabled = backdrop != null &&
        config.controlsEnabled &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    if (!glassEnabled) {
        return this.clip(shape).background(fallbackColor)
    }

    val density = LocalDensity.current
    val blurPx = with(density) { config.blurDp.dp.toPx() }
    val distortionPx = with(density) { config.distortionDp.dp.toPx() }
    val supportsLens = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val isLightTheme = !isSystemInDarkTheme()
    val containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(
        alpha = 0.4f * config.containerAlphaScale
    )
    val animationScope = rememberCoroutineScope()
    val interactiveHighlight =
        if (pressEffect) remember(animationScope) { InteractiveHighlight(animationScope) } else null

    return this.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            colorControls(
                brightness = config.contentBrightness,
                contrast = config.contentContrast,
                saturation = config.contentSaturation,
            )
            blur(blurPx)
            if (supportsLens) {
                val refraction = min(distortionPx, size.minDimension / 2f)
                lens(
                    refraction,
                    refraction,
                    chromaticAberration = config.dispersion,
                )
            }
        },
        highlight = { Highlight.Default },
        shadow = {
            Shadow(
                radius = 8.dp,
                color = Color.Black.copy(if (isLightTheme) 0.1f else 0.2f),
            )
        },
        layerBlock = interactiveHighlight?.let(::pressGrowthLayerBlock),
        onDrawSurface = { drawRect(containerColor) },
    )
        .then(interactiveHighlight?.modifier ?: Modifier)
        .then(interactiveHighlight?.gestureModifier ?: Modifier)
}

private fun pressGrowthLayerBlock(
    interactiveHighlight: InteractiveHighlight,
): GraphicsLayerScope.() -> Unit = {
    val progress = interactiveHighlight.pressProgress
    if (progress > 0f && size.height > 0f && size.width > 0f) {
        val growthPx = 4.dp.toPx() * progress
        scaleY = 1f + growthPx / size.height
        scaleX = 1f + growthPx / size.maxDimension
    }
}