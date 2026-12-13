@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.zpro.avbox.ui.page

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zpro.avbox.R
import com.zpro.avbox.ui.WindowSize
import com.zpro.avbox.ui.components.LoadState
import com.zpro.avbox.ui.components.LoadStateBox
import kotlinx.coroutines.delay

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OfflineTab(
    vm: OfflineViewModel,
    listState: LazyGridState,
    editMode: Boolean,
    selected: Set<String>,
    onToggleSelected: (String) -> Unit,
    onRequestDelete: (OfflineCard) -> Unit,
    onOpenGroup: (OfflineCard) -> Unit,
    /** 分段控件：内容态作为网格首项一起滚，加载/空态常驻在顶部。 */
    header: @Composable (Modifier) -> Unit,
    navStart: Dp,
    navBottom: Dp,
) {
    val cards by vm.cards.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val placementAnim by vm.placementAnim.collectAsStateWithLifecycle()
    val nowMs = rememberMinuteTick()

    LaunchedEffect(cards) {
        vm.pruneSelection(cards.map { it.group.groupKey }.toSet())
    }

    when {
        loading -> Column(modifier = Modifier.fillMaxSize()) {
            header(segmentHeaderInset(navStart))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(bottom = navBottom),
                contentAlignment = Alignment.Center,
            ) {
                ContainedLoadingIndicator(Modifier.size(64.dp))
            }
        }

        else -> AnimatedContent(
            targetState = cards,
            contentKey = { it.isEmpty() },
            transitionSpec = {
                fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) togetherWith
                    fadeOut(animationSpec = spring(stiffness = Spring.StiffnessMediumLow))
            },
            label = "offlineContent",
        ) { content ->
            if (content.isEmpty()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    header(segmentHeaderInset(navStart))
                    LoadStateBox(
                        state = LoadState.Empty,
                        emptyText = stringResource(R.string.offline_empty),
                        errorText = "",
                        retryText = "",
                        emptyIconRes = R.drawable.ic_empty_record,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(bottom = navBottom),
                    )
                }
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val columns = WindowSize.rowColumns((maxWidth - 32.dp - navStart).value.toInt(), 3)
                    LazyVerticalGrid(
                        state = listState,
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp + navStart,
                            end = 16.dp,
                            bottom = 8.dp + navBottom,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // 分段控件是首项 ⇒ 整页一起滚（顶栏下的 topPad 由它自己补）。
                        item(key = "recordsSegment", span = { GridItemSpan(maxLineSpan) }) {
                            header(Modifier.fillMaxWidth())
                        }
                        items(content, key = { it.group.groupKey }) { card ->
                            val groupKey = card.group.groupKey
                            OfflineRow(
                                card = card,
                                nowMs = nowMs,
                                editMode = editMode,
                                selected = groupKey in selected,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    placementSpec = if (placementAnim) {
                                        spring(stiffness = Spring.StiffnessMediumLow)
                                    } else {
                                        null
                                    },
                                    fadeOutSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                ),
                                onClick = {
                                    if (editMode) onToggleSelected(groupKey) else onOpenGroup(card)
                                },
                                onLongClick = {
                                    if (editMode) onToggleSelected(groupKey) else onRequestDelete(card)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberMinuteTick(): Long {
    val nowMs = remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(MINUTE_MS - System.currentTimeMillis() % MINUTE_MS)
            nowMs.value = System.currentTimeMillis()
        }
    }
    return nowMs.value
}

private const val MINUTE_MS = 60_000L
