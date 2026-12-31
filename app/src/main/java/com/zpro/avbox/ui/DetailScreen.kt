@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.zpro.avbox.ui

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import com.kyant.backdrop.Backdrop
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.zpro.avbox.R
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.player.state.PlayerUiState
import com.zpro.avbox.ui.player.CastSheet
import com.zpro.avbox.ui.player.EpisodeSheetView
import com.zpro.avbox.ui.components.HomeBackdrop
import com.zpro.avbox.ui.components.ImagePalette
import com.zpro.avbox.ui.components.EmptyStateAction
import com.zpro.avbox.ui.components.EmptyStateView
import com.zpro.avbox.ui.components.LocalTopBarGlassBackdrop
import com.zpro.avbox.ui.components.PosterBackdrop
import com.zpro.avbox.ui.components.VodCardMenu
import com.zpro.avbox.ui.components.rememberVodCardMenuState
import com.zpro.avbox.ui.theme.AppThemeState
import com.zpro.avbox.ui.theme.Motion
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.ui.settings.UiSettingsState
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.zpro.avbox.ui.page.jumpToSearch

private const val EntrySlideDurationMs = 300
private const val ContentSlideRatio = 0.2f

private const val FlatScrollScrimAlpha = 0.45f

/** 吸顶栏底衬：顶部较实、到底部完全透明，让按钮区始终可读又不形成硬边。 */
private const val StickyScrimTopAlpha = 0.92f
private const val StickyScrimFadeAlpha = 0.55f

private const val StickyActionAlpha = 0.75f

/** 玻璃采样带高度：顶栏（含状态栏）之外多留一点，覆盖按钮下沿。 */
private val DetailGlassBandPx = 72.dp

private val FlatPageScrimStops = arrayOf(
    0f to Color.Black.copy(alpha = 0.05f),
    0.45f to Color.Black.copy(alpha = 0.28f),
    0.75f to Color.Black.copy(alpha = 0.48f),
    1f to Color.Black.copy(alpha = 0.62f),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(activity: DetailActivity, vm: DetailViewModel) {
    val menuContext = LocalContext.current
    val pageState by vm.pageState.collectAsState()
    val full by vm.fullScreen.collectAsState()
    val rotating by vm.rotating.collectAsState()
    val playSignal by vm.playSignal.collectAsState()
    val enteringFullscreen by vm.enteringFullscreen.collectAsState()
    val exitingFullscreen by vm.exitingFullscreen.collectAsState()
    val vodMenu = rememberVodCardMenuState(
        lookupCollected = vm::isVideoCollected,
        onCollectToggle = vm::toggleVideoCollect,
    )

    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val heroFadePx = with(density) { HeroScrollFadeDistance.roundToPx() }
    val heroProgress by remember(listState, heroFadePx) {
        derivedStateOf {
            heroScrollProgress(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                heroFadePx,
            )
        }
    }
    val heroGone by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 }
    }
    // 吸顶栏的换源数据：候选源列表（含当前源），点开是设置页同款单选面板。
    //
    // ⚠️ 顺序必须**稳定**，不能「当前源永远排第一」。
    //
    // 原先写法是 `listOfNotNull(currentSourceName) + sourceChips`：每次切换源，
    // 新的当前源就被提到队首、旧的掉回队尾 —— 整个选项列表重排一遍。
    // 用户点的是第 2 项，菜单却在这次点击里把顺序全改了，视觉上就是「跳一下」。
    //
    // 现在按 key 排序（key 是源配置里的固定标识），当前源只影响高亮、不影响位置。
    val sourceChips by vm.sourceChips.collectAsState()
    // 当前源取自 `vodUi.info.sourceKey`（StateFlow，换源后详情一回来就会重组），
    // 而不是 `firstsourceKey`（语义是「进入本页时的源」），也不是 `vm.sourceKey`
    //（普通 var，Compose 观察不到变化）。
    val headerInfo by vm.vodUi.collectAsState()
    val currentSourceKey = headerInfo?.info?.sourceKey.orEmpty().ifEmpty { vm.sourceKey }
    val currentSourceName = ApiConfig.get().getSource(currentSourceKey)?.name
        ?.takeIf { it.isNotEmpty() }
        ?: currentSourceKey.takeIf { it.isNotEmpty() }
    val sourceOptions = remember(sourceChips, currentSourceName, currentSourceKey) {
        SourceOptionOrder.options(
            chips = sourceChips.map { SourceOptionOrder.Chip(it.key, it.name) },
            currentSourceKey = currentSourceKey,
            currentSourceName = currentSourceName,
        )
    }
    val onSelectStickySource: (Int) -> Unit = { index ->
        val name = sourceOptions.getOrNull(index)
        if (name != null && name != currentSourceName) {
            sourceChips.firstOrNull { it.name == name }?.let { chip ->
                vm.candidateForKey(chip.key)?.let { vm.switchSource(it) }
            }
        }
    }
    val configuration = LocalConfiguration.current
    val flatHero = flatHeroLayout(
        configuration.smallestScreenWidthDp,
        configuration.screenWidthDp,
        configuration.screenHeightDp,
    )
    LaunchedEffect(heroGone, flatHero) { activity.setStatusBarIconsLight(heroGone && !flatHero) }

    val isLandscapeNow = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val fullBox = DetailFullScreenFrame.fullBox(rotating, full, isLandscapeNow)
    val inTransition = enteringFullscreen || exitingFullscreen
    var slideWidthPx by remember { mutableFloatStateOf(0f) }

    val container = activity.playContainer
    val scope = rememberCoroutineScope()
    var backdropPic by remember { mutableStateOf("") }
    val pendingPic = vm.pendingPicture
    val backdropSource = backdropPic.ifEmpty { pendingPic }
    // ⚠️ 取色按「具体图片地址」存，且**有历史颜色时绝不回退到 null**。
    //
    // 真机日志实证的两个闪白来源：
    // 1. 同一部片的背景图先挂站点图、TMDB 图到了再换，两种颜色互相覆盖 ⇒ 交替闪烁；
    // 2. 新图还没取完色时旧逻辑直接返回 null ⇒ 背景回落系统 surface（浅色下就是白）。
    //
    // 现在：优先用当前图自己的颜色；没有就用上一张图的颜色顶着（宁可色差一点，
    // 也不要白一下）；等新图取到色再平滑换过去。颜色本身由 PosterSeedCache 持久化，
    // 看过的片第二次起首帧就有值。
    val seedByUrl = remember { mutableStateMapOf<String, Int>() }
    val rawSeedArgb = backdropSource.takeIf { it.isNotEmpty() }?.let { url ->
        seedByUrl[url] ?: HomeBackdrop.seedOf(url)
    }

    // 按海报记住取色结果：换片后地址失配，不会把上一部片的颜色带过去。
    var retainedSeed by remember { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(backdropSource, rawSeedArgb) {
        val seed = rawSeedArgb
        if (backdropSource.isNotEmpty() && seed != null) {
            retainedSeed = backdropSource to seed
            // 回写缓存，键用**实际取色的那张图**，下次进同一部片能直接命中。
            HomeBackdrop.put(backdropSource, seed)
            vm.rememberBackdropSeed(seed)
        }
    }
    val backdropSeedArgb = rawSeedArgb
        ?: retainedSeed?.second
        // 最后兜底：主页 Hero 缓存的任意一次取色都比系统默认色更接近「有主题」的观感，
        // 但优先仍是本页/本图的颜色。
        ?: backdropSource.takeIf { it.isNotEmpty() }?.let { HomeBackdrop.seedOf(it) }
    val darkTheme = AppThemeState.isDark(isSystemInDarkTheme()) || flatHero
    val schemeSeed = backdropSeedArgb ?: if (flatHero) AppThemeState.config.seedArgb else null
    // 背景色来源排查：首帧是否已经拿到 seed，决定「背景闪白」是取色缺失还是时序问题。
    LaunchedEffect(schemeSeed, pendingPic, pageState) {
        AppLog.i(
            "echo-detail-seed: scheme=" + schemeSeed +
                " raw=" + rawSeedArgb +
                " retained=" + retainedSeed?.second +
                " pic=" + pendingPic.take(60) +
                " page=" + pageState,
        )
    }
    val colorScheme = schemeSeed?.let { argb ->
        remember(argb, darkTheme) {
            AppThemeState.customScheme(argb, darkTheme, AppThemeState.config.style)
        }
    } ?: MaterialTheme.colorScheme

    LaunchedEffect(pageState) {
        if (pageState is DetailViewModel.PageState.Loading) {
            backdropPic = ""
            // ⚠️ 这里**不要**再清取色（2026-12 真机日志实证的「信息背景层闪白」根因）。
            // 日志：`scheme=null raw=null retained=null ... page=Loading` 紧接着
            // `scheme=-7772326 ... page=Ready` —— 进详情页时会先有一帧 Loading，
            // 把已经算好的取色清掉 ⇒ 背景回落系统 surface（浅色主题下就是白）⇒ 闪一下。
            //
            // 取色现在按「具体图片地址」存（`seedByUrl` / `retainedSeed` 都带 url），
            // 换片后地址失配自然失效，不需要靠清空来防串色。
        }
    }

    LaunchedEffect(pageState) {
        if (pageState is DetailViewModel.PageState.Ready) {
            withFrameNanos { }
            withFrameNanos { }
            activity.preheatWebView()
        }
    }

    // 详情页只有在「小屏形态」下才需要自己的播放容器：
    // 在线入口点播放是直接进统一播放页，详情页不该为它创建内核宿主（创建了就会挂出一个小窗）。
    val smallPlayerEnabled by vm.smallPlayerEnabled.collectAsState()
    LaunchedEffect(smallPlayerEnabled, playSignal) {
        if (activity.playContainer == null && smallPlayerEnabled && playSignal > 0) {
            activity.ensurePlayContainer()
        }
    }

    // 容器一出现，面板渲染点就换成容器里的 `PlayerOverlay`：先清掉本地兜底标记，
    // 否则容器释放（离开播放页等）时这份面板会「自己冒出来」。
    LaunchedEffect(container) {
        if (container != null) vm.clearEpisodeSheetFlag()
    }

    LaunchedEffect(vm) {
        vm.playbackCommands.collect { command ->
            // ⚠️ 只有容器真的存在时才能转发；未起播时容器为 null，
            // 这里如果直接 `?: return@collect` 会把「打开选集」命令整条丢掉，
            // 表现为详情页点「全部」完全没反应（面板由下面的本地渲染分支负责）。
            val c = activity.playContainer
            when (command) {
                is PlaybackCommand.StopForContentSwitch -> c?.stopForContentSwitch()
                is PlaybackCommand.StopForSourceSwitch -> c?.stopForSourceSwitch(command.tip)
                is PlaybackCommand.ClearSourceSwitchTip -> c?.clearSourceSwitchTip()
                is PlaybackCommand.SetEpisodeSheetOpen -> {
                    if (c == null) return@collect
                    if (command.open) c.showEpisodeSheetFromHost() else c.dismissEpisodeSheet()
                }
                is PlaybackCommand.SelectQuality -> c?.selectQuality(command.position)
            }
        }
    }

    LaunchedEffect(playSignal) {
        if (playSignal > 0) activity.playCurrent()
    }

    val openPageSignal by vm.openPlaybackPageSignal.collectAsState()
    LaunchedEffect(openPageSignal) {
        if (openPageSignal > 0) activity.openPlaybackPage()
    }

    var musicWatch by remember { mutableStateOf(false) }
    var musicArmed by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { musicWatch = true }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { musicWatch = false }
    LaunchedEffect(playSignal) {
        if (playSignal > 0) musicArmed = true
    }
    LaunchedEffect(musicWatch, musicArmed) {
        if (!musicWatch || !musicArmed) return@LaunchedEffect
        while (musicArmed) {
            snapshotFlow {
                activity.playContainer?.uiState()?.playState to UiSettingsState.config.musicAutoOpenPage
            }
                .filter { (_, enabled) -> enabled }
                .first { activity.musicPlaybackDetected() }
            if (activity.handOffToMusicPlayer()) {
                musicArmed = false
            } else {
                delay(300)
            }
        }
    }

    val slideAnim = remember { Animatable(0f) }

    fun slideProgress(): Float = if (inTransition) slideAnim.value else if (full) 1f else 0f

    LaunchedEffect(enteringFullscreen, exitingFullscreen) {
        when {
            exitingFullscreen -> {
                // 接住当前速度反向：滑入途中点返回也能顺滑折返，不顿一下。
                slideAnim.animateTo(
                    0f,
                    tween(EntrySlideDurationMs, easing = Motion.standardEasing),
                    initialVelocity = slideAnim.velocity,
                )
                try {
                    vm.onExitSlideFinished()
                } finally {
                    activity.settleRotationAfterExit()
                }
            }

            enteringFullscreen -> {
                activity.settleRotationAfterExit()
                slideAnim.animateTo(
                    1f,
                    tween(EntrySlideDurationMs, easing = Motion.standardEasing),
                    initialVelocity = slideAnim.velocity,
                )
                vm.onEntrySlideFinished()
            }
        }
    }

    LaunchedEffect(inTransition, container) {
        activity.setPlayerTouchBlocked(inTransition)
    }

    LaunchedEffect(full) {
        activity.applyFullscreen(full)
    }

    LaunchedEffect(Unit) {
        vm.toastEvent.collect { message ->
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        vm.finishEvent.collect {
            activity.finish()
        }
    }

    // 详情拉不到但有本地缓存：由这里起播放页（VM 只有 Application context，起 Activity 会崩），
    // 跳转后关掉详情页，避免用户返回时停在一个永远空的页面上。
    LaunchedEffect(Unit) {
        vm.cachePlayEvent.collect { request ->
            PlaybackActivity.startFromCache(
                activity,
                request.groupKey,
                request.episodeIndex,
            )
            activity.finish()
        }
    }

    // 顶部栏玻璃的采样层：录制范围用 `glassBounds` 限定为「顶部那一条」，不是全屏。
    // ⚠️ `onDraw` 必须先垫一层实色底再 `drawContent()`：页面底色（根 Box 的 surface）
    // 和背后的模糊海报都在录制节点之外，不垫底时「只有文字的区域」录到的是
    // 「透明 + 几行字」，26dp 高斯一糊几乎什么都不剩 —— 表现为只有海报（不透明图片）
    // 能看出模糊，标题 / 简介 / 线路标题这些纯文字的层看着完全没效果。
    val pageBackdropBase = colorScheme.surface
    val pageBackdropOnDraw: ContentDrawScope.() -> Unit = remember(pageBackdropBase) {
        { drawRect(pageBackdropBase); drawContent() }
    }
    val pageBackdrop = rememberLayerBackdrop(onDraw = pageBackdropOnDraw)
    val glassBandHeight = with(density) {
        WindowInsets.statusBarsIgnoringVisibility.getTop(this).toDp() + DetailGlassBandPx
    }
    val glassBounds: (Size) -> Rect? = remember(glassBandHeight, density) {
        { size -> Rect(0f, 0f, size.width, with(density) { glassBandHeight.toPx() }) }
    }
    // 播放按钮单独用一份 backdrop，只采海报层：它和顶部栏不能共用同一个采样层，
    // 否则「采样层包含播放按钮自己」会自采样递归闪退。底衬同样垫 surface。
    val posterBackdrop = rememberLayerBackdrop(onDraw = pageBackdropOnDraw)
    MaterialTheme(colorScheme = colorScheme) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { slideWidthPx = it.width.toFloat() }
                .background(MaterialTheme.colorScheme.surface),
        ) {
            // 采样范围 = 「海报底图 + 内容层」，即吸顶按钮背后真实可见的整页：
            // 只有把底色/海报一起录进来，滚到纯文字区域时按钮里才糊得出东西。
            // ⚠️ 绝不能把「使用该 backdrop 的玻璃按钮」也包进来 —— 吸顶栏与播放胶囊
            // 都在这一层外面、属于「观察者」；一旦落进录制范围就会自采样递归，
            // 绘制时直接栈溢出闪退（真机复现过）。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(pageBackdrop, glassBounds),
            ) {
                if (flatHero) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.fillMaxSize().layerBackdrop(posterBackdrop)) {
                            val info = vm.vodInfo
                            if (info != null) {
                                DetailHeroPoster(
                                    vm = vm,
                                    title = info.name ?: "TVBox",
                                    altTitle = info.en,
                                    picture = info.pic,
                                    year = info.year,
                                    onImage = { image ->
                                        scope.launch {
                                            val seed = withContext(Dispatchers.Default) { ImagePalette.seedOf(image) }
                                            val url = info.pic.orEmpty()
                                            if (seed != null && url.isNotEmpty()) seedByUrl[url] = seed
                                        }
                                    },
                                    // 背景图：TMDB 有缓存路径时优先用它，其次才是站点图。
                                    //
                                    // 真机日志：这里会先收到站点图、TMDB 图到达后再收到一次，
                                    // 每次替换都会让底层背景重挂（Crossfade 硬切 + 取色重算），
                                    // 观感上就是「背景闪一下」。
                                    // `cachedTmdbHeroImage()` 读的是 TMDB 的**同步缓存**，
                                    // 看过的片首帧就能拿到 TMDB 图地址，于是背景第一帧即定稿、
                                    // 不再从站点图二次替换。
                                    onBackdropPic = { siteUrl ->
                                        val next = vm.cachedTmdbHeroImage() ?: siteUrl
                                        if (backdropPic != next) backdropPic = next
                                    },
                                    paused = full,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Brush.verticalGradient(*FlatPageScrimStops)),
                            )
                        }
                        FlatScrollScrim(progress = { heroProgress })
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize().layerBackdrop(posterBackdrop)) {
                        PosterBackdrop(
                            pic = backdropSource,
                            onImage = { image ->
                                scope.launch {
                                    val seed = withContext(Dispatchers.Default) { ImagePalette.seedOf(image) }
                                    val url = backdropSource
                                    if (seed != null && url.isNotEmpty()) seedByUrl[url] = seed
                                }
                            },
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .offset {
                            IntOffset((-slideProgress() * slideWidthPx * ContentSlideRatio).toInt(), 0)
                        },
                ) {
                    if (!fullBox || exitingFullscreen) {
                        when (val state = pageState) {
                            is DetailViewModel.PageState.Loading -> {
                                // 占位：真正的加载遮罩画在顶部栏之后（能盖住顶部按钮）
                            }

                            is DetailViewModel.PageState.Empty -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    DetailEmptyState(
                                        vm = vm,
                                        msg = state.msg,
                                        onRetry = { vm.retry() },
                                    )
                                }
                            }

                            is DetailViewModel.PageState.Ready -> {
                                // 播放按钮等「内容里的玻璃」采样海报层（在内容层外面，无递归）
                                CompositionLocalProvider(LocalTopBarGlassBackdrop provides posterBackdrop) {
                                    DetailContent(
                                        activity = activity,
                                        vm = vm,
                                        listState = listState,
                                        onPosterPic = { siteUrl ->
                                            // 同 flat 布局：优先 TMDb 背景图，避免首帧站点图被二次替换
                                            val next = vm.cachedTmdbHeroImage() ?: siteUrl
                                            if (backdropPic != next) backdropPic = next
                                        },
                                        onSeed = { argb ->
                                            // 同样按当前背景图地址登记，避免不同图的颜色互相覆盖
                                            val url = backdropSource
                                            if (argb != null && url.isNotEmpty()) seedByUrl[url] = argb
                                        },
                                    )
                                }
                            }
                        }
                    }
                    // 只有 Ready 才画顶部黑色渐变：加载态与空态都没有按钮需要 `DetailTopScrim` 托底，
                    // 而它会在状态栏那一条压出一道黑边，和下方偏白的背景形成分界，
                    // 看起来像「残留的一条阴影」。
                    if ((!fullBox || exitingFullscreen) && pageState is DetailViewModel.PageState.Ready) {
                        DetailTopScrim(
                            modifier = Modifier.align(Alignment.TopCenter),
                            alpha = if (flatHero) 1f else 1f - heroProgress,
                        )
                    }
                }
            }

            // 吸顶栏放在采样层外面：它是玻璃的「观察者」，不能落在被采集的内容里。
            // 加载态**不渲染**（而非被遮罩压住）：那时页面还没有内容可看，
            // 按钮悬在遮罩上会「透出来」，等 Ready 再出现，视觉上更干净。
            //
            // ⚠️ 小窗形态（smallPlayerEnabled）下也不渲染：顶部是小窗播放区，
            // 「返回 / 站点切换」两个按钮会直接压在视频上（用户明确要求隐藏）。
            // 返回仍可用系统返回键 / 手势。
            //
            // ⚠️ **空态（Empty）同样不渲染**（2026-12-12）：那时整屏只有缺省页，
            // 顶部这排「返回 / 换源」按钮没有可作用的对象，压在海报上反而像残留的导航栏。
            // 空态自身已有「重试 / 搜索」出口，返回走系统返回键 / 手势。
            val hideTopBar = smallPlayerEnabled
            // Ready 才有「页面内容」：加载态与空态都不该出现吸顶栏。
            val showTopBarContent = pageState is DetailViewModel.PageState.Ready
            if (!hideTopBar && (!fullBox || exitingFullscreen) && showTopBarContent) {
                CompositionLocalProvider(LocalTopBarGlassBackdrop provides pageBackdrop) {
                    DetailStickyTopBar(
                        currentSourceName = currentSourceName,
                        sourceNames = sourceOptions,
                        onSelectSource = onSelectStickySource,
                        onSourceMenuOpen = { vm.ensureSourceSearch() },
                        onBack = { activity.onBackPressedDispatcher.onBackPressed() },
                        scrimAlpha = if (flatHero) 1f else heroProgress.coerceIn(0f, 1f),
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }

            // 加载遮罩：**不加任何底色**（与改造前一致）—— 底下的模糊海报直接透上来，
            // 铺 surface 会偏白。顶部栏在加载态已不渲染，所以不需要靠遮罩去盖它。
            AnimatedVisibility(
                visible = (!fullBox || exitingFullscreen) && pageState is DetailViewModel.PageState.Loading,
                enter = fadeIn(Motion.actionSpring),
                exit = fadeOut(Motion.actionSpring),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            // 遮罩期间吞掉触摸，避免在还没加载完时点进空页面
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    ContainedLoadingIndicator(Modifier.size(64.dp))
                }
            }

            container?.uiState()?.let { PlayerCastOverlay(it, opaque = false) }

            // 未起播（没有播放容器）时的选集面板兜底。
            // 面板的唯一渲染点在容器里（`PlayerOverlay`），但容器**小窗形态**下渲染出来的
            // 面板只会画在那块小方块里（容器树没有 `SheetHost`，遮罩 `fillMaxSize` 撑的是小窗
            // 而不是整页），视觉上等于「点了全部没弹窗」。
            // 所以：容器不存在 **或** 容器是小窗预览态时，都由这里在页面树里渲染。
            // `previewMode` 读的是 Compose 状态，容器被重建/切换形态时会自动重组合。
            val previewContainer = container?.uiState()?.previewMode == true
            if (container == null || previewContainer) {
                DetailEpisodeSheetFallback(vm = vm)
            }

            if (inTransition) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        },
                )
            }
        }

        // 选集面板由 `PlayerOverlay` 渲染（唯一渲染点），但那只在**容器存在时**才有；
        // 未起播的默认态没有渲染点，由上面的 `DetailEpisodeSheetFallback` 补画，
        // 两者以「容器是否为 null」互斥，不会出现两份面板打架（取消后重弹）。

        VodCardMenu(vodMenu) { menuContext.jumpToSearch(it) }
    }
}

/**
 * 未起播（没有播放容器）时的选集面板。
 *
 * 只在 `playContainer == null` 时渲染：此时面板叠在页面内容上而不是视频上，
 * 所以用磨砂底（`opaque = false`），并走 `SheetHostScaffold` 的采样通道。
 *
 * 数据完全复用 `DetailViewModel.buildEpisodeSheetState()`，与播放器内那份同源；
 * 「全部 / 缓存」切换只要重建 VM 数据即可，本处是直接订阅 flow 重组的，
 * 不存在快照滞留问题。
 */
@Composable
private fun DetailEpisodeSheetFallback(vm: DetailViewModel) {
    val open by vm.episodeSheet.collectAsState()
    if (!open) return
    val playlist by vm.playlist.collectAsState()
    val qualityOptions by vm.qualityOptions.collectAsState()
    val qualitySelected by vm.qualitySelected.collectAsState()
    // 缓存完成后「缓存」入口与每集的缓存标识要跟着变，所以订阅版本号。
    val epoch by vm.cacheEpoch.collectAsState()
    val canSwitchToCache = remember(epoch, vm) { vm.hasAnyCachedEpisode() }
    val loading by vm.playlistLoading.collectAsState()
    val loadFailed by vm.playlistLoadFailed.collectAsState()
    val configuration = LocalConfiguration.current
    EpisodeSheetView(
        open = true,
        playlist = playlist,
        title = vm.episodeSheetTitle(),
        canSwitchToCache = canSwitchToCache,
        slideFromEnd = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
        qualityOptions = qualityOptions,
        qualitySelected = qualitySelected,
        onSelectQuality = { vm.switchQuality(it) },
        onSelectCacheMode = { toCache -> vm.selectCacheMode(toCache) },
        loading = loading,
        loadFailed = loadFailed,
        onRetryLoad = { vm.loadOnlinePlaylist(vm.vodId, vm.sourceKey) },
        opaque = false,
        onDismiss = { vm.dismissEpisodeSheet() },
        onSelect = { number -> vm.onEpisodeClick(number) },
    )
}

/**
 * 详情页缺省页（空态 / 拉取失败）。
 *
 * **不再区分断网 / 联网**：一律「暂无片源」，站点给了错误文案时用站点原文。
 * 「搜索」入口复用片名 —— 没有片名（直接带 id 进来且没传 title）时只留重试。
 */
@Composable
private fun DetailEmptyState(vm: DetailViewModel, msg: String?, onRetry: () -> Unit) {
    val context = LocalContext.current
    val title = vm.currentTitle
    val hasMsg = !msg.isNullOrBlank()
    EmptyStateView(
        title = if (hasMsg) stringResource(R.string.common_load_failed_network) else stringResource(R.string.detail_empty_title),
        message = if (hasMsg) msg else stringResource(R.string.detail_empty_hint),
        icon = if (hasMsg) Icons.Rounded.CloudOff else null,
        iconRes = if (hasMsg) null else R.drawable.ic_detail_switch_source,
        // 底下是模糊海报层，缺省页铺一张卡片底保证文字对比度。
        card = true,
        primaryAction = EmptyStateAction(
            label = stringResource(R.string.common_retry),
            onClick = onRetry,
        ),
        secondaryAction = if (title.isNotEmpty()) {
            EmptyStateAction(
                label = stringResource(R.string.common_search),
                onClick = { context.jumpToSearch(title) },
            )
        } else {
            null
        },
    )
}

@Composable
private fun PlayerCastOverlay(state: PlayerUiState, opaque: Boolean) {
    // 点投屏到拿到地址之间要解析（最长 5s）：给一个轻量 loading，
    // 否则这段时间界面毫无变化，用户会以为按钮坏了并反复点。
    // 出现 / 消失都淡入淡出，不硬切。
    AnimatedVisibility(
        visible = state.castPreparing,
        enter = Motion.scaleFadeEnter(initialScale = 0.94f),
        exit = fadeOut(Motion.actionSpring),
    ) {
        CastPreparingOverlay()
    }
    state.castSheet?.let { sheet ->
        // 详情页未起播：底下是海报页，走磨砂；全屏播放时底下是视频，必须实色。
        CastSheet(sheet, onDismiss = { state.dismissCastSheet() }, opaque = opaque)
    }
}

@Composable
private fun CastPreparingOverlay() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                // 吞掉触摸：准备期间避免重复点投屏把请求叠起来
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ContainedLoadingIndicator(
                    modifier = Modifier.size(22.dp),
                    containerColor = Color.Transparent,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.cast_preparing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun DetailStickyTopBar(
    currentSourceName: String?,
    sourceNames: List<String>,
    onSelectSource: (Int) -> Unit,
    onSourceMenuOpen: () -> Unit,
    onBack: () -> Unit,
    scrimAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val alpha = scrimAlpha.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            // 滚走后按钮下垫一层渐变底，避免按钮直接压在内容上糊成一片；
            // 未滚动时透明，让 hero 的顶部渐暗层继续负责可读性。
            // ⚠️ 收尾色标必须用 `surface.copy(alpha = 0f)`，不能用 `Color.Transparent`：
            // 后者是「透明黑」，与浅色 surface 做 sRGB 插值会经过灰色，
            // 画出来就是一条横向贯穿整屏的灰白发丝带（真机踩过）。
            .background(
                Brush.verticalGradient(
                    0f to MaterialTheme.colorScheme.surface.copy(alpha = StickyScrimTopAlpha * alpha),
                    0.7f to MaterialTheme.colorScheme.surface.copy(alpha = StickyScrimFadeAlpha * alpha),
                    1f to MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                ),
            ),
    ) {
        DetailHeroTopActions(
            currentSourceName = currentSourceName,
            sourceNames = sourceNames,
            onSelectSource = onSelectSource,
            onSourceMenuOpen = onSourceMenuOpen,
            onBack = onBack,
            fallbackColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = StickyActionAlpha),
        )
    }
}

@Composable
private fun FlatScrollScrim(progress: () -> Float) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Color.Black.copy(
                    alpha = FlatScrollScrimAlpha * progress().coerceIn(0f, 1f),
                ),
            ),
    )
}

