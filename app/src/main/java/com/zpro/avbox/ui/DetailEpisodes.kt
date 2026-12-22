package com.zpro.avbox.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.zpro.avbox.R
import com.zpro.avbox.bean.TmdbEpisode
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.data.EpisodeMatcher
import com.zpro.avbox.ui.components.AVBoxOptionSheet
import com.zpro.avbox.ui.components.CacheBadge
import com.zpro.avbox.ui.components.PosterSize
import com.zpro.avbox.ui.components.VodPoster
import com.zpro.avbox.util.TmdbImages

/** 剧集封面卡片宽度（已缩到 180dp）。 */
private val EpisodeThumbWidth = 180.dp


@Composable
internal fun EpisodeRow(
    vm: DetailViewModel,
    info: VodInfo,
    episodes: List<VodInfo.VodSeries>,
    playIndex: Int,
    currentFlag: String?,
    /** 已缓存集的**集名**集合（倒序/跨线路都可靠，不能用下标）。 */
    cachedNames: Set<String> = emptySet(),
    /** 点「全部」：交给 Activity 的统一入口，容器存在时直接在容器上打开面板。 */
    onOpenAll: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
    ) {
        val listState = rememberLazyListState()
        var showFlagSheet by remember { mutableStateOf(false) }
        // 剧集名净化：默认开启，点一下复原成站点原名（再点恢复净化）。
        // 注意它只改**展示**，不动 seriesMap，也不回写已下载的剧名。
        val cleanNameEnabled by vm.cleanEpisodeName.collectAsState()
        val cleanEpoch by vm.cleanEpoch.collectAsState()
        // 线路列表用 `lineFlagsInDisplayOrder`（= seriesFlags 优先，再用 seriesMap.keys 补齐），
        // 而不是只看 `seriesFlags`：两者可能不一致 —— `fromVideo` 构建时若某条线路的播放地址
        // 为空会被跳过，只留在 seriesMap 里的线路就进不了 seriesFlags，面板上直接看不到。
        // 真机表现：站点给了 8 条线路，面板里只列出当前 1 条。
        val flagNames = remember(info.seriesFlags, info.seriesMap) {
            EpisodeMatcher.lineFlagsInDisplayOrder(info)
        }
        var prevReverseSort by remember { mutableStateOf(info.reverseSort) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 线路选择顶替原「选集」标题：显示当前线路名，点击用订阅源同款单选面板切换。
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showFlagSheet = true }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = currentFlag ?: stringResource(R.string.detail_line),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 160.dp),
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_down),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
            // 线路按钮按内容宽度，弹性间隔把「净化 / 倒序 / 全部」顶到右侧。
            Spacer(Modifier.weight(1f))
            PillAction(
                iconRes = R.drawable.ic_episode_name_clean,
                text = stringResource(R.string.detail_episode_clean),
                selected = cleanNameEnabled,
                onClick = { vm.toggleCleanEpisodeName() },
            )
            Spacer(Modifier.width(2.dp))
            PillAction(
                iconRes = if (info.reverseSort) {
                    R.drawable.ic_episode_order_asc
                } else {
                    R.drawable.ic_episode_reverse
                },
                text = stringResource(if (info.reverseSort) R.string.detail_order_asc else R.string.detail_order_desc),
                onClick = { vm.toggleReverse() },
            )
            Spacer(Modifier.width(2.dp))
            PillAction(
                iconRes = R.drawable.ic_episode_grid_all,
                text = stringResource(R.string.common_all),
                // 走 Activity 的统一入口（容器在就直接在容器上开），
                // 避免只置 VM 状态靠命令通道转发导致「偶发点了没反应」。
                onClick = onOpenAll,
            )
        }
        val seasonHint = remember(info.name, currentFlag) {
            vm.seasonHintFor(info.name, currentFlag)
        }
        // 倒序只影响展示：`episodes` 本身（= seriesMap）恒为源站顺序，
        // 这样 playIndex 与「哪一集」的对应关系不受排序开关影响。
        //
        // ⚠️ 净化版本号参与 remember key，并且**必须 `toList()` 造出新实例**：
        // 非倒序时 `asReversed()` 之外的路径会返回同一个 List 引用，LazyRow 比对后
        // 判定 unchanged，item 内容块不再求值 —— 卡片名就停在旧开关的结果上
        //（真机表现：点「净化」胶囊，剧名不刷新，退出重进才对）。
        val displayEpisodes = remember(episodes, info.reverseSort, cleanEpoch) {
            (if (info.reverseSort) episodes.asReversed() else episodes).toList()
        }
        // 净化歧义数字（裸 720/480/576）要结合同一线路的上下集名判断。
        val episodeNames = remember(episodes) { episodes.map { it.name } }
        val episodeNumbers = remember(displayEpisodes) {
            displayEpisodes.map { EpisodeMatcher.extractEpisodeNumber(it.name) }
        }
        val episodeMeta = rememberEpisodeMeta(
            vm,
            info.name,
            info.en,
            info.year,
            displayEpisodes.size,
            seasonHint,
            episodeNumbers,
            info.reverseSort,
        )
        // 无剧照时铺「当前海报」：与 Hero 同一份 TMDB 海报缓存，未命中再回落站点 pic。
        val epoch by TmdbImages.configEpoch.collectAsState()
        LaunchedEffect(vm, info.name, info.en, info.year, epoch) {
            vm.ensureTmdbPosterPath(info.name, info.en, info.year)
        }
        val posterState by vm.tmdbPosterPath.collectAsState()
        val posterKey = remember(info.name, info.en, info.year, epoch) {
            listOf<Any?>(info.name, info.en, info.year, epoch)
        }
        val posterTmdbPath = posterState?.takeIf { it.key == posterKey }?.path.orEmpty()
        LaunchedEffect(playIndex, currentFlag, displayEpisodes.size, info.reverseSort) {
            if (displayEpisodes.isEmpty()) return@LaunchedEffect
            val reverseChanged = info.reverseSort != prevReverseSort
            prevReverseSort = info.reverseSort
            if (reverseChanged) {
                listState.scrollToItem(0)
            } else if (playIndex >= 0) {
                // 点击用的是源站下标，滚动位置要换算到展示列表里的位置。
                val position = if (info.reverseSort) {
                    (displayEpisodes.size - 1) - playIndex
                } else {
                    playIndex
                }
                listState.scrollToItem(position.coerceIn(0, displayEpisodes.size - 1))
            }
        }
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(displayEpisodes) { position, ep ->
                // 展示位置 → 源站集号：倒序时恰好是镜像关系。
                val sourceIndex = if (info.reverseSort) {
                    displayEpisodes.size - 1 - position
                } else {
                    position
                }
                // 统一走封面卡片：没有 TMDB 剧照时铺当前海报，
                // 不再回落成「按钮」样式的纯文字卡片。
                EpisodeCard(
                    // 展示名走净化（未开开关时原样返回）；缓存标识见下面 cached 的说明。
                    name = vm.displayEpisodeName(ep.name, episodeNames, sourceIndex) ?: (sourceIndex + 1).toString(),
                    episodeNumber = episodeNumbers.getOrNull(position)?.takeIf { it > 0 } ?: (sourceIndex + 1),
                    episode = episodeMeta?.getOrNull(position),
                    posterName = info.name,
                    posterPic = info.pic,
                    posterYear = info.year,
                    posterAltName = info.en,
                    posterTmdbPath = posterTmdbPath,
                    // 缓存标识按集名判断：`cachedNames` 是下载时另存的**源站原名**，不受净化影响。
                    cached = ep.name != null && ep.name in cachedNames,
                    selected = sourceIndex == playIndex,
                    onClick = { vm.onEpisodeClick(sourceIndex) },
                )
            }
        }
        if (showFlagSheet) {
            AVBoxOptionSheet(
                onDismissRequest = { showFlagSheet = false },
                title = stringResource(R.string.detail_line),
                options = flagNames,
                selected = currentFlag,
                onSelect = { vm.onFlagClick(it) },
            )
        }
    }
}

@Composable
private fun rememberEpisodeMeta(
    vm: DetailViewModel,
    name: String?,
    altName: String?,
    year: Int,
    episodeCount: Int,
    seasonHint: Int?,
    episodeNumbers: List<Int>,
    reversed: Boolean,
): List<TmdbEpisode>? {
    val enabled = !name.isNullOrBlank() && episodeCount > 0
    // `episodeNumbers` 传进来时已是**展示顺序**：TMDB 匹配需要源站顺序，所以要还原回去。
    val sourceOrder = remember(episodeNumbers, reversed) {
        if (reversed) episodeNumbers.asReversed() else episodeNumbers
    }
    val epoch by TmdbImages.configEpoch.collectAsState()
    LaunchedEffect(vm, name, altName, year, episodeCount, seasonHint, sourceOrder, epoch) {
        vm.ensureTmdbEpisodeMeta(name, altName, year, episodeCount, seasonHint, sourceOrder)
    }
    val meta by vm.tmdbEpisodeMeta.collectAsState()
    if (!enabled) return null
    // VM 返回的 meta 是源站顺序，展示时按倒序状态对齐。
    return if (reversed) meta?.asReversed() else meta
}

@Composable
private fun EpisodeCard(
    name: String,
    episodeNumber: Int,
    episode: TmdbEpisode?,
    posterName: String?,
    posterPic: String?,
    posterYear: Int,
    posterAltName: String?,
    posterTmdbPath: String,
    cached: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val stillPath = episode?.stillPath.orEmpty()
    // ⚠️ 剧集名**只用站点/净化后的名字**，不取 TMDB 的集名：
    // TMDB 的 `name` 常常是「第 1 集」「Episode 1」这类通用文案，或与该线路的实际集号
    // 不一致（多季合并、特典偏移），显示出来反而对不上用户点的那一集。
    // TMDB 在这里只贡献**剧照**（`stillPath`）。
    val title = name
    Column(
        modifier = Modifier
            .width(EpisodeThumbWidth)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(detailCardColor())
                .then(
                    if (selected) {
                        Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (stillPath.isNotEmpty()) {
                AsyncImage(
                    model = TmdbImages.stillUrl(stillPath),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                // 没有 TMDB 剧照：直接铺当前海报（TMDB 海报优先，回落站点 pic / 生成兜底）。
                VodPoster(
                    name = posterName,
                    pic = posterPic,
                    size = PosterSize.THUMB,
                    year = posterYear,
                    altName = posterAltName,
                    tmdbPath = posterTmdbPath.takeIf { it.isNotEmpty() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Text(
                text = episodeNumber.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 7.dp, vertical = 1.dp),
            )
            // 缓存标识：与选集面板同一份数据源，两条入口看到的信息一致。
            if (cached) {
                CacheBadge(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp),
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            // 字重由 Medium(500) 降到 Normal(400)。
            fontWeight = FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
        )
    }
}

@Composable
private fun PillAction(
    iconRes: Int,
    text: String,
    onClick: () -> Unit,
    /** 开关型胶囊：true = 已开启（用主题色强调），普通动作恒 false。 */
    selected: Boolean = false,
) {
    val tint = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Normal,
            color = tint,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

