@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.zpro.avbox.ui

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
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
import com.zpro.avbox.ui.components.LoadState
import com.zpro.avbox.ui.components.LoadStateBox
import com.zpro.avbox.ui.components.LocalTopBarGlassBackdrop
import com.zpro.avbox.ui.components.PosterBackdrop
import com.zpro.avbox.ui.components.VodCardMenu
import com.zpro.avbox.ui.components.rememberVodCardMenuState
import com.zpro.avbox.ui.theme.AppThemeState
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
    // 吸顶栏的换源数据：当前源 + 其它候选源，点开是设置页同款单选面板
    val sourceChips by vm.sourceChips.collectAsState()
    val currentSourceName = ApiConfig.get().getSource(vm.firstsourceKey)?.name
        ?.takeIf { it.isNotEmpty() }
        ?: vm.firstsourceKey.takeIf { it.isNotEmpty() }
    val stickySourceNames = remember(sourceChips, currentSourceName) {
        listOfNotNull(currentSourceName) + sourceChips.map { it.name }
    }.distinct()
    val onSelectStickySource: (Int) -> Unit = { index ->
        val name = stickySourceNames.getOrNull(index)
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
    var backdropSeed by remember { mutableStateOf<Int?>(null) }
    val pendingPic = vm.pendingPicture
    val backdropSource = backdropPic.ifEmpty { pendingPic }
    val backdropSeedArgb = backdropSeed ?: HomeBackdrop.seedOf(pendingPic)
    val darkTheme = AppThemeState.isDark(isSystemInDarkTheme()) || flatHero
    val schemeSeed = backdropSeedArgb ?: if (flatHero) AppThemeState.config.seedArgb else null
    val colorScheme = schemeSeed?.let { argb ->
        remember(argb, darkTheme) {
            AppThemeState.customScheme(argb, darkTheme, AppThemeState.config.style)
        }
    } ?: MaterialTheme.colorScheme

    LaunchedEffect(pageState) {
        if (pageState is DetailViewModel.PageState.Loading) {
            backdropPic = ""
            backdropSeed = null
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
                slideAnim.animateTo(0f, tween(EntrySlideDurationMs, easing = FastOutSlowInEasing))
                try {
                    vm.onExitSlideFinished()
                } finally {
                    activity.settleRotationAfterExit()
                }
            }

            enteringFullscreen -> {
                activity.settleRotationAfterExit()
                slideAnim.animateTo(1f, tween(EntrySlideDurationMs, easing = FastOutSlowInEasing))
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
                                            if (seed != null && backdropSeed == null) backdropSeed = seed
                                        }
                                    },
                                    onBackdropPic = { backdropPic = it },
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
                                    if (seed != null && backdropSeed == null) backdropSeed = seed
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
                                Column(modifier = Modifier.fillMaxSize()) {
                                    LoadStateBox(
                                        state = LoadState.Empty,
                                        emptyText = state.msg ?: stringResource(R.string.detail_empty_source),
                                        errorText = "",
                                        retryText = "",
                                        modifier = Modifier.weight(1f),
                                    )
                                    SourceSection(vm, currentSourceName = null)
                                }
                            }

                            is DetailViewModel.PageState.Ready -> {
                                // 播放按钮等「内容里的玻璃」采样海报层（在内容层外面，无递归）
                                CompositionLocalProvider(LocalTopBarGlassBackdrop provides posterBackdrop) {
                                    DetailContent(
                                        activity = activity,
                                        vm = vm,
                                        listState = listState,
                                        onPosterPic = { backdropPic = it },
                                        onSeed = { argb -> if (argb != null) backdropSeed = argb },
                                    )
                                }
                            }
                        }
                    }
                    // 加载态不画顶部黑色渐变：那时上面没有按钮需要 `DetailTopScrim` 托底，
                    // 而它会在状态栏那一条压出一道黑边，和下方偏白的背景形成分界，
                    // 看起来像「残留的一条阴影」。等 Ready 再画。
                    if ((!fullBox || exitingFullscreen) && pageState !is DetailViewModel.PageState.Loading) {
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
            val hideTopBar = smallPlayerEnabled
            if (!hideTopBar && (!fullBox || exitingFullscreen) &&
                pageState !is DetailViewModel.PageState.Loading
            ) {
                CompositionLocalProvider(LocalTopBarGlassBackdrop provides pageBackdrop) {
                    DetailStickyTopBar(
                        currentSourceName = currentSourceName,
                        sourceNames = stickySourceNames,
                        onSelectSource = onSelectStickySource,
                        onBack = { activity.onBackPressedDispatcher.onBackPressed() },
                        scrimAlpha = if (flatHero) 1f else heroProgress.coerceIn(0f, 1f),
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }

            // 加载遮罩：**不加任何底色**（与改造前一致）—— 底下的模糊海报直接透上来，
            // 铺 surface 会偏白。顶部栏在加载态已不渲染，所以不需要靠遮罩去盖它。
            if ((!fullBox || exitingFullscreen) && pageState is DetailViewModel.PageState.Loading) {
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
            // 面板的唯一渲染点是 `PlayerOverlay`，而它只在容器/内核起来之后才存在 ——
            // 默认态点「全部」根本没有渲染点，于是「点了没反应」。这里只在**容器不存在**
            // 时补画一份，与播放器内那份互斥，不会出现「取消后重弹」。
            if (container == null) {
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
        onToggleCacheMode = { vm.toggleEpisodeCacheMode() },
        loading = loading,
        opaque = false,
        onDismiss = { vm.dismissEpisodeSheet() },
        onSelect = { number -> vm.onEpisodeClick(number) },
    )
}

@Composable
private fun PlayerCastOverlay(state: PlayerUiState, opaque: Boolean) {
    if (state.castPreparing) {
        // 点投屏到拿到地址之间要解析（最长 5s）：给一个轻量 loading，
        // 否则这段时间界面毫无变化，用户会以为按钮坏了并反复点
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
