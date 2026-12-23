package com.zpro.avbox.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorPosition
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.zpro.avbox.R
import com.zpro.avbox.ui.theme.ContinuousMenuContainer
import com.zpro.avbox.ui.theme.ContinuousMenuItem
private val OptionMenuMinWidth = 156.dp

/** 与 Material3 菜单面板原有的上下内边距一致。 */
private val MenuVerticalPadding = 8.dp

/**
 * 面板类弹层（下拉菜单 / 底部弹窗 / 侧边弹窗）共用的进出场动效参数：
 * 缩放用偏稳的弹簧、透明度用平滑淡入淡出；弹簧与 tween 都天然可逆，
 * 出场直接复用同一条曲线反向播放。
 */
internal const val PanelEnterScale = 0.9f

internal val PanelScaleSpringSpec: SpringSpec<Float> =
    spring(
        dampingRatio = 0.82f,
        stiffness = Spring.StiffnessMediumLow,
        // 收紧收尾阈值：默认 0.01f 对 0..1 的进度来说等于在离终点还差 1% 时直接跳到目标值，
        // 位移类动画（弹窗整屏滑动）会看到最后一帧「跳变」一下；调小后收尾肉眼不可察。
        visibilityThreshold = 0.0005f,
    )

/**
 * 位移动画（底部 / 侧边弹窗滑入滑出）专用：临界阻尼、无过冲。
 * 同一弹簧用在整屏位移上时 1% 左右的过冲会放大成约 8~10dp 的回弹；
 * 临界阻尼既保留舒缓和收尾，又不会回弹。
 */
internal val PanelSlideSpringSpec: SpringSpec<Float> =
    spring(
        dampingRatio = 1f,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = 0.0003f,
    )

internal val PanelAlphaTweenSpec: TweenSpec<Float> =
    tween(durationMillis = 210, easing = FastOutSlowInEasing)

private val IconActionIconSize = 20.dp

/** 图标按钮的点击区（含涟漪）直径；图标本身保持 20dp，只调整可点范围。 */
internal val IconActionTouchSize = 32.dp

/** 无底色的图标按钮：只有图标与圆形涟漪点击态，供搜索栏尾随按钮与标题行操作共用。 */
@Composable
fun AVBoxIconAction(
    painter: Painter,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Box(
        modifier = modifier
            .size(IconActionTouchSize)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painter,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(IconActionIconSize),
        )
    }
}

/**
 * 无底色按钮没有视觉实体，所以文案列的右边界应以图标边缘而不是点击区边缘为准。
 * 标题行把点击区向右偏移这个量，图标右缘就与列的右内边距重合。
 */
internal val IconActionIconEdgeOffset: Dp
    get() = (IconActionTouchSize - IconActionIconSize) / 2

/**
 * 下拉菜单弹层（搜索页结果展示方式菜单与本文件的 [AVBoxOptionMenu] 共用）。
 *
 * 定位沿用 Material3 的 [DropdownMenuPopupPositionProvider]（见 [MenuDefaults]）；Popup 窗口与
 * 进出场动画由本函数自管：从锚点侧（`transformOrigin`）轻弹簧撑开 + 柔和淡入，退场沿用同一条
 * 曲线反向播放（弹簧 / tween 均可逆），比 `DropdownMenuPopup` 自带的快节奏过渡更舒缓。卡片本身是 [dropdownMenuSurface]（磨砂底 +
 * 自绘阴影），外圈留 [PopupMenuShadowInset] 透明边给阴影。
 * ⚠️ 不要改回 `DropdownMenu(shadowElevation = …)`：它的动画层会把面板边界外的 elevation
 * 阴影裁掉，导致阴影只在动画结束那一刻突然出现（详见 [dropdownMenuSurface] 注释）。
 */
@Composable
internal fun AVBoxMenuPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 磨砂采样：Popup 是独立窗口，必须按屏幕坐标差校正 backdrop 采样位置（否则采到页面左上角）。
    // 没有 backdrop 的宿主会由 dropdownMenuSurface 自动回落到实色。
    val popupBackdrop = rememberPopupBackdrop(LocalDialogBackdrop.current)
    val density = LocalDensity.current
    val insetPx = with(density) { PopupMenuShadowInset.roundToPx() }
    val basePositionProvider = MenuDefaults.rememberDropdownMenuPopupPositionProvider(
        dropdownMenuAnchorPosition = MenuAnchorPosition.Below,
    )
    // 阴影留边会撑大 Popup 内容，定位要按卡片实际边缘补回来，否则菜单会相对锚点偏移。
    val positionProvider = remember(basePositionProvider, insetPx) {
        InsetMenuPositionProvider(basePositionProvider, insetPx)
    }
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val transitionState = remember { MutableTransitionState(false) }
    // Popup 是独立窗口：它的首次组合/布局通常比父页面晚 1 帧以上（debug 包或卡顿时更明显）。
    // 动画必须等 Popup 内容真正完成首次布局后再开始，否则它会悄悄播掉开头几帧、
    // 等窗口可见时已经是「半透明半尺寸」状态，看起来就是凭空跳出来一下。
    var popupLaidOut by remember { mutableStateOf(false) }
    val showPopup = expanded || transitionState.currentState || transitionState.targetState
    LaunchedEffect(showPopup) {
        // 弹窗真正离树后才允许下次重新等待首帧布局（退场中再次打开时沿用已就绪状态，平滑反向）。
        if (!showPopup) popupLaidOut = false
    }
    if (showPopup) {
        transitionState.targetState = expanded && popupLaidOut
        val transition = rememberTransition(transitionState, label = "MenuPopup")
        val menuScale = transition.animateFloat(
            transitionSpec = { PanelScaleSpringSpec },
            label = "menuScale",
        ) { visible -> if (visible) 1f else PanelEnterScale }
        val menuAlpha = transition.animateFloat(
            transitionSpec = { PanelAlphaTweenSpec },
            label = "menuAlpha",
        ) { visible -> if (visible) 1f else 0f }
        Popup(
            popupPositionProvider = positionProvider,
            onDismissRequest = onDismissRequest,
            properties = PopupProperties(focusable = true),
        ) {
            popupBackdrop?.popupView = LocalView.current
            Column(
                modifier = modifier
                    .graphicsLayer {
                        // 在图层块里读动画状态：只更新图层属性，不触发每帧重组。
                        val scale = menuScale.value
                        scaleX = scale
                        scaleY = scale
                        alpha = menuAlpha.value
                        transformOrigin = positionProvider.transformOrigin
                    }
                    .onGloballyPositioned { popupLaidOut = true }
                    // Popup 窗口把整圈透明阴影边也算在内容里：落在阴影边上的点击也要能关闭菜单，
                    // 否则卡片周围会出现一圈「点了没反应」的死区。卡片内的点击交给子项 / 滚动处理。
                    .pointerInput(insetPx) {
                        detectTapGestures { position ->
                            val left = insetPx.toFloat()
                            val top = insetPx.toFloat()
                            val right = size.width - insetPx
                            val bottom = size.height - insetPx
                            if (position.x < left || position.x > right ||
                                position.y < top || position.y > bottom
                            ) {
                                currentDismiss()
                            }
                        }
                    }
                    .padding(PopupMenuShadowInset)
                    .dropdownMenuSurface(
                        backdrop = popupBackdrop,
                        shape = ContinuousMenuContainer,
                        fallbackColor = MaterialTheme.colorScheme.surfaceContainer,
                    )
                    .padding(vertical = MenuVerticalPadding)
                    // 必须像原 Material3 菜单那样按内容固有宽度定宽：否则菜单项里的
                    // `fillMaxWidth()` 会一路撑到 Popup 窗口上限，卡片变宽、对齐与定位也跟着变。
                    .width(IntrinsicSize.Max)
                    .verticalScroll(rememberScrollState()),
                content = content,
            )
        }
    }
}

/**
 * 透明阴影边的定位修正：Popup 内容（含阴影边）按 Material3 候选规则对齐后，再按实际对齐的
 * 那一条边把卡片挪回「没有阴影边时」的位置，贴边 / 左右对齐关系保持原样。
 */
private class InsetMenuPositionProvider(
    private val delegate: DropdownMenuPopupPositionProvider,
    private val insetPx: Int,
) : DropdownMenuPopupPositionProvider {
    override val transformOrigin: TransformOrigin
        get() = delegate.transformOrigin

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val position = delegate.calculatePosition(
            anchorBounds,
            windowSize,
            layoutDirection,
            popupContentSize,
        )
        val dx = when {
            position.x == anchorBounds.left -> -insetPx
            position.x + popupContentSize.width == anchorBounds.right -> insetPx
            else -> 0
        }
        val dy = when {
            position.y == anchorBounds.bottom -> -insetPx
            position.y + popupContentSize.height == anchorBounds.top -> insetPx
            else -> 0
        }
        return IntOffset(position.x + dx, position.y + dy)
    }
}

@Composable
fun AVBoxOptionMenu(
    expanded: Boolean,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AVBoxMenuPopup(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = OptionMenuMinWidth)
                .padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEachIndexed { index, option ->
                OptionMenuCard(
                    label = option,
                    selected = index == selectedIndex,
                    onClick = { onSelect(index) },
                )
            }
        }
    }
}

@Composable
fun AVBoxOptionMenuAction(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        AVBoxIconAction(
            painter = painterResource(R.drawable.ic_more_vert),
            contentDescription = contentDescription,
            onClick = { expanded = true },
        )
        AVBoxOptionMenu(
            expanded = expanded,
            options = options,
            selectedIndex = selectedIndex,
            onSelect = { index ->
                expanded = false
                onSelect(index)
            },
            onDismissRequest = { expanded = false },
        )
    }
}

@Composable
private fun OptionMenuCard(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = ContinuousMenuItem,
        color = MaterialTheme.colorScheme.surfaceBright,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Spacer(Modifier.width(10.dp))
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun SettingsOptionMenuRow(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    valueText: String? = null,
    iconRes: Int? = null,
    leadingIconRes: Int? = null,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        SettingsRow(
            title = title,
            subtitle = subtitle,
            valueText = valueText,
            enabled = enabled,
            iconRes = iconRes,
            leadingIconRes = leadingIconRes,
            onClick = if (enabled) ({ expanded = true }) else null,
        )
        Box(modifier = Modifier.align(Alignment.BottomEnd)) {
            AVBoxOptionMenu(
                expanded = expanded,
                options = options,
                selectedIndex = selectedIndex,
                onSelect = { index ->
                    expanded = false
                    onSelect(index)
                },
                onDismissRequest = { expanded = false },
            )
        }
    }
}
