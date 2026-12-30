@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.zpro.avbox.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.ui.theme.Motion

sealed interface LoadState {
    data object Loading : LoadState
    data object Empty : LoadState
    data class Error(val message: String? = null) : LoadState
}

/**
 * 加载态 / 空态 / 失败态的统一出口。
 *
 * 空态与失败态统一走 [EmptyStateView] / [LoadFailureState]（系统风格三段式缺省页），
 * 这里只保留「居中」与调用方传入的文案参数，避免各页面各画一套。
 */
@Composable
fun LoadStateBox(
    state: LoadState,
    emptyText: String,
    errorText: String,
    retryText: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    emptyIconRes: Int? = null,
    compact: Boolean = false,
    loadingContent: @Composable () -> Unit = { ContainedLoadingIndicator(Modifier.size(64.dp)) },
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // 加载中 ↔ 空态 ↔ 失败态：原地交叉淡入淡出（带一点放大），
        // 内容变化有来有去；同一类状态内部（如错误文案刷新）不重播动画。
        AnimatedContent(
            targetState = state,
            transitionSpec = {
                Motion.scaleFadeTransform(
                    initialScale = 0.96f,
                    spec = Motion.contentFadeSpring,
                ).using(SizeTransform(clip = false))
            },
            contentKey = { it::class },
            contentAlignment = Alignment.Center,
            label = "loadState",
        ) { current ->
            when (current) {
                LoadState.Loading -> loadingContent()

                LoadState.Empty -> EmptyStateView(
                    title = emptyText,
                    iconRes = emptyIconRes,
                    compact = compact,
                    card = false,
                    modifier = Modifier.padding(EmptyStateInset),
                )

                is LoadState.Error -> LoadFailureState(
                    onRetry = onRetry,
                    title = current.message ?: errorText,
                    retryLabel = retryText.ifBlank { stringResource(R.string.common_retry) },
                    compact = compact,
                    modifier = Modifier.padding(EmptyStateInset),
                )
            }
        }
    }
}

/** 页面级缺省页贴边时留一点呼吸空间，避免标题在窄屏被卡片边缘挤住。 */
private val EmptyStateInset = PaddingValues(horizontal = 24.dp, vertical = 16.dp)
