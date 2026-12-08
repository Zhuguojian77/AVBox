package com.zpro.avbox.ui.components

import android.os.Build
import android.view.View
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.zpro.avbox.ui.navbar.InteractiveHighlight
import com.zpro.avbox.ui.theme.DialogGlassState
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

/**
 * 直播页弹窗不参与模糊：视频是独立合成层，且直播页面板按产品要求一律实色。
 * 由 `LivePlayActivity` 在 `SheetHostScaffold` 外层置 false。
 */
internal val LocalDialogBlurEnabled = compositionLocalOf { true }

/**
 * Popup（DropdownMenu）里的磨砂 backdrop。
 *
 * `LayerBackdrop` 的坐标换算假设消费者与录制层在**同一窗口**；Popup 是独立窗口，
 * 直接用会采到宿主页面左上角。这里用宿主 View 与 Popup View 的屏幕坐标差做平移，
 * 让模糊落在菜单真正背后那块内容上。
 */
internal class PopupOffsetBackdrop(
    private val layer: LayerBackdrop,
    private val hostView: View,
) : Backdrop {
    override val isCoordinatesDependent: Boolean = true

    /** Popup 内容组合阶段把自己的 View 填进来。 */
    var popupView: View? = null

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val popup = popupView ?: return
        val popupPos = IntArray(2).also { popup.getLocationOnScreen(it) }
        val hostPos = IntArray(2).also { hostView.getLocationOnScreen(it) }
        // 把宿主录制层平移，使宿主中 (dx, dy) 处的像素落在 Popup 的 (0, 0)。
        val dx = (popupPos[0] - hostPos[0]).toFloat()
        val dy = (popupPos[1] - hostPos[1]).toFloat()
        withTransform({ translate(-dx, -dy) }) {
            drawLayer(layer.graphicsLayer)
        }
    }
}

@Composable
internal fun rememberPopupBackdrop(base: LayerBackdrop?): PopupOffsetBackdrop? {
    val hostView = LocalDialogBackdropHostView.current
    return remember(base, hostView) {
        if (base != null && hostView != null) PopupOffsetBackdrop(base, hostView) else null
    }
}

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

/**
 * 弹窗标题行按钮底：沿用首页右上角按钮那套液态玻璃的**模糊 + 高光边框 + 阴影 + 按压形变**，
 * 但去掉了 `lens` 折射 —— 折射会把弹窗背后的内容整块挪位，小胶囊上看起来像「模糊的位置不对」。
 *
 * 弹窗嵌在采样层之外（见 `LocalDialogBackdrop` 注释），所以不能复用 [glassTopBarSurface]
 * （那层由顶栏提供，弹窗里为 null）。以下情况只画底色 + 边框 + 阴影、不做模糊：
 * - 播放页实色面板（`opaque`）与 `LivePlayActivity` 关掉了 `LocalDialogBlurEnabled`；
 * - 没有可用的弹窗采样层；
 * - 用户在主题里关掉了液态玻璃控件。
 */
@Composable
internal fun Modifier.dialogGlassButtonSurface(
    shape: Shape,
    fallbackColor: Color,
): Modifier {
    val glassConfig = LiquidGlassState.config
    if (!glassConfig.controlsEnabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        return this.clip(shape).background(fallbackColor)
    }
    val dialogConfig = DialogGlassState.config
    val density = LocalDensity.current
    val blurPx = with(density) { dialogConfig.blurDp.dp.toPx() }
    val blurEnabled = LocalDialogBlurEnabled.current &&
        LocalDialogBackdrop.current != null &&
        blurPx > 0f
    // 空 backdrop 也会画出底色/高光/阴影，只是没有可模糊的像素。
    val backdrop: Backdrop = if (blurEnabled) requireNotNull(LocalDialogBackdrop.current) else emptyBackdrop()
    val containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(
        // 与弹窗面同色同透明度：按钮叠在磨砂面板上时只多一层模糊 + 边框/阴影，
        // 不会出现「一块更透的矩形」。
        alpha = dialogConfig.containerAlpha,
    )
    val isLightTheme = !isSystemInDarkTheme()
    val animationScope = rememberCoroutineScope()
    val interactiveHighlight = remember(animationScope) { InteractiveHighlight(animationScope) }
    return this.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = { if (blurEnabled) blur(blurPx) },
        highlight = { Highlight.Default },
        shadow = {
            Shadow(
                radius = 8.dp,
                color = Color.Black.copy(if (isLightTheme) 0.1f else 0.2f),
            )
        },
        layerBlock = pressGrowthLayerBlock(interactiveHighlight),
        onDrawSurface = { drawRect(containerColor) },
    )
        .then(interactiveHighlight.modifier)
        .then(interactiveHighlight.gestureModifier)
}

/**
 * 普通磨砂模糊：**只做高斯模糊 + 半透明底色**，不含液态玻璃的折射、高光、阴影与按压形变。
 *
 * 用于从底部弹出的面板（下载选集 / 追更设置 / 订阅源）：要的是「背后内容糊掉」，
 * 不是「液态玻璃质感」。模糊半径与透明度由主题设置里的「弹窗模糊效果」统一控制；
 * 播放页的面板是 `opaque` / 侧滑实色，不走这里，因此不受设置影响。
 */
@Composable
internal fun Modifier.frostedSurface(
    backdrop: Backdrop?,
    shape: Shape,
    fallbackColor: Color,
): Modifier {
    val dialogConfig = DialogGlassState.config
    val blurEnabled = LocalDialogBlurEnabled.current &&
        backdrop != null &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    if (!blurEnabled) {
        return this.clip(shape).background(fallbackColor)
    }
    val density = LocalDensity.current
    val blurPx = with(density) { dialogConfig.blurDp.dp.toPx() }
    val containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = dialogConfig.containerAlpha)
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