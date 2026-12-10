package com.zpro.avbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R

/** 小圆角方块 + 缓存图标：标识「这一集本地已缓存」，不抢文字信息。 */
@Composable
fun CacheBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(CacheBadgeSize)
            .clip(RoundedCornerShape(CacheBadgeCorner))
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_play_cache),
            contentDescription = stringResource(R.string.history_cached_badge),
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(CacheBadgeIconSize),
        )
    }
}

private val CacheBadgeSize = 20.dp

private val CacheBadgeCorner = 6.dp

private val CacheBadgeIconSize = 14.dp
