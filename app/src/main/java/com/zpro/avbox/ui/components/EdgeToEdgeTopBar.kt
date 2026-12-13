package com.zpro.avbox.ui.components

import com.zpro.avbox.ui.theme.GLASS_BACKDROP_BAND_MARGIN_DP

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.graphics.blur.BlurStop
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zpro.avbox.ui.theme.LiquidGlassState
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBarScaffold(
    titleContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    collapseEnabled: Boolean = false,
    topBarStartInset: Dp = 0.dp,
    topScrimEnabled: Boolean = true,
    content: @Composable androidx.compose.foundation.layout.BoxScope.(topPadding: androidx.compose.ui.unit.Dp, bottomPadding: androidx.compose.ui.unit.Dp) -> Unit,
) {
    val scrollBehavior = if (collapseEnabled) {
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    } else {
        TopAppBarDefaults.pinnedScrollBehavior()
    }
    val glassConfig = LiquidGlassState.config
    val glassEnabled = glassConfig.controlsEnabled &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val glassColor by rememberUpdatedState(containerColor)
    val glassOnDraw: ContentDrawScope.() -> Unit = remember {
        { drawRect(glassColor); drawContent() }
    }
    // ⚠️ 两套采样层并存，别混用（类型不同、坐标系不同）：
    // 两层采样层，缺一不可（都走 kyant backdrop，同一套类型）：
    // ① glassBackdrop —— 录制「页面内容 + 下面的底衬」，供顶栏按钮取色。
    //    按钮必须看到底衬糊过之后的像素，否则按钮区域比周围更清晰，像被抠了个洞。
    // ② contentBackdrop —— 只录页面内容，供底衬自己取色；底衬若取 ① 会自采样递归。
    //
    // ⚠️ 两层都先铺 containerColor 再 drawContent()：
    // 页面背景画在录制层**之外**，不补底色的话，直接画在页面上的裸文字
    // （设置页分组标题「主题颜色」这类）在录制结果里背后是透明的，
    // 模糊透明仍是透明 ⇒ 衬底压不住它们。
    val glassBackdrop = rememberLayerBackdrop(onDraw = glassOnDraw)
    val contentBackdrop = rememberLayerBackdrop(onDraw = glassOnDraw)
    val pauseGlassRecording = LocalTopBarGlassPauseRecording.current
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = containerColor,
        topBar = {
            CompositionLocalProvider(
                LocalTopBarGlassBackdrop provides glassBackdrop.takeIf { glassEnabled }
            ) {
                TopAppBar(
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
                        .padding(start = topBarStartInset),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                    title = titleContent,
                    navigationIcon = {
                        if (navigationIcon != null) {
                            Box(modifier = Modifier.padding(start = 12.dp)) { navigationIcon() }
                        }
                    },
                    actions = {
                        Row(modifier = Modifier.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            actions()
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            }
        },
    ) { padding ->
        val topPadding = padding.calculateTopPadding()
        val density = LocalDensity.current
        val glassBandHeight = topPadding + GLASS_BACKDROP_BAND_MARGIN_DP.dp
        val glassBounds: (Size) -> Rect? = remember(density, glassBandHeight, containerColor) {
            { size -> Rect(0f, 0f, size.width, with(density) { glassBandHeight.toPx() }) }
        }
        Box(modifier = Modifier.fillMaxSize()) {
            // 外层：录制「内容 + 底衬」给顶栏按钮采样。
            // 注意 layerBackdrop 的绘制顺序 —— 它在 draw() 里先 drawContent() 再录层，
            // 所以底衬必须画在这层**内部**（下面的 Box 里），才能被一起录进去。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (glassEnabled) {
                            Modifier.layerBackdrop(glassBackdrop, glassBounds, pauseGlassRecording)
                        } else {
                            Modifier
                        }
                    ),
            ) {
                // 内层：只录页面内容，供底衬取色（避免底衬采样到它自己）。
                //
                // ⚠️ 这一层的录制**不能**跟着 `glassEnabled` 开关走：底衬的模糊只依赖它，
                // 若在「控件玻璃」开关关闭 / 未生效时也跳过录制，采样层就是空的 ⇒
                // 底衬采不到像素，退化成只有底色。
                val recording = glassEnabled || topScrimEnabled
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (recording) {
                                Modifier.layerBackdrop(contentBackdrop, glassBounds, pauseGlassRecording)
                            } else {
                                Modifier
                            }
                        ),
                ) {
                    content(
                        topPadding,
                        padding.calculateBottomPadding(),
                    )
                }
                if (topScrimEnabled) {
                    GlassTopScrim(
                        // 底衬取**内容层**（contentBackdrop），不取合成层
                        backdrop = contentBackdrop.takeIf { recording },
                        // 高度**严格等于顶栏实际高度**（状态栏 + 标题行）：衬底只覆盖导航栏本身，
                        // 不能往内容区多延一段，否则列表刚滚到顶栏下沿就被糊掉一截。
                        height = topPadding,
                    )
                }
            }
        }
    }
}

/**
 * 底衬上沿的模糊半径（最强处）。
 *
 * 移动端约 20~30f 就足够；超过 40f 收益递减，而带宽开销随半径上升。
 */
private const val TopScrimBlurRadius = 40f

/**
 * 淡出带：全强度保持到 [TopScrimBlurStartFraction]，到 [TopScrimBlurEndFraction] 完全清晰。
 *
 * 0 / 1 = 从顶栏上沿一直线性衰减到衬底下沿；想要「上半段全糊、下半段才开始变清晰」
 * 就把 StartFraction 调到 0.3 左右。
 */
private const val TopScrimBlurStartFraction = 0f

private const val TopScrimBlurEndFraction = 1f

/**
 * 底色不透明度：4 段（5 个色标，均分衬底）。
 *
 * 底色 = 页面背景色，作用是托住顶栏文字；洗掉内容靠下面的真实模糊。
 */
private val TopScrimColorAlphas = floatArrayOf(0.95f, 0.75f, 0.55f, 0.3f, 0f)

/** 把 [TopScrimColorAlphas] 均分铺成竖向渐变的色标（位置 0 / ¼ / ½ / ¾ / 1）。 */
private fun scrimColorStops(color: Color): Array<Pair<Float, Color>> {
    val last = (TopScrimColorAlphas.size - 1).coerceAtLeast(1)
    return Array(TopScrimColorAlphas.size) { index ->
        (index.toFloat() / last) to color.copy(alpha = TopScrimColorAlphas[index])
    }
}

/**
 * 顶栏底衬：**渐进模糊**（模糊强度沿高度连续衰减到 0）。
 *
 * 用 Compose 官方的 `BlurRadiusSpec`（1.13 起稳定），走 kyant backdrop 的采样管线：
 * 把 `BlurRadiusSpec.createRenderEffect(...)` 生成的 RenderEffect 塞进 `effects { effect(...) }`。
 *
 * 这条路是三次试错后收敛的结论：
 * 1. **自叠 N 层不同半径的原生 blur** —— 每层一次离屏缓冲 + 蒙版合成，开销与层数线性相关。
 *    层数少（4）有可见阶梯、层数多（20）切页掉帧，两难。
 * 2. **手写 AGSL 变半径高斯** —— `content.eval()` 只能取最近的离散样本、没有插值，
 *    半径沿 y 连续变化时相邻像素采样相位错位，真机出现横竖交错的密集网格伪影。
 *    调 tap 数 / padding 均无效，缺的正是官方内置的那个 `blur()` 原语。
 * 3. **miuix-blur** —— 效果正确，但引入了一整套 Compose Multiplatform 依赖。
 *
 * 官方实现（`BlurRadiusSpec`）内部 = mask alpha 求强度 + **内置 `blur()` 原语**
 * （可分离卷积 + 自适应降采样 + 双线性重采样）。第 2 条失败的根因正是缺这个原语。
 *
 * ⚠️ 渐变模糊比均匀模糊贵（清晰端要保锐利），只适合栏 / 边缘窄带；
 * **不要**把它铺到整屏。
 */
@Composable
private fun GlassTopScrim(
    backdrop: LayerBackdrop?,
    height: Dp,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
) {
    // 渐进模糊内部依赖 RuntimeShader，Android 13 以下无法生效 ⇒ 退化为纯渐变底色
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    if (backdrop == null || !supported) {
        TopScrim(height = height, color = color)
        return
    }
    val maxRadius = TopScrimBlurRadius.dp
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // 高度严格等于顶栏实际高度：衬底只覆盖导航栏本身，不往内容区多延
            .height(height)
            // ⚠️ 不要走 kyant 的 `drawPlainBackdrop + effects { effect(...) }`：
            // 那条路要先设 `padding` 把离屏图层向四周外扩，而 Compose 的
            // `BlurRadiusSpec` 内部 crop 恒为 (0,0)、mask 直接吃图层坐标，
            // 两者对不上 ⇒ 渐变整段落空，真机表现为「有底色但内容清晰、完全没糊」。
            //
            // 现在改成官方路径：自己用 `graphicsLayer.renderEffect` 做渐进模糊，
            // 作用于**本组件自己的绘制内容**（即下面 drawBehind 贴的背景快照）。
            // 图层尺寸 = 组件尺寸，fraction 0 就是组件上沿，没有 padding 干扰。
            .graphicsLayer {
                clip = true
                renderEffect = BlurRadiusSpec.verticalGradient(
                    listOf(
                        BlurStop(TopScrimBlurStartFraction, maxRadius),
                        BlurStop(TopScrimBlurEndFraction, 0.dp),
                    )
                ).createRenderEffect(
                    Size(size.width.toFloat(), size.height.toFloat()),
                    this,
                    TileMode.Clamp,
                )
            }
            .drawBehind {
                // 直接把采样层已经录好的内容贴上来（layer.topLeft 已由录制端对齐屏幕原点）
                drawLayer(backdrop.graphicsLayer)
            },
    ) {
        // 底色：只负责托住顶栏文字对比度
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(*scrimColorStops(color))),
        )
    }
}

@Composable
fun TopScrim(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    height: Dp = with(androidx.compose.ui.platform.LocalDensity.current) {
        (WindowInsets.statusBarsIgnoringVisibility.getTop(this) * 1.2f).toDp()
    },
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.verticalGradient(
                    0f to color.copy(alpha = 0.95f),
                    0.5f to color.copy(alpha = 0.7f),
                    1f to Color.Transparent,
                )
            ),
    )
}

@Composable
fun TopBarActionBox(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    fallbackColor: Color = MaterialTheme.colorScheme.surfaceBright,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .glassTopBarSurface(CircleShape, fallbackColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
    }
}
