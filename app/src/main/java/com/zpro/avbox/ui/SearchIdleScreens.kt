@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.zpro.avbox.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.ui.components.AVBoxIconAction
import com.zpro.avbox.ui.components.IconActionIconEdgeOffset
import com.zpro.avbox.ui.components.IconActionTouchSize
import com.zpro.avbox.ui.components.clearFocusOnDrag
import com.zpro.avbox.ui.settings.UiSettingsState

// 与顶栏左侧返回按钮的左边缘对齐，而不是与搜索框对齐：
// 4(导航槽内缩) + 12(页面留白) = 16，正好等于返回按钮图形的左边界。
// 右侧保持同样的 16，但图标按钮没有底色，视觉边缘是图标本身，
// 所以再用 IconActionIconEdgeOffset 把点击区向外偏移半个差值，让图标右缘也落在 16dp 处。
internal val SearchContentStartInset = 16.dp

internal val SearchContentEndInset = 16.dp

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun SearchIdleContent(
    history: List<String>,
    hotSearch: List<String>,
    suggest: List<String>,
    query: String,
    topPad: Dp,
    onSearch: (String) -> Unit,
    onClearHistory: () -> Unit,
    onRemoveHistory: (String) -> Unit,
) {
    val incognito = UiSettingsState.config.incognito
    // 热搜隐藏状态持久化到本地设置：以前用 rememberSaveable，退出页面/杀进程就复位成「显示」。
    val hotListHidden = UiSettingsState.config.searchHotHidden
    val hotListVisible = !hotListHidden
    val focusManager = LocalFocusManager.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .clearFocusOnDrag(focusManager),
    ) {
        Spacer(Modifier.height(topPad - 20.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = SearchContentStartInset, end = SearchContentEndInset, top = 32.dp, bottom = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.search_history),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                AVBoxIconAction(
                    painter = painterResource(R.drawable.ic_delete),
                    contentDescription = stringResource(R.string.search_history_clear),
                    onClick = onClearHistory,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.offset(x = IconActionIconEdgeOffset),
                )
            }
            if (incognito) {
                Text(
                    text = stringResource(R.string.search_incognito),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                )
            } else {
                AnimatedContent(
                    targetState = history,
                    contentKey = { it.isEmpty() },
                    transitionSpec = {
                        (
                            fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) togetherWith
                                fadeOut(animationSpec = spring(stiffness = Spring.StiffnessMediumLow))
                            ).using(SizeTransform(clip = false))
                    },
                    label = "searchHistory",
                ) { list ->
                    if (list.isEmpty()) {
                        Text(
                            text = stringResource(R.string.search_history_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                        )
                    } else {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            list.forEach { word ->
                                HistoryChip(
                                    word = word,
                                    onClick = { onSearch(word) },
                                    onLongClick = { onRemoveHistory(word) },
                                )
                            }
                        }
                    }
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = SearchContentStartInset, end = SearchContentEndInset, top = 12.dp, bottom = 12.dp),
        ) {
            val suggestTitle = if (query.isBlank()) {
                stringResource(R.string.search_hot_rank)
            } else {
                stringResource(R.string.search_suggest)
            }
            Row(
                // 固定最小高度与图标按钮点击区一致：输入文字后右侧隐藏按钮消失时行高不变，
                // 下方建议内容不会突然往上跳。
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = IconActionTouchSize),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = suggestTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (query.isBlank() && hotSearch.isNotEmpty()) {
                    AVBoxIconAction(
                        painter = rememberVectorPainter(
                            if (hotListVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        ),
                        contentDescription = stringResource(
                            if (hotListVisible) R.string.search_hot_hide else R.string.search_hot_show,
                        ),
                        onClick = { UiSettingsState.searchHotHidden = !hotListHidden },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.offset(x = IconActionIconEdgeOffset),
                    )
                }
            }
            AnimatedVisibility(visible = query.isNotBlank() || hotListVisible) {
                AnimatedContent(
                    targetState = suggest,
                    contentKey = { it.isEmpty() },
                    transitionSpec = {
                        (
                            fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) togetherWith
                                fadeOut(animationSpec = spring(stiffness = Spring.StiffnessMediumLow))
                            ).using(SizeTransform(clip = false))
                    },
                    label = "searchSuggest",
                ) { list ->
                    if (list.isNotEmpty()) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            list.forEach { word ->
                                HistoryChip(word = word, onClick = { onSearch(word) }, onLongClick = {})
                            }
                        }
                    } else if (hotSearch.isEmpty()) {
                        Text(
                            text = stringResource(R.string.search_hot_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                        )
                    } else {
                        Column(modifier = Modifier.padding(top = 8.dp)) {
                            hotSearch.chunked(2).forEachIndexed { rowIdx, pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    pair.forEachIndexed { colIdx, title ->
                                        val rank = rowIdx * 2 + colIdx + 1
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { onSearch(title) }
                                                .padding(horizontal = 8.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = rank.toString(),
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Light,
                                                color = if (rank <= 3) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.width(20.dp),
                                            )
                                            Text(
                                                text = title,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(start = 10.dp),
                                            )
                                        }
                                    }
                                    if (pair.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
