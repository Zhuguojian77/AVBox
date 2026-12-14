@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.zpro.avbox.ui

import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zpro.avbox.R
import com.zpro.avbox.bean.Movie
import com.zpro.avbox.util.SearchSettingsState
import com.zpro.avbox.ui.components.AVBoxIconAction
import com.zpro.avbox.ui.components.ClearFocusOnImeDismiss
import com.zpro.avbox.ui.components.LocalDialogBackdrop
import com.zpro.avbox.ui.components.PressableCard
import com.zpro.avbox.ui.components.VodPoster
import com.zpro.avbox.ui.components.clearFocusOnDrag
import com.zpro.avbox.ui.components.frostedSurface
import com.zpro.avbox.ui.components.glassSurface
import com.zpro.avbox.ui.components.rememberPopupBackdrop
import com.zpro.avbox.ui.WindowSize
import com.zpro.avbox.ui.theme.ContinuousMenuContainer
import com.zpro.avbox.ui.theme.ContinuousMenuItem
import com.zpro.avbox.ui.theme.cardContainer

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HistoryChip(
    word: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        // 半透明白底标签；字重取 Normal（400），正好落在 Light 与 Medium 之间，行高沿用 labelLarge。
        color = Color.White.copy(alpha = 0.67f),
    ) {
        Text(
            text = word,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Normal,
            color = Color(0xFF1F1F1F),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

internal fun hideIme(activity: android.app.Activity?) {
    if (activity == null) return
    val view = activity.window?.currentFocus ?: return
    val imm = activity.getSystemService(InputMethodManager::class.java)
    imm?.hideSoftInputFromWindow(view.windowToken, 0)
}

@Composable
internal fun LayoutSwitchAction(
    selected: SearchSettingsState.SearchLayout,
    onSelect: (SearchSettingsState.SearchLayout) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        // 与首页订阅源弹窗搜索栏尾随按钮同款：无底色图标按钮，保留点击态。
        AVBoxIconAction(
            painter = painterResource(R.drawable.ic_more_vert),
            contentDescription = stringResource(R.string.search_options),
            onClick = { expanded = true },
        )
        val popupBackdrop = rememberPopupBackdrop(LocalDialogBackdrop.current)
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.frostedSurface(
                backdrop = popupBackdrop,
                shape = ContinuousMenuContainer,
                fallbackColor = MaterialTheme.colorScheme.surfaceContainer,
            ),
            shape = ContinuousMenuContainer,
            containerColor = Color.Transparent,
            shadowElevation = 4.dp,
        ) {
            popupBackdrop?.popupView = LocalView.current
            Column(
                modifier = Modifier
                    .width(156.dp)
                    .padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                LayoutSwitchCard(
                    label = stringResource(R.string.search_result_layout_horizontal),
                    selected = selected == SearchSettingsState.SearchLayout.Horizontal,
                    onClick = {
                        expanded = false
                        onSelect(SearchSettingsState.SearchLayout.Horizontal)
                    },
                )
                LayoutSwitchCard(
                    label = stringResource(R.string.search_result_layout_vertical),
                    selected = selected == SearchSettingsState.SearchLayout.Vertical,
                    onClick = {
                        expanded = false
                        onSelect(SearchSettingsState.SearchLayout.Vertical)
                    },
                )
            }
        }
    }
}

@Composable
internal fun LayoutSwitchCard(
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
                modifier = Modifier.weight(1f),
            )
            if (selected) {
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

internal val SearchRailWidth = 140.dp

/** 列表视图右侧网格的列数上限（卡片按等分宽度铺，宽屏也不无限变宽）。 */
private const val SearchRowMaxColumns = 3

private val SearchRailFilterHeight = 44.dp

@Composable
internal fun RailResults(
    hits: List<SearchViewModel.SourceResult>,
    running: Boolean,
    selectedSource: String?,
    onSelectSource: (String?) -> Unit,
    topPad: Dp,
    railState: LazyListState,
    listState: LazyListState,
    onCardClick: (Movie.Video) -> Unit,
    onCardLongClick: (Movie.Video) -> Unit,
) {
    val rows = remember(hits, selectedSource) {
        hits
            .filter { selectedSource == null || it.sourceKey == selectedSource }
            .flatMap { result -> result.videos.map { result.sourceName to it } }
    }

    var siteQuery by rememberSaveable { mutableStateOf("") }
    val visibleSites = remember(hits, siteQuery) {
        val keyword = siteQuery.trim()
        if (keyword.isEmpty()) {
            hits
        } else {
            hits.filter { it.sourceName.contains(keyword, ignoreCase = true) }
        }
    }

    LaunchedEffect(selectedSource) {
        if (rows.isNotEmpty()) listState.scrollToItem(0)
    }

    val focusManager = LocalFocusManager.current

    Row(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = railState,
            modifier = Modifier
                .width(SearchRailWidth)
                .clearFocusOnDrag(focusManager),
            contentPadding = PaddingValues(start = 12.dp, end = 8.dp, top = topPad + 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "rail_filter") {
                RailSiteFilterField(
                    query = siteQuery,
                    onQueryChange = { siteQuery = it },
                )
            }
            item(key = "rail_all") {
                SearchRailItem(
                    name = stringResource(R.string.common_all),
                    selected = selectedSource == null,
                    onClick = { onSelectSource(null) },
                    iconRes = R.drawable.ic_apps,
                )
            }
            items(visibleSites, key = { "rail_${it.sourceKey}" }) { result ->
                SearchRailItem(
                    name = result.sourceName,
                    selected = selectedSource == result.sourceKey,
                    onClick = { onSelectSource(result.sourceKey) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        // 不再画竖分隔线：左栏与右栏靠各自的圆角卡片自然分开，
        // 中间那条线在一片卡片底上只是噪音（用户要求去掉）。
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .clearFocusOnDrag(focusManager),
        ) {
            // 左右内边距与卡片之间的横向间距取同一个值：上下间距由 LazyColumn 的
            // verticalArrangement 承担，三处相等才不会出现「横向比纵向松」。
            val cardSpacing = 8.dp
            val columns = WindowSize.rowColumns(
                availableWidthDp = (maxWidth - cardSpacing * (SearchRowMaxColumns + 1)).value.toInt(),
                maxColumns = SearchRowMaxColumns,
            )
            val pageRows = remember(rows, columns) { rows.chunked(columns) }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = cardSpacing,
                    end = cardSpacing,
                    top = topPad + cardSpacing,
                    bottom = cardSpacing,
                ),
                verticalArrangement = Arrangement.spacedBy(cardSpacing),
            ) {
                if (running) {
                    item(key = "rail_progress") {
                        LinearWavyProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                        )
                    }
                }
                items(
                    pageRows,
                    key = { chunk ->
                        chunk.joinToString("|") { "${it.second.sourceKey.orEmpty()}:${it.second.id.orEmpty()}" }
                    },
                ) { chunk ->
                    Row(horizontalArrangement = Arrangement.spacedBy(cardSpacing)) {
                        chunk.forEach { (siteName, video) ->
                            SearchResultRow(
                                video = video,
                                siteName = siteName.takeIf { selectedSource == null },
                                onClick = { onCardClick(video) },
                                onLongClick = { onCardLongClick(video) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(columns - chunk.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
                if (rows.isEmpty() && !running) {
                    item(key = "rail_empty") {
                        Text(
                            text = stringResource(R.string.search_site_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RailSiteFilterField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var fieldFocused by remember { mutableStateOf(false) }
    ClearFocusOnImeDismiss(focusManager, fieldFocused)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(SearchRailFilterHeight)
            .glassSurface(RoundedCornerShape(16.dp), MaterialTheme.colorScheme.cardContainer, pressEffect = false)
            .clip(RoundedCornerShape(16.dp))
            .clickable { focusRequester.requestFocus() },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_filter_alt),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester)
                    .onFocusChanged { fieldFocused = it.isFocused },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.search_site_filter_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
            if (query.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.common_clear),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onQueryChange("") }
                        .padding(2.dp)
                        .size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun SearchRailItem(
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
    iconRes: Int? = null,
    modifier: Modifier = Modifier,
) {
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceBright,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (iconRes != null) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val SearchResultRowPadding = 8.dp

private val SearchResultPosterWidth = 66.dp

/** 封面高 = 宽 × 3/2（2:3 海报比例）。行高也用它钉死，原因见 [SearchResultRow]。 */
private val SearchResultPosterHeight = 99.dp

private val SearchResultPosterShape = RoundedCornerShape(10.dp)

private val SearchResultTextGap = 10.dp

@Composable
internal fun SearchResultRow(
    video: Movie.Video,
    siteName: String?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PressableCard(
        onClick = onClick,
        onLongClick = onLongClick,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.cardContainer)
                // 卡内留白压到 8dp：卡片本身已经很矮，内边距一大就只剩两条缝。
                // 封面因此不再顶到卡边，与右侧文字处在同一内缩边界上。
                .padding(SearchResultRowPadding)
                // ⚠️ 行高必须显式钉死：卡片躺在 LazyColumn 里，纵向约束是无限高，
                // 只靠封面 aspectRatio 撑的话，右列 fillMaxHeight / weight 全都失效，
                // 分类标签会停在 meta 后面而不是贴到封面底边。
                .height(SearchResultPosterHeight),
            // 顶部对齐：文字列跟着封面顶边起排，不再垂直居中（居中会让首行低于封面）。
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .width(SearchResultPosterWidth)
                    .fillMaxHeight()
                    .clip(SearchResultPosterShape),
            ) {
                VodPoster(
                    name = video.name,
                    pic = video.pic,
                    year = video.year,
                    sourceKey = video.sourceKey,
                    tmdbCacheOnly = true,
                    altName = video.en,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    // 与封面等高（列高已由上面的 height 钉死），分类标签才不会浮在文字中途。
                    .fillMaxHeight()
                    .padding(start = SearchResultTextGap),
            ) {
                Text(
                    text = video.name ?: "",
                    // titleSmall 默认 14sp 偏小，卡片里它是主信息，提到 15sp 与下方 13sp 拉开层次。
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!video.note.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = video.note.orEmpty(),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val meta = searchMetaText(video)
                if (meta.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (siteName != null) {
                    // 分类（站点名）= 文字列最下边靠右的标签，宽度随文字走、不设上限，
                    // 太长时由外层列宽兜住并省略。
                    // 这里不压在海报上，所以用主题色标签底而不是半透明黑，深浅主题都能自适应。
                    Text(
                        text = siteName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.End)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

internal fun searchMetaText(video: Movie.Video): String = listOfNotNull(
    video.year.takeIf { it > 0 }?.toString(),
    video.area?.takeIf { it.isNotBlank() },
    video.type?.takeIf { it.isNotBlank() },
).joinToString(" · ")
