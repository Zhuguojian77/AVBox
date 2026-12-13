package com.zpro.avbox.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.annotation.DimenRes
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import android.content.res.Configuration
import androidx.compose.ui.unit.dp
import com.zpro.avbox.ui.components.SearchField
import com.zpro.avbox.ui.components.SettingsCard
import com.zpro.avbox.ui.components.SettingsCardPosition
import com.zpro.avbox.R
import com.zpro.avbox.ui.components.AVBoxBottomSheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


private const val PANEL_ENTER_DURATION_MS = 220
private const val PANEL_ENTER_SCALE = 0.90f
private const val PANEL_SCRIM_ALPHA = 0.6f

internal val LocalPlayerSheetDismiss = staticCompositionLocalOf<() -> Unit> { {} }

internal val LocalPlayerSheetDismissThen = staticCompositionLocalOf<(action: () -> Unit) -> Unit> { { it() } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerDialog(
    onDismiss: () -> Unit,
    title: String,
    opaque: Boolean = true,
    /** 面板右侧的附加动作（重置 / 刷新等）；null 表示没有 */
    actionText: String? = null,
    onAction: () -> Unit = {},
    /** 是否显示标题行左侧的取消按钮（有独立「取消」语义的面板才开） */
    cancelEnabled: Boolean = false,
    content: @Composable () -> Unit,
) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(PANEL_ENTER_DURATION_MS))
    }

    DisposableEffect(Unit) {
        onDispose { if (closing && !dismissed) onDismiss() }
    }

    val dismissAnimated: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                progress.animateTo(0f, tween(PANEL_ENTER_DURATION_MS))
                dismissed = true
                onDismiss()
            }
        }
    }
    val dismissThen: (() -> Unit) -> Unit = { action ->
        if (!closing) {
            closing = true
            scope.launch {
                progress.animateTo(0f, tween(PANEL_ENTER_DURATION_MS))
                action()
                dismissed = true
                onDismiss()
            }
        }
    }

    BackHandler { if (!closing) dismissAnimated() }

    // 统一走 AVBoxBottomSheet：横屏从右侧滑出、竖屏从底部弹出，与播放页选集面板一致。
    // 面板内容沿用纯色底（播放页视频抓不到采样层），遮罩压暗视频。
    AVBoxBottomSheet(
        onDismissRequest = dismissAnimated,
        title = title,
        isScrollable = false,
        slideFromEnd = isLandscape(),
        opaque = opaque,
        modifier = if (isLandscape()) Modifier else Modifier.wrapContentHeight(),
        cancelEnabled = cancelEnabled,
        confirmEnabled = actionText != null,
        confirmText = actionText ?: stringResource(R.string.common_confirm),
        // 面板里的附带动作用完不关面板（重置 / 刷新），关面板由遮罩、返回键负责。
        dismissOnConfirm = false,
        onConfirm = onAction,
    ) {
        CompositionLocalProvider(
            LocalPlayerSheetDismiss provides dismissAnimated,
            LocalPlayerSheetDismissThen provides dismissThen,
            content = content,
        )
    }
}

/** 当前是否横屏（横屏走右侧面板，竖屏走底部面板）。 */
@Composable
private fun isLandscape(): Boolean =
    LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

@Composable
internal fun SheetPanel(
    width: Dp = Dp.Unspecified,
    modifier: Modifier = Modifier,
    /**
     * 内容超出面板高度时是否可滚动。
     *
     * 设置类面板（弹幕 / 字幕 / 更多）行数会随开关增减，小屏或大字号下必然超出；
     * 不给滚动的话最后一行会被直接裁掉。**含 LazyColumn 的面板必须关掉**（嵌套滚动会冲突）。
     */
    scrollable: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    // **播放页弹层一律不加模糊**：视频是 SurfaceView（硬件合成层），
    // Compose 采样层取不到它的像素，磨砂只会退化成半透明盖板、还白耗一次模糊绘制。
    // 背景由外层 AVBoxBottomSheet 的面板负责（opaque 纯色）。
    // 不再自带圆角/阴影：外层 AVBoxBottomSheet 的面板已经提供了外形与背景，
    // 内容层再画一次会出现"面板里套一个圆角卡片"的双层边缘。
    Column(
        modifier = modifier
            .then(if (width == Dp.Unspecified) Modifier.fillMaxWidth() else Modifier.width(width))
            // 所有播放面板统一左右边距：面板内各弹窗不要再自己加横向 padding。
            .padding(horizontal = playerDim(R.dimen.vs_30))
            // ⚠️ 可滚动时必须同时给**高度上限**：外层 PlayerDialog 走 wrapContentHeight，
            // 传给这里的是无界高度，单独放 verticalScroll 会抛
            // "Vertically scrollable component was measured with an infinity maximum height"
            // 直接崩溃。加了 heightIn 就有了确定约束，滚动才成立。
            .then(
                if (scrollable) {
                    Modifier
                        .heightIn(max = playerDim(R.dimen.vs_640))
                        .verticalScroll(rememberScrollState())
                } else {
                    Modifier
                }
            ),
    ) {
        content()
    }
}

/** 面板内小按钮的统一高度：选项、±、搜索结果、线路等所有胶囊按钮一致。 */
internal val SheetButtonHeight: Dp
    @Composable get() = playerDim(R.dimen.vs_60)

/**
 * 卡片行右侧「小按钮」的统一规格 —— 选项胶囊、± 步进、时间标记全部走这一套。
 *
 * 之前各处各自定尺寸（36dp / vs_60 / vs_50 混用）、各自取底色（surfaceBright / 透明），
 * 同一列里高度与底色都不一样。现在集中在这里，改一处即可全局生效。
 *
 * 高度比行高（[SheetSettingsRowMinHeight]）低得多，留出明显的上下呼吸空间。
 */
internal val SheetSmallButtonHeight: Dp
    @Composable get() = playerDim(R.dimen.vs_50) - 4.dp

/** 值文本的最小宽度：保证「− 值 ＋」在数值位数变化时不左右跳动。 */
internal val SheetValueMinWidth: Dp
    @Composable get() = playerDim(R.dimen.vs_50)

/** 步进器「− 值 ＋」各元素之间的间距：拉开一点，避免值贴着按钮。 */
internal val SheetValueStepperGap: Dp
    @Composable get() = playerDim(R.dimen.vs_10)

/** 小按钮左右内边距：比之前窄，让小按钮更紧凑。 */
internal val SheetSmallButtonHPadding: Dp
    @Composable get() = playerDim(R.dimen.vs_12)

/** 小按钮圆角：比卡片行圆角小，视觉上更「紧」 */
internal val SheetSmallButtonShape: Shape = RoundedCornerShape(8.dp)

/**
 * 设置行的最小高度。
 *
 * 单行内容（标题 + 右侧一个胶囊）实际只有 50dp 左右，跟旁边带描述的行放一起会显得矮一截；
 * 统一拉到 76dp，视觉节奏一致、留白更松。本次改动涉及的所有卡片行都用它。
 */
internal val SheetSettingsRowMinHeight: Dp
    @Composable get() = playerDim(R.dimen.vs_70) + 12.dp

/**
 * 搜索结果 / 设备列表行的最小高度。
 *
 * ⚠️ 用**固定 dp** 而不是 `vs_*`：`vs_*` 是按屏幕长边等比缩放的量纲，
 * `vs_50` 在 1080p 屏上只有约 25dp，比一行文字还矮，`heightIn(min=...)` 等于没生效。
 *
 * 48dp = 单行文字（约 22dp）+ 上下留白，双行时由内容自然撑高。
 */
internal val SheetSearchRowHeight: Dp = 48.dp

/**
 * 纯选项行（音轨 / 视轨 / 线路 / EPG）的最小高度，同样用固定 dp。
 */
internal val SheetSelectRowHeight: Dp = 48.dp

/** 小按钮文字字号：比卡片行标题小两号（标题 ts_20 的 0.8 倍）。 */
internal val SheetSmallButtonTextSize: TextUnit
    @Composable get() = playerTextSize(R.dimen.ts_20) * 0.8f

/** 小按钮字重：比标题轻，避免一列按钮视觉过重。 */
internal val SheetSmallButtonFontWeight: FontWeight = FontWeight.Normal

/** 卡片行标题字号：与设置页行的节奏对齐，所有面板统一用它。 */
internal val SheetSettingsTitleSize: TextUnit
    @Composable get() = playerTextSize(R.dimen.ts_20)

/** 右侧小按钮的统一底色：浅灰（surfaceContainerHighest），深浅主题下都与卡片底拉开层次。 */
@Composable
internal fun SheetSmallButtonBg(): Color = MaterialTheme.colorScheme.surfaceContainerHighest

@Composable
internal fun SheetButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    /** 左右内边距：默认就是统一规格，个别需要更窄的（如选集行）才显式改 */
    contentPadding: Dp? = null,
    @DrawableRes iconRes: Int? = null,
    onPressChange: ((Boolean) -> Unit)? = null,
) {
    // 未选中 = 浅灰底；选中 = 主题色底，两者都保持同一形状与高度。
    val container = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        SheetSmallButtonBg()
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val rowModifier = modifier
        .background(container, SheetSmallButtonShape)
        .pointerInput(onClick, onPressChange) {
            detectTapGestures(
                onTap = { onClick() },
                onPress = press@{
                    val change = onPressChange ?: return@press
                    change(true)
                    tryAwaitRelease()
                    change(false)
                },
            )
        }
        .padding(horizontal = contentPadding ?: SheetSmallButtonHPadding)
        .height(SheetSmallButtonHeight)
    Box(modifier = rowModifier, contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (iconRes != null) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(playerDim(R.dimen.vs_24)),
                )
                Spacer(Modifier.width(playerDim(R.dimen.vs_8)))
            }
            Text(
                text = text,
                color = contentColor,
                fontSize = SheetSmallButtonTextSize,
                fontWeight = SheetSmallButtonFontWeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val ACTION_FLASH_MS = 100L

@Composable
internal fun SheetTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    padding: Dp? = null,
    @DimenRes fontSizeRes: Int = R.dimen.ts_20,
) {
    Box(
        modifier = modifier.pointerInput(onClick) {
            detectTapGestures(onTap = { onClick() })
        },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = MaterialTheme.colorScheme.primary,
            fontSize = playerTextSize(fontSizeRes),
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                horizontal = padding ?: playerDim(R.dimen.vs_10),
                vertical = playerDim(R.dimen.vs_10),
            ),
        )
    }
}

@Composable
internal fun SheetActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int? = null,
) {
    var flashing by remember { mutableStateOf(false) }
    LaunchedEffect(flashing) {
        if (flashing) {
            delay(ACTION_FLASH_MS)
            flashing = false
        }
    }
    SheetButton(
        text = text,
        iconRes = iconRes,
        selected = flashing,
        onClick = {
            flashing = true
            onClick()
        },
        modifier = modifier,
    )
}

/**
 * 卡片行右侧的「− 值 ＋」步进器：给 `SheetSettingsRow.trailing` 用。
 *
 * 按钮尺寸/底色/圆角全部走 [SheetSmallButtonHeight] 与 [SheetSmallButtonBg]，
 * 与其它右侧小按钮（选项胶囊、时间标记）完全一致。
 */
@Composable
internal fun SheetValueStepper(
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        SheetStepperButton(text = "−", onClick = onMinus)
        if (valueText.isNotEmpty()) {
            Text(
                text = valueText,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = SheetSmallButtonTextSize,
                fontWeight = SheetSmallButtonFontWeight,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier
                    .widthIn(min = SheetValueMinWidth)
                    .padding(horizontal = SheetValueStepperGap),
            )
        }
        SheetStepperButton(text = "＋", onClick = onPlus)
    }
}

@Composable
private fun SheetStepperButton(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(SheetSmallButtonHeight)
            .widthIn(min = SheetSmallButtonHeight)
            .clip(SheetSmallButtonShape)
            .background(SheetSmallButtonBg())
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = SheetSmallButtonTextSize,
            fontWeight = SheetSmallButtonFontWeight,
        )
    }
}



/**
 * 可点击入口行右侧的箭头：与设置页 `SettingsRow` 的可点击行保持一致。
 *
 * 播放页多个面板（字幕入口、弹幕搜索入口）共用，所以放在这里而不是各自的文件里。
 */
@Composable
internal fun EntryChevron() {
    Icon(
        imageVector = Icons.Filled.ChevronRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SheetChipRow(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 用于 SheetSettingsRow.trailing：按内容宽度排布，不铺满整行。
    // 间距 / 内边距 / 高度都走统一的 SheetSmallButton* 规格。
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(playerDim(R.dimen.vs_8))) {
        options.forEachIndexed { idx, label ->
            SheetButton(
                text = label,
                selected = idx == selected,
                onClick = { onSelect(idx) },
                contentPadding = playerDim(R.dimen.vs_15),
            )
        }
    }
}

@Composable
internal fun SheetSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
) {
    // 与首页订阅源弹窗同一条搜索栏（SearchField），只把右侧换成本面板的搜索动作。
    SearchField(
        query = query,
        onQueryChange = onQueryChange,
        onSearch = onSearch,
        hint = hint,
        modifier = modifier.fillMaxWidth(),
        trailing = {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clickable(onClick = onSearch),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = stringResource(R.string.common_search),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SheetLoading(size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // 取色对齐「演员弹窗」的 loading：直接用 ContainedLoadingIndicator 的默认取色
        // （容器 primaryContainer、指示器 onPrimaryContainer），与 TmdbCastSheet 保持一致。
        ContainedLoadingIndicator(modifier = Modifier.size(size))
    }
}

/**
 * 搜索面板的「无结果」空态。
 *
 * 不复用 [LoadStateBox]：那是给**整页**用的缺省页（72dp 图标 + 标题 + 说明 + 可选按钮），
 * 塞进播放器的 480dp 小弹窗里会显得又大又空，说明文字还会和上方搜索框挤在一起。
 *
 * 这里用搜索面板专用的克制形态：42dp 灰底圆角图标 + 一行标题 + 一行弱化提示，
 * 整体居中、间距收紧，视觉重心留在搜索框上。
 */
@Composable
internal fun SheetSearchEmpty(
    @DrawableRes iconRes: Int,
    title: String,
    hint: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(50))
                // 低对比的容器色，避免灰底图标在深色面板上"糊"成一块
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (!hint.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * 面板里的一整块设置卡片（与设置页 `SettingsGroup` + `SettingsCard` 同一套视觉）。
 *
 * 播放页弹窗原来是各条独立胶囊（`SheetButton`），行与行之间是 10dp 真空隙，
 * 和设置页「一整张分组卡片、行间 2dp 细缝」差别明显。这里统一成卡片：
 * 内部按顺序拼首/中/尾圆角，外层不再需要额外间距。
 */
@Composable
internal fun SheetSettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        content()
    }
}

/**
 * 面板里的设置行：左侧标题（可带图标）+ 右侧内容（或单选圆钮），最小 56dp、16dp 内边距 ——
 * 尺寸与 `SettingsOptionRow` 一致，只是把字体换成本面板的文字缩放。
 *
 * @param leading  标题左侧的可选图标（「更多」面板里每项带图标）
 * @param selected 非空时在右侧渲染单选圆钮（单选组用）
 * @param trailing 右侧内容；与 [selected] 可同时存在（圆钮会排在内容之后）
 * @param content  需要独占整行的控件（如多选项胶囊组）—— 给了它时标题单独占一行，
 *                 控件换到下一行左对齐，避免标题被挤成省略号。
 */
@Composable
internal fun SheetSettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    position: SettingsCardPosition = SettingsCardPosition.SINGLE,
    leading: (@Composable () -> Unit)? = null,
    selected: Boolean? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: (@Composable RowScope.() -> Unit)? = null,
) {
    SettingsCard(position = position) {
        if (content == null) {
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .heightIn(min = SheetSettingsRowMinHeight)
                    .then(
                        if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
                    )
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leading?.let {
                    it()
                    Spacer(Modifier.width(playerDim(R.dimen.vs_12)))
                }
                Text(
                    text = title,
                    color = if (selected == true) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    fontSize = SheetSettingsTitleSize,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                trailing?.let {
                    Spacer(Modifier.width(playerDim(R.dimen.vs_12)))
                    it()
                }
                if (selected != null) {
                    RadioButton(selected = selected, onClick = null)
                }
            }
        } else {
            // 双行形态：标题占满首行，控件整体放到下一行（左对齐），
            // 这样「播放器 / 解码」这类多选项组不会被标题压成省略号。
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .heightIn(min = SheetSettingsRowMinHeight)
                    .then(
                        if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
                    )
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    leading?.let {
                        it()
                        Spacer(Modifier.width(playerDim(R.dimen.vs_12)))
                    }
                    Text(
                        text = title,
                        color = if (selected == true) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        fontSize = SheetSettingsTitleSize,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    // ⚠️ 双行形态也必须渲染 trailing：滑条组（倍速/画面参数）走的就是双行，
                    // 它的当前值挂在 trailing 上，漏渲染会让用户看不到数值。
                    trailing?.let {
                        Spacer(Modifier.width(playerDim(R.dimen.vs_12)))
                        it()
                    }
                    if (selected != null) {
                        RadioButton(selected = selected, onClick = null)
                    }
                }
                // 标题与控件行的间距：保持紧凑（6dp），否则双行卡片会显得很空
                Spacer(Modifier.height(playerDim(R.dimen.vs_5)))
                Row(verticalAlignment = Alignment.CenterVertically) { content() }
            }
        }
    }
}

/**
 * 搜索结果列表：**沿用设置页的卡片语言**（分组圆角 + `cardContainer` + 16dp 行内边距）。
 *
 * 播放面板里原来是各个独立的小胶囊（`SheetButton`，12dp 圆角 + `surfaceBright`），
 * 与设置页的「一整块分组卡片、行间 2dp 缝隙」不一致。这里改成同一套结构：
 * 相邻行用 [SettingsCardPosition] 决定圆角（首/中/尾/单行），视觉上拼成一张卡片。
 */
@Composable
internal fun SheetSearchResultList(
    count: Int,
    modifier: Modifier = Modifier,
    content: @Composable (index: Int, position: SettingsCardPosition) -> Unit,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(count = count) { index ->
            content(index, settingsCardPosition(index, count))
        }
    }
}

/**
 * 纯选项行（音轨 / 视轨 / 线路等）：标题 + 单选圆钮。
 *
 * 与 [SheetSettingsRow] 的区别只有**行高**：这类列表项没有右侧控件，
 * 套用设置行的 76dp 会显得上下留白过多，所以用 [SheetSelectRowHeight]。
 */
@Composable
internal fun SheetSelectOptionRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    position: SettingsCardPosition = SettingsCardPosition.SINGLE,
) {
    SettingsCard(position = position, modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = SheetSelectRowHeight)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                fontSize = SheetSettingsTitleSize,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            RadioButton(selected = selected, onClick = null)
        }
    }
}

/** 与 `SettingsGroup` 内部一致：首行上圆角、末行下圆角、中间直角、单行全圆角。 */
internal fun settingsCardPosition(index: Int, size: Int): SettingsCardPosition = when {
    size <= 1 -> SettingsCardPosition.SINGLE
    index == 0 -> SettingsCardPosition.FIRST
    index == size - 1 -> SettingsCardPosition.LAST
    else -> SettingsCardPosition.MIDDLE
}

/**
 * 搜索结果行：与 `SettingsRow` 对齐 —— 左侧标题、右侧可选箭头，最小 64dp 高、16dp 内边距。
 *
 * 不用 `SettingsRow` 直接实例化是因为这里要压一层 `type` 副标题（压缩包/文件），
 * 并且点击行为走 `combinedClickable` 以支持长按（未来可扩展），
 * 但**视觉参数全部照抄设置页**，保证两个页面观感一致。
 */
@Composable
internal fun SheetSearchResultRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    position: SettingsCardPosition = SettingsCardPosition.SINGLE,
) {
    SettingsCard(position = position, modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = SheetSearchRowHeight)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = SheetSettingsTitleSize,
                    // ⚠️ 必须显式给 lineHeight：只设 fontSize 时行距取字体默认值（约 1.5 倍），
                    // 折成两行后行与行之间会拉得很开。1.25 是紧凑但不挤的比例。
                    lineHeight = SheetSettingsTitleSize * 1.25f,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = SheetSmallButtonTextSize,
                        lineHeight = SheetSmallButtonTextSize * 1.25f,
                        fontWeight = SheetSmallButtonFontWeight,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun Context.findActivityOrNull(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}