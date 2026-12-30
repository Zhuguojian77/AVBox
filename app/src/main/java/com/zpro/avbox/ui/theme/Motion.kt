package com.zpro.avbox.ui.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * 全项目唯一的动效参数表。
 *
 * 口径：
 * - 位移 / 缩放 / 尺寸 / 重排统一用弹簧（跟手、可打断、新目标自动接着当前速度跑）；
 * - 透明度 / 颜色这类无方向的变化用 tween，不做回弹；
 * - 同类变化取同一个 token，不要在调用点另写 spring(...) / tween(...) 字面量。
 *
 * 所有 Compose 动画都会自动尊重系统「动画时长缩放 / 移除动画」设置；
 * 自己用帧循环驱动的装饰动画（骨架微光、音乐波形、轮播）必须用
 * [rememberReducedMotion] 跳过，避免系统要求减少动态效果时仍在动。
 */
object Motion {

    /** 标准曲线（内容进场 / 颜色过渡 / 面板淡入共用）。 */
    val standardEasing: Easing = FastOutSlowInEasing

    /** 进场减速曲线（快起慢收）。 */
    val enterEasing: Easing = LinearOutSlowInEasing

    /** 退场加速曲线（慢起快收）。 */
    val exitEasing: Easing = FastOutLinearInEasing

    /** 按压反馈：轻、快，松手带极轻微回弹（项目既有口径）。 */
    val pressSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.75f,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = 0.001f,
    )

    /** 小尺寸控件（指示点 / 胶囊等）宽度变化的按压缩放型弹簧。 */
    val pressDpSpring: SpringSpec<Dp> = spring(
        dampingRatio = 0.75f,
        stiffness = Spring.StiffnessMediumLow,
    )

    /** 内容切换（列表 ↔ 空态、搜索历史大块内容）的淡入淡出：无回弹。 */
    val contentFadeSpring: SpringSpec<Float> = spring(
        stiffness = Spring.StiffnessMediumLow,
    )

    /** 顶部动作区 / 小面积控件切换：比整块内容切换更脆一点。 */
    val actionSpring: SpringSpec<Float> = spring(
        stiffness = Spring.StiffnessMedium,
    )

    /** 列表项重排（Modifier.animateItem 的 placementSpec）。 */
    val placementSpring: SpringSpec<IntOffset> = spring(
        stiffness = Spring.StiffnessMediumLow,
    )

    /** 横向小位移切换（分段 / 排版切换）的位移动画。 */
    val actionSlideSpring: SpringSpec<IntOffset> = spring(
        stiffness = Spring.StiffnessMedium,
    )

    /** 面板 / 菜单缩放进出场：略带回弹；收紧收尾阈值，避免最后 1% 目视跳变。 */
    val panelScaleSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.82f,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = 0.0005f,
    )

    /** 面板 / 页面整块位移：临界阻尼、无过冲（1% 过冲在整屏位移上会放大成 8~10dp 回弹）。 */
    val panelSlideSpring: SpringSpec<Float> = spring(
        dampingRatio = 1f,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = 0.0003f,
    )

    /** 面板 / 菜单透明度淡入淡出。 */
    val panelAlphaTween: TweenSpec<Float> = tween(
        durationMillis = 210,
        easing = standardEasing,
    )

    /** 面板缩放入场起始缩放值。 */
    const val PANEL_ENTER_SCALE = 0.9f

    /** 内容展开 / 收起的尺寸变化（如简介展开）。 */
    val resizeSpring: SpringSpec<IntSize> = spring(
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = IntSize(1, 1),
    )

    /** 选中态 / 玻璃底色 / 图标着色等颜色过渡。 */
    val colorTween: TweenSpec<Color> = tween(
        durationMillis = 220,
        easing = standardEasing,
    )

    /** 缺省页进场（220ms 上浮淡入，规范锁定）。 */
    val appearTween: TweenSpec<Float> = tween(
        durationMillis = 220,
        easing = standardEasing,
    )

    /** 通用内容交叉淡入淡出（AnimatedContent 默认口径）。 */
    val contentTransform: ContentTransform
        get() = fadeIn(contentFadeSpring) togetherWith fadeOut(contentFadeSpring)

    /** 动作区切换的交叉淡入淡出。 */
    val actionTransform: ContentTransform
        get() = fadeIn(actionSpring) togetherWith fadeOut(actionSpring)

    /** 整块内容进场：淡入 + 轻微放大。 */
    fun scaleFadeTransform(
        initialScale: Float = 0.8f,
        spec: FiniteAnimationSpec<Float> = actionSpring,
    ): ContentTransform = (
        fadeIn(spec) + scaleIn(initialScale = initialScale, animationSpec = spec)
    ).togetherWith(
        fadeOut(spec) + scaleOut(targetScale = initialScale, animationSpec = spec),
    )

    /** 局部元素进场：淡入 + 轻微放大。 */
    fun scaleFadeEnter(
        initialScale: Float = 0.92f,
        spec: FiniteAnimationSpec<Float> = actionSpring,
    ): EnterTransition = fadeIn(spec) + scaleIn(initialScale = initialScale, animationSpec = spec)

    /** 局部元素退场：淡出 + 轻微缩小。 */
    fun scaleFadeExit(
        targetScale: Float = 0.92f,
        spec: FiniteAnimationSpec<Float> = actionSpring,
    ): ExitTransition = fadeOut(spec) + scaleOut(targetScale = targetScale, animationSpec = spec)
}

/**
 * 系统是否开启了「移除动画 / 动画时长缩放为 0」。
 *
 * Compose 自带的 animate*AsState / AnimatedVisibility / Animatable 会自动跟随系统缩放，
 * 这里只给**手动帧循环**的装饰动画做判断（骨架微光、音乐波形、自动轮播、跑马灯）。
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    var reduced by remember(context) { mutableStateOf(readAnimatorDurationScale(context) == 0f) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = readAnimatorDurationScale(context) == 0f
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}

private fun readAnimatorDurationScale(context: Context): Float =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
