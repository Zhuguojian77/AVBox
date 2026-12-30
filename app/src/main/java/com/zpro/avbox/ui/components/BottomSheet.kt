package com.zpro.avbox.ui.components

import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.ui.theme.ContinuousDialog
import com.zpro.avbox.ui.theme.ContinuousSheetStart
import com.zpro.avbox.ui.theme.ContinuousSheetTop
import com.zpro.avbox.ui.theme.Motion
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.capsule.ContinuousCapsule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AVBoxBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    containerColor: Color? = null,
    isScrollable: Boolean = true,
    headerContent: (@Composable () -> Unit)? = null,
    slideFromEnd: Boolean = false,
    /**
     * 用不透明底色代替磨砂。
     *
     * 播放页要开：面板叠在视频上，视频是 SurfaceView/TextureView（独立 View 树 +
     * 硬件合成层），Compose 采样层抓不到它的像素，磨砂只会退化成半透明盖板。
     */
    opaque: Boolean = false,
    /** 标题行左侧按钮文字（显隐由 [cancelEnabled] 控制） */
    cancelText: String = stringResource(R.string.common_cancel),
    /** 标题行右侧按钮文字（显隐由 [confirmEnabled] 控制） */
    confirmText: String = stringResource(R.string.common_confirm),
    /** false ⇒ 不渲染取消按钮（不是置灰）；默认显示 */
    cancelEnabled: Boolean = true,
    /** false ⇒ 不渲染确认按钮；默认显示 */
    confirmEnabled: Boolean = true,
    /** true ⇒ 确认按钮仍渲染但置灰不可点（用于「未选择时显示禁用态」） */
    confirmDisabled: Boolean = false,
    /** 点击取消后是否由标题行自己关掉弹窗；false 时只回调 [onCancel] */
    dismissOnCancel: Boolean = true,
    /** 点击确认后是否由标题行自己关掉弹窗；false 时只回调 [onConfirm] */
    dismissOnConfirm: Boolean = true,
    onCancel: () -> Unit = {},
    onConfirm: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) = OverlayRequest(
    onDismissRequest = onDismissRequest,
    modifier = modifier,
    title = title,
    containerColor = containerColor,
    isScrollable = isScrollable,
    headerContent = headerContent,
    variant = if (slideFromEnd) SheetVariant.END else SheetVariant.BOTTOM,
    opaque = opaque,
    cancelText = cancelText,
    confirmText = confirmText,
    cancelEnabled = cancelEnabled,
    confirmEnabled = confirmEnabled,
    confirmDisabled = confirmDisabled,
    dismissOnCancel = dismissOnCancel,
    dismissOnConfirm = dismissOnConfirm,
    onCancel = onCancel,
    onConfirm = onConfirm,
    content = content,
)

@Composable
internal fun OverlayRequest(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    containerColor: Color? = null,
    isScrollable: Boolean = true,
    headerContent: (@Composable () -> Unit)? = null,
    variant: SheetVariant = SheetVariant.BOTTOM,
    dismissible: Boolean = true,
    opaque: Boolean = false,
    cancelText: String = stringResource(R.string.common_cancel),
    confirmText: String = stringResource(R.string.common_confirm),
    cancelEnabled: Boolean = true,
    confirmEnabled: Boolean = true,
    confirmDisabled: Boolean = false,
    dismissOnCancel: Boolean = true,
    dismissOnConfirm: Boolean = true,
    onCancel: () -> Unit = {},
    onConfirm: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalSheetHost.current
    if (host == null) {
        SheetOverlay(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            title = title,
            containerColor = containerColor,
            isScrollable = isScrollable,
            headerContent = headerContent,
            variant = variant,
            dismissible = dismissible,
            opaque = opaque,
            cancelText = cancelText,
            confirmText = confirmText,
            cancelEnabled = cancelEnabled,
            confirmEnabled = confirmEnabled,
            confirmDisabled = confirmDisabled,
            dismissOnCancel = dismissOnCancel,
            dismissOnConfirm = dismissOnConfirm,
            onCancel = onCancel,
            onConfirm = onConfirm,
            content = content,
        )
    } else {
        val id = remember { Any() }
        SideEffect {
            host.submit(
                SheetRequest(
                    id = id,
                    onDismissRequest = onDismissRequest,
                    modifier = modifier,
                    title = title,
                    containerColor = containerColor,
                    isScrollable = isScrollable,
                    headerContent = headerContent,
                    variant = variant,
                    dismissible = dismissible,
                    opaque = opaque,
                    cancelText = cancelText,
                    confirmText = confirmText,
                    cancelEnabled = cancelEnabled,
                    confirmEnabled = confirmEnabled,
                    confirmDisabled = confirmDisabled,
                    dismissOnCancel = dismissOnCancel,
                    dismissOnConfirm = dismissOnConfirm,
                    onCancel = onCancel,
                    onConfirm = onConfirm,
                    content = content,
                ),
            )
        }
        DisposableEffect(id) {
            onDispose { host.clear(id) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AVBoxOptionSheet(
    onDismissRequest: () -> Unit,
    title: String?,
    options: List<String>,
    selected: String?,
    modifier: Modifier = Modifier,
    onSelect: (String) -> Unit,
) {
    AVBoxBottomSheet(
        onDismissRequest = onDismissRequest,
        title = title,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier,
        // 纯选项列表：选中即关闭，不需要标题行按钮。
        cancelEnabled = false,
        confirmEnabled = false,
    ) {
        val dismissAnimated = LocalSheetDismiss.current
        var accepted by remember { mutableStateOf(false) }
        SettingsGroup(
            title = null,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            options.forEachIndexed { index, option ->
                SettingsCard(
                    position = optionCardPosition(index, options.size),
                    color = MaterialTheme.colorScheme.surfaceBright,
                ) {
                    SettingsOptionRow(
                        title = option,
                        selected = option == selected,
                        onClick = {
                            if (!accepted) {
                                accepted = true
                                onSelect(option)
                                dismissAnimated()
                            }
                        },
                    )
                }
            }
        }
    }
}

private fun optionCardPosition(index: Int, size: Int): SettingsCardPosition = when {
    size <= 1 -> SettingsCardPosition.SINGLE
    index == 0 -> SettingsCardPosition.FIRST
    index == size - 1 -> SettingsCardPosition.LAST
    else -> SettingsCardPosition.MIDDLE
}

private val SheetMaxWidth = 640.dp

private const val SheetMaxHeightFraction = 0.9f

/**
 * 底部上弹面板的最小高度（占可用高度比例）。
 *
 * 面板高度原本完全由内容撑开，只有上限没有下限：筛选只有一组标签、或提示类面板
 * 内容很少时，面板会贴成窄条停在屏幕最底部，按钮离手指很远、也不像一个"面板"。
 * 这里给一个下限把它拉到可用高度的一半，内容多的面板仍按内容增长（上限 90%）。
 * 只作用于底部上弹（[SheetVariant.BOTTOM]）：居中对话框与右侧滑入的尺寸语义不同。
 */
private const val SheetMinHeightFraction = 0.5f

// 侧滑面板宽度占屏宽的比例（原 0.34，按要求先后两次各加宽 10%）
private const val SHEET_END_WIDTH_FRACTION = 0.4114f

/**
 * 滑动面板离屏缓存层给自绘阴影留的外扩：磨砂面默认 `Shadow.Default`（半径 24dp）向四周扩出
 * 2×24dp 再加向下偏移，取 52dp 保证缓存期间阴影不被离屏层边界裁掉。
 */
private val SheetSlideLayerOutsets = LayerOutsets(52.dp, 52.dp, 52.dp, 52.dp)
private val NoLayerOutsets = LayerOutsets()

/**
 * 面板默认底色（未显式传 `containerColor` 时使用）。
 *
 * 不用 M3 的 `BottomSheetDefaults.ContainerColor`（= `surfaceContainerLow`）：
 * 那个色阶是给浅色 M3 体系调的，套到本项目偏亮的主题上偏白，
 * 面板内的**白色按钮**（`surfaceBright` / 白字）压上去对比度不足、按钮"陷进"面板里。
 *
 * 这里在 `surfaceContainerLow` 基础上把明度压一档（浅色）/ 提一档（深色）：
 * - 浅色：压暗一点点，白按钮浮起来；压太多会显脏，0.02 是实测的平衡点；
 * - 深色：略提亮，避免和纯黑背景糊成一片。
 *
 * ⚠️ 只用普通 Color 运算，不依赖 `isSystemInDarkTheme()` —— 主题可能被用户
 * 强制成浅/深，用系统判断会和实际配色不一致。
 */
private fun sheetContainerColor(scheme: ColorScheme): Color {
    val base = scheme.surfaceContainerLow
    val delta = if (base.luminance() < 0.5f) 0.06f else -0.02f
    return lerp(base, if (delta > 0f) Color.White else Color.Black, kotlin.math.abs(delta))
}


private const val DIALOG_SCRIM_ALPHA = 0.6f
private val DialogMinWidth = 280.dp
private val DialogMaxWidth = 560.dp
private val DIALOG_HORIZONTAL_MARGIN = 24.dp

private const val SHEET_DRAG_DISMISS_FRACTION = 0.25f
private const val SHEET_DRAG_DISMISS_VELOCITY = 1400f

internal enum class SheetVariant { BOTTOM, CENTER, END }

internal class SheetRequest(
    val id: Any,
    val onDismissRequest: () -> Unit,
    val modifier: Modifier,
    val title: String?,
    val containerColor: Color?,
    val isScrollable: Boolean,
    val headerContent: (@Composable () -> Unit)?,
    val variant: SheetVariant,
    val dismissible: Boolean,
    val opaque: Boolean,
    val cancelText: String,
    val confirmText: String,
    val cancelEnabled: Boolean,
    val confirmEnabled: Boolean,
    val confirmDisabled: Boolean,
    val dismissOnCancel: Boolean,
    val dismissOnConfirm: Boolean,
    val onCancel: () -> Unit,
    val onConfirm: () -> Unit,
    val content: @Composable ColumnScope.() -> Unit,
)

@Stable
class SheetHostState {
    internal var request by mutableStateOf<SheetRequest?>(null)
        private set

    internal fun submit(newRequest: SheetRequest) {
        request = newRequest
    }

    internal fun clear(id: Any) {
        if (request?.id === id) request = null
    }
}

val LocalSheetHost = staticCompositionLocalOf<SheetHostState?> { null }

val LocalSheetDismiss = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * 收起动画播完后执行一个附加动作。
 *
 * 弹窗关闭由这里负责（会回调 `onDismissRequest`），附加动作只做业务收尾 ——
 * 调用方不需要、也不该再手动关弹窗。
 */
val LocalSheetDismissThen = staticCompositionLocalOf<(action: () -> Unit) -> Unit> { { it() } }

/**
 * 弹窗玻璃底的采样层。
 *
 * 由 [SheetHostScaffold] / `MainScreen` 提供：**只录制页面内容层**，
 * 弹窗自身在采样范围之外（否则会自采样递归闪退，见 `DetailScreen` 的同类注释）。
 */
internal val LocalDialogBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/**
 * 录制 [LocalDialogBackdrop] 的宿主 View。
 *
 * Popup（DropdownMenu）是独立窗口，`LayerBackdrop` 自己的坐标换算只在同一窗口内成立，
 * 跨窗口会采到宿主页面左上角。Popup 里的玻璃需要用宿主 View 与 Popup View 的
 * 屏幕坐标差做偏移，这里把宿主 View 传下来。
 */
internal val LocalDialogBackdropHostView = staticCompositionLocalOf<View?> { null }

/**
 * 弹层内容层（遮罩 + 面板）的采样层。
 *
 * 弹层内部打开的下拉菜单（如订阅源弹窗搜索框右侧的站点切换菜单）需要模糊到
 * **弹层本身**（白底列表项）而不是弹层背后的页面；[LocalDialogBackdrop] 只录页面、
 * 且弹层打开期间被冻结，直接拿它会让菜单模糊底取到被遮住的旧页面。
 * 这里在弹层根节点再录一层（遮罩 + 面板），弹窗菜单把它叠在页面层之上采样。
 *
 * 菜单是独立 Popup 窗口，不在这个采样节点里，不会自采样。
 */
internal val LocalSheetBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

@Composable
fun SheetHost(state: SheetHostState) {
    state.request?.let { req ->
        key(req.id) {
            SheetOverlay(
                onDismissRequest = req.onDismissRequest,
                modifier = req.modifier,
                title = req.title,
                containerColor = req.containerColor,
                isScrollable = req.isScrollable,
                headerContent = req.headerContent,
                variant = req.variant,
                dismissible = req.dismissible,
                opaque = req.opaque,
                cancelText = req.cancelText,
                confirmText = req.confirmText,
                cancelEnabled = req.cancelEnabled,
                confirmEnabled = req.confirmEnabled,
                confirmDisabled = req.confirmDisabled,
                dismissOnCancel = req.dismissOnCancel,
                dismissOnConfirm = req.dismissOnConfirm,
                onCancel = req.onCancel,
                onConfirm = req.onConfirm,
                content = req.content,
            )
        }
    }
}

@Composable
fun SheetHostScaffold(content: @Composable () -> Unit) {
    val host = remember { SheetHostState() }
    // 弹窗玻璃的采样层：只录 content()（页面内容），SheetHost 在录制层之外。
    // 录成离屏纹理（Offscreen）：弹窗磨砂每帧只做纹理拷贝，不逐帧重放整页。
    val dialogBackdrop = rememberLayerBackdrop(
        graphicsLayer = rememberGraphicsLayer().also {
            it.compositingStrategy = LayerCompositingStrategy.Offscreen
        },
        onDraw = { drawContent() },
    )
    val hostView = LocalView.current
    CompositionLocalProvider(
        LocalSheetHost provides host,
        LocalDialogBackdrop provides dialogBackdrop,
        LocalDialogBackdropHostView provides hostView,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(
                        dialogBackdrop,
                        // 弹窗打开期间不再重录页面采样层。
                        pauseRecording = { host.request != null },
                    ),
            ) {
                content()
            }
            SheetHost(host)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetOverlay(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    containerColor: Color? = null,
    isScrollable: Boolean = true,
    headerContent: (@Composable () -> Unit)? = null,
    variant: SheetVariant = SheetVariant.BOTTOM,
    dismissible: Boolean = true,
    opaque: Boolean = false,
    cancelText: String = stringResource(R.string.common_cancel),
    confirmText: String = stringResource(R.string.common_confirm),
    cancelEnabled: Boolean = true,
    confirmEnabled: Boolean = true,
    confirmDisabled: Boolean = false,
    dismissOnCancel: Boolean = true,
    dismissOnConfirm: Boolean = true,
    onCancel: () -> Unit = {},
    onConfirm: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val centered = variant == SheetVariant.CENTER
    // collapse：1 = 隐藏（贴边缩回 / 滑出屏外）、0 = 展示（底部 / 侧边滑动的位移进度的唯一来源）。
    val collapse = remember { Animatable(1f) }
    // 居中对话框：与下拉菜单同一套「缩放弹簧 + 透明度 tween」，进出场互为反向曲线。
    val presenceScale = remember { Animatable(Motion.PANEL_ENTER_SCALE) }
    val presenceAlpha = remember { Animatable(0f) }
    var entered by remember { mutableStateOf(false) }
    var dismissing by remember { mutableStateOf(false) }
    var plainDismissPending by remember { mutableStateOf(false) }

    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    LaunchedEffect(Unit) {
        if (centered) {
            coroutineScope {
                launch { presenceScale.animateTo(1f, Motion.panelScaleSpring) }
                launch { presenceAlpha.animateTo(1f, Motion.panelAlphaTween) }
            }
        } else {
            // 底部上滑 / 侧边滑入：仍是位移滑入，只把曲线换成舒缓的临界阻尼弹簧（无回弹）。
            collapse.animateTo(0f, Motion.panelSlideSpring)
        }
        entered = true
    }

    fun dismissWithAnimation(
        after: (() -> Unit)? = null,
        initialVelocity: Float = 0f,
    ) {
        if (dismissing) return
        if (!dismissible && after == null) {
            onDismissRequest()
            return
        }
        dismissing = true
        plainDismissPending = after == null
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        scope.launch {
            if (centered) {
                // 入场同一套参数反向播放：弹簧缩回 + 同曲线淡出。
                coroutineScope {
                    launch { presenceScale.animateTo(Motion.PANEL_ENTER_SCALE, Motion.panelScaleSpring) }
                    launch { presenceAlpha.animateTo(0f, Motion.panelAlphaTween) }
                }
            } else {
                // 同一物理弹簧天然可逆：出场就是入场的反向曲线（临界阻尼，无回弹）。
                // 拖拽松手时把手指速度交给弹簧，甩出去不会「先停一下再滑走」。
                collapse.animateTo(1f, Motion.panelSlideSpring, initialVelocity = initialVelocity)
            }
            // 收尾一律由弹窗自己通知关闭：`after` 只是额外动作，不负责关弹窗。
            // 否则调用方没在回调里翻状态时，遮罩会留在屏幕上吃掉所有触摸（页面「卡死」）。
            plainDismissPending = false
            onDismissRequest()
            after?.invoke()
        }
    }

    DisposableEffect(Unit) {
        onDispose { if (plainDismissPending) onDismissRequest() }
    }

    BackHandler(enabled = entered) { dismissWithAnimation() }

    val scrimColor = if (centered) {
        BottomSheetDefaults.ScrimColor.copy(alpha = DIALOG_SCRIM_ALPHA)
    } else {
        BottomSheetDefaults.ScrimColor
    }

    // 弹层内容层采样：录「遮罩 + 面板」整屏（弹层静止时只录一次，开销可控）。
    // 供弹层内部打开的 Popup 菜单做叠加采样，见 [LocalSheetBackdrop]。
    val sheetBackdrop = rememberLayerBackdrop(
        graphicsLayer = rememberGraphicsLayer().also {
            it.compositingStrategy = LayerCompositingStrategy.Offscreen
        },
        onDraw = { drawContent() },
    )
    CompositionLocalProvider(LocalSheetBackdrop provides sheetBackdrop) {
        SheetSurface(
            collapse = collapse,
            presenceScale = presenceScale,
            presenceAlpha = presenceAlpha,
            scrimColor = scrimColor,
            entered = entered,
            variant = variant,
            scope = scope,
            dismiss = { dismissWithAnimation() },
            dismissWithVelocity = { velocity -> dismissWithAnimation(initialVelocity = velocity) },
            dismissThen = { action -> dismissWithAnimation(action) },
            recordBackdrop = sheetBackdrop,
            modifier = modifier,
            title = title,
            containerColor = containerColor,
            isScrollable = isScrollable,
            opaque = opaque,
            headerContent = headerContent,
            cancelText = cancelText,
            confirmText = confirmText,
            cancelEnabled = cancelEnabled,
            confirmEnabled = confirmEnabled,
            confirmDisabled = confirmDisabled,
            dismissOnCancel = dismissOnCancel,
            dismissOnConfirm = dismissOnConfirm,
            onCancel = onCancel,
            onConfirm = onConfirm,
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetSurface(
    collapse: Animatable<Float, AnimationVector1D>,
    presenceScale: Animatable<Float, AnimationVector1D>,
    presenceAlpha: Animatable<Float, AnimationVector1D>,
    scrimColor: Color,
    entered: Boolean,
    variant: SheetVariant,
    scope: CoroutineScope,
    dismiss: () -> Unit,
    dismissWithVelocity: (Float) -> Unit,
    dismissThen: (action: () -> Unit) -> Unit,
    recordBackdrop: LayerBackdrop,
    modifier: Modifier = Modifier,
    title: String? = null,
    containerColor: Color? = null,
    isScrollable: Boolean = true,
    opaque: Boolean = false,
    headerContent: (@Composable () -> Unit)? = null,
    cancelText: String = stringResource(R.string.common_cancel),
    confirmText: String = stringResource(R.string.common_confirm),
    cancelEnabled: Boolean = true,
    confirmEnabled: Boolean = true,
    confirmDisabled: Boolean = false,
    dismissOnCancel: Boolean = true,
    dismissOnConfirm: Boolean = true,
    onCancel: () -> Unit = {},
    onConfirm: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val centered = variant == SheetVariant.CENTER
    val fromEnd = variant == SheetVariant.END
    val dialogBackdrop = LocalDialogBackdrop.current
    var panelHeightPx by remember { mutableIntStateOf(0) }
    var panelWidthPx by remember { mutableIntStateOf(0) }
    val recordModifier = remember(recordBackdrop) { Modifier.layerBackdrop(recordBackdrop) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize().then(recordModifier)) {
        val panelMaxHeight = maxHeight * SheetMaxHeightFraction
        // 下限不超过上限：横屏 / 小窗等可用高度很小的情况下不会把面板顶到超出屏幕。
        val panelMinHeight = minOf(maxHeight * SheetMinHeightFraction, panelMaxHeight)
        val panelMaxWidth = minOf(SheetMaxWidth, maxWidth * SHEET_END_WIDTH_FRACTION)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // 遮罩是单色实底：用 ModulateAlpha 直接把 alpha 乘进绘制，
                    // 避免 Auto 下 alpha<1 每帧生成一整屏离屏缓冲。
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    // 居中对话框的遮罩跟面板走同一组淡入淡出；底部 / 侧边遮罩随滑动进度变化。
                    alpha = if (centered) {
                        presenceAlpha.value.coerceIn(0f, 1f)
                    } else {
                        (1f - collapse.value).coerceIn(0f, 1f)
                    }
                }
                .background(scrimColor)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.any { it.positionChanged() }) {
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
                .clickable(
                    enabled = entered,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { dismiss() },
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (centered) Modifier.imePadding() else Modifier),
            contentAlignment = when {
                centered -> Alignment.Center
                fromEnd -> Alignment.CenterEnd
                else -> Alignment.BottomCenter
            },
        ) {
            Surface(
                modifier = Modifier
                    .then(modifier)
                    .then(
                        when {
                            centered -> Modifier
                                .padding(horizontal = DIALOG_HORIZONTAL_MARGIN)
                                .widthIn(min = DialogMinWidth, max = DialogMaxWidth)
                                .fillMaxWidth()
                                .heightIn(max = panelMaxHeight)

                            fromEnd -> Modifier
                                .widthIn(max = panelMaxWidth)
                                .fillMaxWidth()
                                .fillMaxHeight()

                            else -> Modifier
                                .widthIn(max = SheetMaxWidth)
                                .fillMaxWidth()
                                // 内容少的底部面板也要有体量：给最小高度拉到可用高度的一半，
                                // 否则它会缩成贴底窄条，按钮离手很远也难按。
                                .heightIn(min = panelMinHeight, max = panelMaxHeight)
                        },
                    )
                    .graphicsLayer {
                        if (centered) {
                            // 居中对话框：与下拉菜单同一套「缩放弹簧 + 透明度 tween」，进出场互为反向曲线。
                            val scale = presenceScale.value
                            scaleX = scale
                            scaleY = scale
                            alpha = presenceAlpha.value.coerceIn(0f, 1f)
                        } else {
                            // 动画带着松手速度收尾时可能略微过冲，渲染值钳在 [0,1]：
                            // 面板不会越过静止位反向抬起，也不会超过完全隐藏的位置。
                            val slide = collapse.value.coerceIn(0f, 1f)
                            if (fromEnd) {
                                // 侧边保持从右侧横向滑入 / 滑出。
                                translationX = slide * size.width
                            } else {
                                // 底部保持从下往上滑入 / 滑出。
                                translationY = slide * size.height
                            }
                            // 滑动（含拖拽）期间把整块面板连同磨砂模糊与阴影缓存成一张离屏纹理再搬移：
                            // 否则每帧都要重算 40dp 高斯模糊并重放背景，首页背景复杂时会持续掉帧。
                            // 停稳后恢复 Auto，面板内滚动 / 输入不再为整块离屏拷贝买单。
                            if (slide != 0f) {
                                compositingStrategy = CompositingStrategy.Offscreen
                                outsets = SheetSlideLayerOutsets
                            } else {
                                compositingStrategy = CompositingStrategy.Auto
                                outsets = NoLayerOutsets
                            }
                        }
                    }
                    .then(
                        when {
                            // 播放页面板（opaque）：叠在视频上，采样层抓不到视频像素，
                            // 统一用不透明底色 —— 竖屏(下弹)、横屏(侧滑)表现一致。
                            opaque -> Modifier
                                .clip(
                                    when {
                                        centered -> ContinuousDialog
                                        fromEnd -> ContinuousSheetStart
                                        else -> ContinuousSheetTop
                                    },
                                )
                                .background(
                                    containerColor ?: sheetContainerColor(MaterialTheme.colorScheme),
                                )

                            // 弹窗与底部面板统一走磨砂：液态玻璃的折射/高光在
                            // 小面积弹窗上会让文字背景发亮、可读性变差（记录页删除弹窗实测）。
                            centered -> Modifier.frostedSurface(
                                backdrop = dialogBackdrop,
                                shape = ContinuousDialog,
                                fallbackColor = containerColor ?: sheetContainerColor(MaterialTheme.colorScheme),
                            )

                            !fromEnd -> Modifier.frostedSurface(
                                backdrop = dialogBackdrop,
                                shape = ContinuousSheetTop,
                                fallbackColor = containerColor ?: sheetContainerColor(MaterialTheme.colorScheme),
                            )

                            // 侧滑面板：播放页的（opaque=true）在上面已走实色分支；
                            // 这里剩下的只有非播放页侧滑面板（如详情页横屏投屏），同样接磨砂。
                            else -> Modifier.frostedSurface(
                                backdrop = dialogBackdrop,
                                shape = ContinuousSheetStart,
                                fallbackColor = containerColor ?: sheetContainerColor(MaterialTheme.colorScheme),
                            )
                        },
                    )
                    .onGloballyPositioned {
                        panelHeightPx = it.size.height
                        panelWidthPx = it.size.width
                    },
                shape = when {
                    centered -> ContinuousDialog
                    fromEnd -> ContinuousSheetStart
                    else -> ContinuousSheetTop
                },
                color = if (dialogBackdrop != null && !opaque) {
                    Color.Transparent
                } else {
                    containerColor ?: sheetContainerColor(MaterialTheme.colorScheme)
                },
            ) {
                CompositionLocalProvider(
                    LocalSheetDismiss provides { dismiss() },
                    LocalSheetDismissThen provides { action -> dismissThen(action) },
                    // 播放页的实色面板叠在视频上，采样层抓不到视频像素：面板内的玻璃按钮
                    // 只保留边框与阴影，不做模糊。
                    LocalDialogBlurEnabled provides (LocalDialogBlurEnabled.current && !opaque),
                ) {
                    Column(
                        modifier = if (centered || fromEnd) Modifier else Modifier.imePadding(),
                    ) {
                        if (!centered) {
                            Column(
                                modifier = Modifier.draggable(
                                    state = sheetDragState(
                                        collapse,
                                        entered,
                                        if (fromEnd) panelWidthPx else panelHeightPx,
                                    ),
                                    orientation = if (fromEnd) Orientation.Horizontal else Orientation.Vertical,
                                    onDragStopped = { velocity ->
                                        val span = (if (fromEnd) panelWidthPx else panelHeightPx).coerceAtLeast(1)
                                        val dismiss = collapse.value > SHEET_DRAG_DISMISS_FRACTION ||
                                                velocity > SHEET_DRAG_DISMISS_VELOCITY
                                        if (dismiss) {
                                            // 带着松手速度滑出：手指甩出去时面板不会先「停一下」再滑走。
                                            dismissWithVelocity(velocity / span)
                                        } else {
                                            // 未达关闭阈值：同一条临界阻尼弹簧接住当前速度滑回原位，
                                            // 拖到一半再反向拖也能立即打断并重新跟手（snapTo 会取消本动画）。
                                            scope.launch {
                                                collapse.animateTo(
                                                    targetValue = 0f,
                                                    animationSpec = Motion.panelSlideSpring,
                                                    initialVelocity = velocity / span,
                                                )
                                            }
                                        }
                                    },
                                ),
                            ) {
                                if (!fromEnd) {
                                    // 手绘把手（不用 BottomSheetDefaults.DragHandle）：默认实现自带
                                    // 22dp 竖直留白，会把标题行顶得很低；这里留白完全由下面两个常量控制。
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(
                                                top = SheetHandleTopPadding,
                                                bottom = SheetHandleBottomPadding,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(width = SheetHandleWidth, height = SheetHandleHeight)
                                                .clip(ContinuousCapsule)
                                                .background(
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                        .copy(alpha = SheetHandleAlpha),
                                                ),
                                        )
                                    }
                                }
                                if (title != null || cancelEnabled || confirmEnabled || confirmDisabled) {
                                    SheetTitleRow(
                                        title = title,
                                        cancelText = cancelText,
                                        confirmText = confirmText,
                                        cancelEnabled = cancelEnabled,
                                        confirmEnabled = confirmEnabled,
                                        confirmDisabled = confirmDisabled,
                                        fromEnd = fromEnd,
                                        onCancel = {
                                            if (dismissOnCancel) dismissThen { onCancel() } else onCancel()
                                        },
                                        onConfirm = {
                                            if (dismissOnConfirm) dismissThen { onConfirm() } else onConfirm()
                                        },
                                    )
                                }
                                headerContent?.invoke()
                            }
                        }
                        if (isScrollable) {
                            Column(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState()),
                                content = content,
                            )
                        } else {
                            Column(modifier = Modifier.weight(1f, fill = false), content = content)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetTitleRow(
    title: String?,
    cancelText: String,
    confirmText: String,
    cancelEnabled: Boolean,
    confirmEnabled: Boolean,
    confirmDisabled: Boolean,
    fromEnd: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val hasSideButtons = cancelEnabled || confirmEnabled || confirmDisabled
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // 下弹面板的上间距由把手的下留白给出，这里只处理侧滑（无把手）的情况。
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = if (fromEnd) SheetTitleRowTopEnd else SheetTitleRowTopBottom,
                bottom = SheetTitleRowBottom,
            ),
    ) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                // 标题铺满整行居中，两侧按钮浮在两端：只显示一个按钮时标题也不会被挤偏；
                // 两侧都没有按钮时不再预留按钮宽度，标题直接撑满整行。
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .then(
                        if (hasSideButtons) Modifier.padding(horizontal = SheetTitleSideInset) else Modifier,
                    ),
            )
        }
        if (cancelEnabled) {
            Box(modifier = Modifier.align(Alignment.CenterStart)) {
                SheetHeaderButton(text = cancelText, onClick = onCancel)
            }
        }
        if (confirmEnabled || confirmDisabled) {
            Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                SheetHeaderButton(
                    text = confirmText,
                    onClick = onConfirm,
                    emphasized = true,
                    disabled = confirmDisabled,
                )
            }
        }
    }
}

/** 标题两端要给按钮让出的宽度（要容得下「下载 12 集」这类较长的确认文案）。 */
private val SheetTitleSideInset = 96.dp

/**
 * 标题行按钮：与首页右上角按钮同一套液态玻璃（[AVBoxDialogButton]）。
 */
@Composable
private fun SheetHeaderButton(
    text: String,
    onClick: () -> Unit,
    emphasized: Boolean = false,
    disabled: Boolean = false,
) {
    AVBoxDialogButton(
        text = text,
        onClick = onClick,
        emphasized = emphasized,
        enabled = !disabled,
        height = 38.dp,
    )
}

/** 侧滑面板没有拖拽把手，标题行自己留出与圆角匹配的上间距。 */
private val SheetTitleRowTopEnd = 20.dp

/** 下弹面板的上间距由把手的下留白定义，标题行自己不再留。 */
private val SheetTitleRowTopBottom = 0.dp

/** 标题行与下方内容之间的间距（两种形态共用）。 */
private val SheetTitleRowBottom = 20.dp

/** 拖拽把手：比 Material 默认更宽、更浅，竖直留白也由自己控制（默认实现自带 22dp）。 */
private val SheetHandleWidth = 48.dp
private val SheetHandleHeight = 4.dp
private val SheetHandleTopPadding = 12.dp
private val SheetHandleBottomPadding = 20.dp
private const val SheetHandleAlpha = 0.35f

@Composable
private fun sheetDragState(
    collapse: Animatable<Float, AnimationVector1D>,
    entered: Boolean,
    panelSpanPx: Int,
): DraggableState {
    val scope = rememberCoroutineScope()
    return rememberDraggableState { delta ->
        if (entered && panelSpanPx > 0) {
            scope.launch {
                collapse.snapTo(
                    (collapse.value + delta / panelSpanPx).coerceIn(0f, 1f),
                )
            }
        }
    }
}
