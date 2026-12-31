package com.zpro.avbox.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.Image
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.zpro.avbox.R
import com.zpro.avbox.ui.player.PLAYER_PRESS_SCALE
import com.zpro.avbox.ui.components.AVBoxOptionMenu
import com.zpro.avbox.ui.components.HeroImageSizes
import com.zpro.avbox.ui.components.HeroRating
import com.zpro.avbox.ui.components.ImagePalette
import com.zpro.avbox.ui.components.LocalTopBarGlassBackdrop
import com.zpro.avbox.ui.components.PosterSize
import com.zpro.avbox.ui.components.RatingSource
import com.zpro.avbox.ui.components.TopBarActionBox
import com.zpro.avbox.ui.components.VodPoster
import com.zpro.avbox.ui.components.glassTopBarSurface
import com.zpro.avbox.ui.components.isRatingNote
import com.zpro.avbox.ui.components.pressScale
import com.zpro.avbox.ui.components.rememberHeroImageSizes
import com.zpro.avbox.ui.components.heroPosterSize
import com.zpro.avbox.ui.components.resolveHeroRating
import com.zpro.avbox.ui.components.tmdbUrlOf
import com.zpro.avbox.ui.page.TmdbPosterStyle
import com.zpro.avbox.ui.theme.AppThemeState
import com.zpro.avbox.ui.theme.Motion
import com.zpro.avbox.ui.theme.rememberReducedMotion
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.TmdbImages
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DetailTopScrimAlpha = 0.32f

private const val HeroCircleAlpha = 0.6f

private const val HERO_IMAGE_HEIGHT_RATIO = 0.50f

private const val HERO_ROLL_INTERVAL_MS = 5000L

private const val HERO_ROLL_ANIM_MS = 300

private val DetailHeroFadeStops = arrayOf(
    0.75f to 0.05f,
    0.84f to 0.40f,
    0.90f to 0.72f,
    0.96f to 0.92f,
    1f to 1f,
)

private const val HERO_TMDB_LOADING_TIMEOUT_MS = 1200L

private const val HERO_TMDB_LOGO_TIMEOUT_MS = 1200L

private const val HeroLogoWidthFraction = 0.85f

private const val HeroFlatLogoWidthFraction = 0.42f

private const val HeroFlatDescriptionWidthFraction = 0.55f

private val HeroFlatBottomPadding = 28.dp

private val DetailTopScrimExtra = 24.dp

private val HeroImageMinHeight = 280.dp

private val HeroImageMaxHeight = 460.dp

private val HeroContentHorizontalPadding = 16.dp

private val HeroContentTopPadding = 10.dp

private val HeroContentBottomPadding = 2.dp

/** 标题与下方信息行之间要留出的可见间距。 */
private val HeroTitleBottomGap = 16.dp

private val HeroPlayCapsuleHeight = 52.dp

/** 信息层整体上移半个播放胶囊高度，让文字区更多地压在海报渐隐区上。 */
private val HeroInfoLayerLift = HeroPlayCapsuleHeight / 2

/**
 * 标题底边留白。信息层整体上移了 [HeroInfoLayerLift] 且自身还有 [HeroContentTopPadding]，
 * 原先 16dp 会被吃掉、标题几乎贴住首行文字；这里补足，让标题真正上移并留出
 * [HeroTitleBottomGap] 的间距。
 */
private val HeroLogoBottomPadding = HeroTitleBottomGap + HeroInfoLayerLift - HeroContentTopPadding

/**
 * 上移信息层，同时把它的布局高度扣掉同样的量。
 * 只用 `offset` 会在简介下方多留一条与位移等高的空白，这里在 measure 阶段同步收掉。
 */
private fun Modifier.liftInfoLayer(lift: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val liftPx = lift.roundToPx()
    layout(placeable.width, (placeable.height - liftPx).coerceAtLeast(0)) {
        placeable.placeRelative(0, -liftPx)
    }
}

private val HeroCircleButtonSize = 50.dp

private val HeroCircleIconSize = 26.dp

private val HeroCircleButtonSpacing = 12.dp

/**
 * 播放胶囊宽度 = 下方 5 个圆钮组的总宽（含间距）。
 *
 * 播放钮原先 `widthIn(min = 180dp)`，明显窄于按钮组（约 264dp）显得没对齐；
 * 这里直接按按钮组推导，改按钮尺寸时两者自动同步。
 */
private val HeroPlayCapsuleWidth =
    HeroCircleButtonSize * HeroActionItemCount + HeroCircleButtonSpacing * (HeroActionItemCount - 1)

private const val HeroActionItemCount = 5

private val HeroPlayCapsuleHorizontalPadding = 32.dp

private val HeroActionSpacing = 12.dp

private val HeroButtonRowSpacing = 12.dp

private val DetailSourcePillHeight = 36.dp

private val DetailSourcePillHorizontalPadding = 12.dp

private val DetailSourcePillIconSize = 18.dp

private val DetailSourcePillMaxTextWidth = 96.dp

/** 玻璃药丸形状：连续胶囊，与顶部按钮同一族。 */
private val ContinuousCapsule = RoundedCornerShape(percent = 50)

/**
 * TMDB 标题图形的高度。部分 logo 是多行排版，84dp 会被压得很小，
 * 这里加到 126dp（+50%），由 `ContentScale.Fit` 等比缩放在框内。
 */
private val HeroLogoHeight = 126.dp

private val HeroRatingIconSize = 14.dp

private val HeroRatingStarColor = Color(0xFFFFC107)

/** TMDB 品牌蓝（取自官方 logo 底色）。 */
private val HeroRatingTmdbColor = Color(0xFF01B4E4)

/** 豆瓣绿（取自豆瓣 logo 底色）。 */
private val HeroRatingDoubanColor = Color(0xFF2E963B)

/** 来源徽标里的单字字号。14dp 的方框能放下一个汉字。 */
private val HeroRatingBadgeTextSize = 9.sp

/** 来源徽标的圆角：约边长 1/4，视觉上接近系统图标的 squircle。 */
private val HeroRatingBadgeCorner = 3.5.dp

private val HeroDescriptionSpacing = 14.dp

private val HeroGenresSpacing = 6.dp

private const val HeroDescriptionAlpha = 0.72f

private val HeroDescriptionLineHeight = 22.sp

private const val HeroDescriptionCollapsedLines = 3

private val MetaSeparator = " · "

private const val GenreSeparator = "·"

private val TypeSeparators = Regex("[,，、/|;；]+")

@Composable
internal fun DetailTopScrim(modifier: Modifier = Modifier, alpha: Float = 1f) {
    val statusTop = with(LocalDensity.current) { WindowInsets.statusBarsIgnoringVisibility.getTop(this).toDp() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusTop + DetailTopScrimExtra)
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = DetailTopScrimAlpha * alpha.coerceIn(0f, 1f)),
                    // 用同色的 0 alpha 收尾，别用 `Color.Transparent`（透明黑会让插值偏灰）
                    1f to Color.Black.copy(alpha = 0f),
                ),
            ),
    )
}

@Composable
internal fun DetailHero(
    title: String,
    altTitle: String?,
    picture: String?,
    year: Int,
    area: String?,
    type: String?,
    note: String?,
    /** 站点自带的豆瓣评分原文（`vod_douban_score`）。 */
    doubanScore: String? = null,
    description: String?,
    collected: Boolean,
    followed: Boolean,
    onPosterPic: (String) -> Unit,
    onSeed: (Int?) -> Unit,
    onPlay: () -> Unit,
    onMusic: () -> Unit,
    onCast: () -> Unit,
    onDownload: () -> Unit,
    onCollect: () -> Unit,
    onFollow: () -> Unit,
    vm: DetailViewModel,
    rollPaused: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val circleColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = HeroCircleAlpha)
    val detail = rememberTmdbDetail(vm, title, altTitle, year)
    // 评分按 TMDB → 豆瓣 → 站点自带的优先级取，并带上来源用于画来源图标。
    val heroRating = resolveHeroRating(
        tmdbRating = detail?.rating,
        doubanScore = doubanScore,
        siteNote = note,
    )
    // 评分三档的输入与最终选中档都落一条日志：详情页「不显示评分」时，
    // 靠它能一眼分辨是「三档都空」还是「有分但没画出来」。
    LaunchedEffect(heroRating, detail?.rating, doubanScore, note) {
        AppLog.i(
            "echo-detail-rating: tmdb=" + detail?.rating +
                " douban=" + doubanScore +
                " note=" + note +
                " -> " + (heroRating?.text ?: "none") +
                "/" + (heroRating?.source?.name ?: "-"),
        )
    }
    val types = type.orEmpty()
        .split(TypeSeparators)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    // 站点分类不再拼在「地区」后面，改到下面第二行（见 genresText 的回落）。
    val metaTail = listOfNotNull(
        note?.trim().orEmpty().takeIf { it.isNotEmpty() && !isRatingNote(it) },
        year.takeIf { it > 0 }?.toString(),
        area?.takeIf { it.isNotBlank() },
    ).joinToString(MetaSeparator)
    val descriptionText = detail?.overview?.takeIf { it.isNotBlank() }
        ?: description?.takeIf { it.isNotBlank() }
    // 分类行：TMDB genres 优先；未配置/未命中 TMDB 时回落站点自带的 type 分类。
    val tmdbGenres = detail?.genres.orEmpty()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    val genresText = (if (tmdbGenres.isNotEmpty()) tmdbGenres else types).joinToString(GenreSeparator)
    var descriptionExpanded by rememberSaveable(title) { mutableStateOf(false) }
    val configuration = LocalConfiguration.current
    val imageHeight = (configuration.screenHeightDp * HERO_IMAGE_HEIGHT_RATIO)
        .dp
        .coerceIn(HeroImageMinHeight, HeroImageMaxHeight)
    val flat = flatHeroLayout(
        configuration.smallestScreenWidthDp,
        configuration.screenWidthDp,
        configuration.screenHeightDp,
    )
    val captionColor = if (flat) Color.White else heroCaptionColor()
    if (flat) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = configuration.screenHeightDp.dp)
                .clipToBounds(),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                    .padding(
                        start = HeroContentHorizontalPadding,
                        end = HeroContentHorizontalPadding,
                        bottom = HeroFlatBottomPadding,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                DetailHeroTitle(
                    vm = vm,
                    title = title,
                    altTitle = altTitle,
                    year = year,
                    widthFraction = HeroFlatLogoWidthFraction,
                    color = captionColor,
                )
                DetailHeroInfoBlock(
                    heroRating = heroRating,
                    metaTail = metaTail,
                    genresText = genresText,
                    descriptionText = descriptionText,
                    descriptionExpanded = descriptionExpanded,
                    onToggleDescription = { descriptionExpanded = !descriptionExpanded },
                    onPlay = onPlay,
                    followed = followed,
                    collected = collected,
                    onCollect = onCollect,
                    onMusic = onMusic,
                    onCast = onCast,
                    onDownload = onDownload,
                    onFollow = onFollow,
                    captionColor = captionColor,
                    flat = true,
                    modifier = Modifier
                        .padding(top = HeroInfoLayerLift + HeroTitleBottomGap)
                        .liftInfoLayer(HeroInfoLayerLift),
                )
            }
        }
        return
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(imageHeight)
                .clipToBounds(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                *DetailHeroFadeStops
                                    .map { (position, alpha) -> position to Color.White.copy(alpha = 1f - alpha) }
                                    .toTypedArray(),
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    },
            ) {
                // 采样层统一由 DetailScreen 负责（它把 pageBackdrop 挂在海报层上）。
                // 这里不要再挂自己的 layerBackdrop：重复录制同一份内容，
                // 且若把玻璃按钮也框进去会自采样递归。
                DetailHeroPoster(
                    vm = vm,
                    title = title,
                    altTitle = altTitle,
                    picture = picture,
                    year = year,
                    onImage = { image ->
                        scope.launch {
                            val seed = withContext(Dispatchers.Default) { ImagePalette.seedOf(image) }
                            onSeed(seed)
                        }
                    },
                    onBackdropPic = onPosterPic,
                    paused = rollPaused,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(
                        start = HeroContentHorizontalPadding,
                        end = HeroContentHorizontalPadding,
                        bottom = HeroLogoBottomPadding,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                DetailHeroTitle(
                    vm = vm,
                    title = title,
                    altTitle = altTitle,
                    year = year,
                    widthFraction = HeroLogoWidthFraction,
                    color = captionColor,
                )
            }
        }
        DetailHeroInfoBlock(
            heroRating = heroRating,
            metaTail = metaTail,
            genresText = genresText,
            descriptionText = descriptionText,
            descriptionExpanded = descriptionExpanded,
            onToggleDescription = { descriptionExpanded = !descriptionExpanded },
            onPlay = onPlay,
            followed = followed,
            collected = collected,
            onCollect = onCollect,
            onMusic = onMusic,
            onCast = onCast,
            onDownload = onDownload,
            onFollow = onFollow,
            captionColor = captionColor,
            modifier = Modifier
                .padding(
                    start = HeroContentHorizontalPadding,
                    end = HeroContentHorizontalPadding,
                    top = HeroContentTopPadding,
                    bottom = HeroContentBottomPadding,
                )
                .liftInfoLayer(HeroInfoLayerLift),
        )
    }
}

/**
 * 详情页顶部吸顶栏。
 *
 * 只保留**返回**与**换源**两个动作：收藏下移到播放按钮下方的操作栏（`DetailActionRow`），
 * 片源不再占一整个横向列表（`SourceSection`），改为这里的下拉面板 —— UI 复用
 * `AVBoxOptionMenu`（与设置页「默认启动页」点开的那套一致）。
 *
 * 吸顶：外层由 `DetailScreen` 的 `DetailStickyTopBar` 负责常驻与滚动进度，
 * 本函数只管内容与玻璃底。
 */
@Composable
internal fun DetailHeroTopActions(
    currentSourceName: String?,
    sourceNames: List<String>,
    onSelectSource: (Int) -> Unit,
    onSourceMenuOpen: () -> Unit,
    onBack: () -> Unit,
    fallbackColor: Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TopBarActionBox(
            iconRes = R.drawable.ic_arrow_left,
            contentDescription = stringResource(R.string.common_back),
            onClick = onBack,
            fallbackColor = fallbackColor,
        )
        Spacer(Modifier.weight(1f))
        SourceSwitchAction(
            currentSourceName = currentSourceName,
            sourceNames = sourceNames,
            onSelect = onSelectSource,
            onSourceMenuOpen = onSourceMenuOpen,
            fallbackColor = fallbackColor,
        )
    }
}

/**
 * 换源按钮：图标 + 当前源名，点开是设置页同款单选面板。
 *
 * 只有 1 个源（或无其它候选）时不弹面板，直接忽略点击 —— 避免点了出现只有一个「当前源」的空面板。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SourceSwitchAction(
    currentSourceName: String?,
    sourceNames: List<String>,
    onSelect: (Int) -> Unit,
    onSourceMenuOpen: () -> Unit,
    fallbackColor: Color,
) {
    var expanded by remember { mutableStateOf(false) }
    // 菜单锚点必须就是按钮本身：早先把 `Row(按钮)` 和 `Box(菜单)` 写成兄弟节点，
    // 外层 `Row` 会把它们当成两个子项横向排开，菜单锚点落在按钮**右侧**，
    // 弹出时正好盖住按钮。用 Box 包起来，锚点 = 按钮区域，菜单自然落在下方。
    Box {
        Row(
            modifier = Modifier
                .height(DetailSourcePillHeight)
                .glassTopBarSurface(ContinuousCapsule, fallbackColor)
                .clickable { onSourceMenuOpen(); expanded = true }
                .padding(horizontal = DetailSourcePillHorizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_detail_switch_source),
                contentDescription = stringResource(R.string.detail_switch_source),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(DetailSourcePillIconSize),
            )
            if (!currentSourceName.isNullOrEmpty()) {
                Text(
                    text = currentSourceName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .widthIn(max = DetailSourcePillMaxTextWidth),
                )
            }
        }
        AVBoxOptionMenu(
            expanded = expanded,
            options = sourceNames,
            selectedIndex = sourceNames.indexOf(currentSourceName),
            onSelect = { index ->
                expanded = false
                onSelect(index)
            },
            onDismissRequest = { expanded = false },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DetailHeroInfoBlock(
    heroRating: HeroRating?,
    metaTail: String,
    genresText: String,
    descriptionText: String?,
    descriptionExpanded: Boolean,
    onToggleDescription: () -> Unit,
    onPlay: () -> Unit,
    followed: Boolean,
    collected: Boolean,
    onCollect: () -> Unit,
    onMusic: () -> Unit,
    onCast: () -> Unit,
    onDownload: () -> Unit,
    onFollow: () -> Unit,
    captionColor: Color,
    flat: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(Motion.resizeSpring)
            .clipToBounds(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (heroRating != null || metaTail.isNotEmpty()) {
            DetailHeroRatingLine(rating = heroRating, tail = metaTail, color = captionColor)
        }
        // 顺序：属性行 → 分类（单独一行文字）→ 播放胶囊 → 图标按钮组 → 简介
        if (genresText.isNotEmpty()) {
            DetailHeroGenresLine(text = genresText, color = captionColor)
        }
        val playInteraction = remember { MutableInteractionSource() }
        // 玻璃播放按钮：原来是实心 primary 胶囊，和顶部按钮的毛玻璃语言不一致。
        // 宽度对齐下方按钮组（[HeroPlayCapsuleWidth]），视觉上左右两端与第一/最后一颗圆钮齐平。
        Box(
            modifier = Modifier
                .padding(top = HeroActionSpacing)
                .width(HeroPlayCapsuleWidth)
                .height(HeroPlayCapsuleHeight)
                .pressScale(playInteraction, PLAYER_PRESS_SCALE)
                .glassTopBarSurface(ContinuousCapsule, MaterialTheme.colorScheme.primaryContainer)
                .clickable(
                    interactionSource = playInteraction,
                    indication = null,
                    onClick = onPlay,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = HeroPlayCapsuleHorizontalPadding),
            ) {
                Image(
                    painter = painterResource(R.drawable.player_ic_play),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onPrimaryContainer),
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = stringResource(R.string.common_play),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        DetailActionRow(
            followed = followed,
            collected = collected,
            onMusic = onMusic,
            onCast = onCast,
            onDownload = onDownload,
            onCollect = onCollect,
            onFollow = onFollow,
            modifier = Modifier.padding(top = HeroButtonRowSpacing),
        )
        if (!descriptionText.isNullOrEmpty()) {
            DetailHeroDescription(
                text = descriptionText,
                expanded = descriptionExpanded,
                onToggle = onToggleDescription,
                color = captionColor,
                flat = flat,
            )
        }
    }
}

@Composable
private fun DetailHeroGenresLine(text: String, color: Color) {
    Text(
        text = text,
        // 与上方属性行同一套字重/颜色（字号比原来降一档），不使用简介的半透明弱化。
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium,
        color = color,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = HeroGenresSpacing),
    )
}

@Composable
internal fun DetailActionRow(
    followed: Boolean,
    collected: Boolean,
    onMusic: () -> Unit,
    onCast: () -> Unit,
    onDownload: () -> Unit,
    onCollect: () -> Unit,
    onFollow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(HeroCircleButtonSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeroCircleButton(
            iconRes = R.drawable.ic_detail_music_player,
            contentDescription = stringResource(R.string.detail_music_player),
            selected = false,
            onClick = onMusic,
        )
        HeroCircleButton(
            iconRes = R.drawable.ic_detail_cast,
            contentDescription = stringResource(R.string.common_cast),
            selected = false,
            onClick = onCast,
        )
        HeroCircleButton(
            iconRes = R.drawable.ic_play_cache,
            contentDescription = stringResource(R.string.offline_download_title),
            selected = false,
            onClick = onDownload,
        )
        HeroCircleButton(
            iconRes = if (collected) R.drawable.ic_tab_collect_filled else R.drawable.ic_tab_collect,
            contentDescription = stringResource(
                if (collected) R.string.detail_uncollect else R.string.detail_collect,
            ),
            selected = collected,
            onClick = onCollect,
        )
        HeroCircleButton(
            iconRes = R.drawable.ic_tab_following,
            contentDescription = stringResource(R.string.tab_following),
            selected = followed,
            onClick = onFollow,
        )
    }
}

@Composable
private fun HeroCircleButton(
    iconRes: Int,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    // 只去掉白色底板，按下仍要有反馈：圆形 ink 涟漪 + 轻微缩放。
    // clip(CircleShape) 必须在 clickable 之前，否则涟漪被裁成方的；
    // 共享一个 interactionSource，涟漪与缩放由同一次按压驱动。
    val interaction = remember { MutableInteractionSource() }
    // 收藏 / 追剧选中态：着色平滑过渡，图标本身缩放淡入切换，不再是「啪」地换一张图。
    val tint by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = Motion.colorTween,
        label = "heroActionTint",
    )
    Box(
        modifier = Modifier
            .size(HeroCircleButtonSize)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, onClick = onClick)
            .pressScale(interaction, PLAYER_PRESS_SCALE),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = iconRes,
            transitionSpec = {
                Motion.scaleFadeTransform(initialScale = 0.75f, spec = Motion.actionSpring)
            },
            contentAlignment = Alignment.Center,
            label = "heroActionIcon",
        ) { res ->
            Icon(
                painter = painterResource(res),
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(HeroCircleIconSize),
            )
        }
    }
}

@Composable
private fun DetailHeroTitle(vm: DetailViewModel, title: String, altTitle: String?, year: Int,
                            widthFraction: Float, color: Color) {
    val epoch by TmdbImages.configEpoch.collectAsState()
    LaunchedEffect(vm, title, altTitle, year, epoch) {
        vm.ensureTmdbLogo(title, altTitle, year)
    }
    val logoPath by vm.tmdbLogoPath.collectAsState()
    var waitExpired by remember(title, altTitle, year, epoch) { mutableStateOf(false) }
    LaunchedEffect(title, altTitle, year, epoch, logoPath) {
        waitExpired = false
        if (logoPath == null) {
            delay(HERO_TMDB_LOGO_TIMEOUT_MS)
            waitExpired = true
        }
    }
    val logo = logoPath
    if (logo == null) {
        if (waitExpired) DetailHeroTitleText(title, color)
    } else if (logo.isEmpty()) {
        DetailHeroTitleText(title, color)
    } else {
        val context = LocalPlatformContext.current
        val logoRequest = remember(logo, context) {
            ImageRequest.Builder(context)
                .data(TmdbImages.logoUrl(logo))
                .crossfade(true)
                .build()
        }
        Box(
            modifier = Modifier
                .fillMaxWidth(widthFraction)
                .height(HeroLogoHeight),
        ) {
            AsyncImage(
                model = logoRequest,
                contentDescription = title,
                // `ContentScale.Fit` 的第二个参数就是图片在**容器内**的对齐方式。
                // 容器尺寸由上面的 fillMaxWidth(widthFraction) + height(HeroLogoHeight)
                // 固定，图片怎么缩放都不影响容器；贴底由这里决定，与图片实际高度无关。
                //
                // 贴底而不是居中：TMDb 各片 logo 的宽高比差别很大，居中时每部片
                // 渲染出来的底边高低不一，紧贴其下的评分行/信息层基线会跟着抖。
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomCenter,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun DetailHeroTitleText(title: String, color: Color) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight(800),
        color = color,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun DetailHeroRatingLine(rating: HeroRating?, tail: String, color: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (rating != null) {
            RatingSourceBadge(source = rating.source)
            Text(
                text = rating.text,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = color,
                maxLines = 1,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        if (tail.isNotEmpty()) {
            Text(
                text = if (rating != null) MetaSeparator + tail else tail,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

/**
 * 评分来源徽标：一个圆角正方形 + 单字。
 *
 * - TMDB → 品牌蓝底 +「T」
 * - 豆瓣 → 豆瓣绿底 +「豆」
 * - 站点自带 → 琥珀黄底 +「评」
 *
 * 尺寸固定为 [HeroRatingIconSize] 的方框，三种来源切换时行高不跳。
 */
@Composable
private fun RatingSourceBadge(source: RatingSource) {
    val (background, label) = when (source) {
        RatingSource.Tmdb -> HeroRatingTmdbColor to "T"
        RatingSource.Douban -> HeroRatingDoubanColor to "豆"
        RatingSource.Site -> HeroRatingStarColor to "评"
    }
    Box(
        modifier = Modifier
            .size(HeroRatingIconSize)
            .clip(RoundedCornerShape(HeroRatingBadgeCorner))
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = HeroRatingBadgeTextSize,
            fontWeight = FontWeight.Bold,
            // 方框只有 14dp，行高压到 1 才不会把字挤出框
            lineHeight = HeroRatingBadgeTextSize,
            maxLines = 1,
        )
    }
}

@Composable
private fun DetailHeroDescription(
    text: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    color: Color,
    flat: Boolean,
) {
    val interaction = remember { MutableInteractionSource() }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = HeroDescriptionLineHeight),
        color = color.copy(alpha = HeroDescriptionAlpha),
        textAlign = if (flat) TextAlign.Center else TextAlign.Start,
        maxLines = if (expanded) Int.MAX_VALUE else HeroDescriptionCollapsedLines,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth(if (flat) HeroFlatDescriptionWidthFraction else 1f)
            .padding(top = HeroDescriptionSpacing)
            // 保留点击展开，但不给涟漪/按压底色：点击态不可见。
            .clickable(interactionSource = interaction, indication = null, onClick = onToggle),
    )
}

@Composable
private fun heroCaptionColor(): Color =
    if (AppThemeState.isDark(isSystemInDarkTheme())) {
        Color.White
    } else {
        Color.Black
    }

@Composable
internal fun DetailHeroPoster(
    vm: DetailViewModel,
    title: String,
    altTitle: String?,
    picture: String?,
    year: Int,
    onImage: (Image) -> Unit,
    onBackdropPic: (String) -> Unit,
    paused: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val epoch by TmdbImages.configEpoch.collectAsState()
    val posterStyleCode by vm.tmdbPosterStyleCode.collectAsState()
    val style = remember(posterStyleCode) { TmdbPosterStyle.of(posterStyleCode) }
    val configuration = LocalConfiguration.current
    val wide = configuration.screenWidthDp > configuration.screenHeightDp
    val sizes = rememberHeroImageSizes()
    val tmdbActive = TmdbImages.isActive()
    val source = heroImageSource(style, wide, tmdbActive)
    val heroKey = remember(title, altTitle, year, epoch) { listOf<Any?>(title, altTitle, year, epoch) }
    LaunchedEffect(vm, source, title, altTitle, year, epoch) {
        vm.ensureTmdbPosterPath(title, altTitle, year)
        when (source) {
            HeroImageSource.POSTER -> vm.ensureTmdbHeroImages(title, altTitle, year)
            HeroImageSource.BACKDROP -> vm.ensureTmdbHeroBackdrops(title, altTitle, year)
            HeroImageSource.NONE -> Unit
        }
    }
    val posterState by vm.tmdbHeroImages.collectAsState()
    val backdropState by vm.tmdbHeroBackdrops.collectAsState()
    val posterPathState by vm.tmdbPosterPath.collectAsState()
    val images = when (source) {
        HeroImageSource.POSTER -> posterState?.takeIf { it.key == heroKey }?.paths
        HeroImageSource.BACKDROP -> backdropState?.takeIf { it.key == heroKey }?.paths
        HeroImageSource.NONE -> null
    }
    val urls = remember(images, source, sizes) { heroUrls(images, source, sizes) }
    // 海报清晰度排查用：区分「源站小图」「TMDB 尺寸取小了」「1.2s 超时回落到站点图」三种成因。
    // 前缀 echo-detail-hero 命中 AppLog 落盘白名单（echo-detail）。
    LaunchedEffect(heroKey, source, urls.size, wide, tmdbActive) {
        AppLog.i(
            "echo-detail-hero: kind=poster source=" + source +
                " wide=" + wide +
                " tmdbActive=" + tmdbActive +
                " style=" + style +
                " urls=" + urls.size +
                " first=" + urls.firstOrNull().orEmpty() +
                " posterSize=" + sizes.poster +
                " backdropSize=" + sizes.backdrop +
                " pic=" + picture.orEmpty(),
        )
    }
    if (urls.isEmpty()) {
        // `posterPathState` 是针对「当前 heroKey」解析出来的海报路径状态。
        // 为 null = 这一轮还没开始解析；非 null 且 path 为 "" = 解析完成但 TMDb 没给图。
        // 只有前者才算「还在解析」，后者必须立刻回落站点图，否则每次重进详情页
        // 都会先吃一个海报区 loading（这正是「重复打开仍看到海报 loading」的成因）。
        val state = posterPathState
        val pathReady = state != null && state.key == heroKey
        val fixedPath = if (tmdbActive) state?.takeIf { pathReady }?.path else ""
        val resolving = if (!tmdbActive) {
            false
        } else {
            !pathReady || (source != HeroImageSource.NONE && images == null)
        }
        var waitExpired by remember(title, year, epoch) { mutableStateOf(false) }
        LaunchedEffect(title, year, epoch, resolving) {
            waitExpired = false
            if (resolving) {
                delay(HERO_TMDB_LOADING_TIMEOUT_MS)
                waitExpired = true
            }
        }
        val fixedUrl = fixedPath?.takeIf { it.isNotEmpty() }?.let { tmdbUrlOf(it, sizes.poster) }
        LaunchedEffect(fixedUrl, picture) {
            val url = fixedUrl ?: picture
            if (!url.isNullOrEmpty()) onBackdropPic(url)
        }
        if (resolving && !waitExpired) {
            DetailHeroPosterLoading(modifier)
            return
        }
        // 走到这里 = TMDB 没给出多图，回落站点图（fixedUrl 为空时即站点原图）
        LaunchedEffect(fixedUrl, picture, waitExpired) {
            AppLog.i(
                "echo-detail-hero: kind=poster fallback" +
                    " fixedUrl=" + fixedUrl.orEmpty() +
                    " picture=" + picture.orEmpty() +
                    " waitExpired=" + waitExpired +
                    " posterSize=" + sizes.poster,
            )
        }
        VodPoster(
            name = title,
            pic = picture,
            size = sizes.poster,
            year = year,
            altName = altTitle,
            tmdbPath = fixedPath,
            modifier = modifier,
            onImage = onImage,
        )
        return
    }
    val seedIndex = remember(title, urls) {
        if (style == TmdbPosterStyle.Random) Random.nextInt(urls.size) else 0
    }
    var index by remember(title, urls) { mutableIntStateOf(seedIndex) }
    val reducedMotion = rememberReducedMotion()
    if (style == TmdbPosterStyle.Roll && urls.size > 1 && !paused && !reducedMotion) {
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(lifecycleOwner, urls) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(HERO_ROLL_INTERVAL_MS)
                    index = (index + 1) % urls.size
                }
            }
        }
    }
    val context = LocalPlatformContext.current
    LaunchedEffect(index, urls) {
        if (urls.size > 1) {
            val request = ImageRequest.Builder(context).data(urls[(index + 1) % urls.size]).build()
            SingletonImageLoader.get(context).enqueue(request)
        }
    }
    LaunchedEffect(urls) { onBackdropPic(urls[seedIndex]) }
    var seedSent by remember(title, urls) { mutableStateOf(false) }
    AnimatedContent(
        targetState = urls[index],
        transitionSpec = {
            (slideInHorizontally(tween(HERO_ROLL_ANIM_MS, easing = Motion.standardEasing)) { it } +
                fadeIn(tween(HERO_ROLL_ANIM_MS, easing = Motion.standardEasing)))
                .togetherWith(
                    slideOutHorizontally(tween(HERO_ROLL_ANIM_MS, easing = Motion.standardEasing)) { -it } +
                        fadeOut(tween(HERO_ROLL_ANIM_MS, easing = Motion.standardEasing)),
                )
        },
        label = "heroPosterRoll",
        modifier = modifier,
    ) { targetUrl ->
        VodPoster(
            name = title,
            pic = targetUrl,
            size = PosterSize.LARGE,
            resolveTmdb = false,
            modifier = Modifier.fillMaxSize(),
            onImage = { image ->
                if (!seedSent) {
                    seedSent = true
                    onImage(image)
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DetailHeroPosterLoading(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        ContainedLoadingIndicator(Modifier.size(64.dp))
    }
}

private enum class HeroImageSource { NONE, POSTER, BACKDROP }

private fun heroImageSource(style: TmdbPosterStyle, wide: Boolean, active: Boolean): HeroImageSource = when {
    !active -> HeroImageSource.NONE
    wide -> HeroImageSource.BACKDROP
    style == TmdbPosterStyle.Random || style == TmdbPosterStyle.Roll -> HeroImageSource.POSTER
    else -> HeroImageSource.NONE
}

private fun heroUrls(images: List<String>?, source: HeroImageSource, sizes: HeroImageSizes): List<String> =
    images.orEmpty().map {
        tmdbUrlOf(it, if (source == HeroImageSource.BACKDROP) sizes.backdrop else sizes.poster)
    }
