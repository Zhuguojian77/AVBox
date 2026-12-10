package com.zpro.avbox.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.zpro.avbox.R
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.ui.components.PosterSize
import com.zpro.avbox.ui.components.VodPoster

/** 小屏播放区宽高比（16:9）。 */
private const val SmallPlayerAspect = 16f / 9f

/**
 * 信息块海报高度：原来固定 84dp 宽（2:3 → 126dp 高），现改为以高度驱动，+10dp 到 136dp，
 * 宽度由 2:3 比例自动推导（约 90.7dp），整体等比放大、不拉扁。
 */
private val SmallInfoPosterHeight = 140.dp

/** 简介行数。 */
private const val SmallInfoDescriptionLines = 3

/** 简介行高：比 bodyMedium 默认 20sp 更松一点。 */
private val SmallInfoDescriptionLineHeight = 22.sp

/** 简介透明度：正文字色再淡一档，弱化视觉重量。 */
private const val SmallInfoDescriptionAlpha = 0.70f

/** 封面右侧辅助文字（属性/分类/简介）字号：比 bodySmall 的 12sp 略大一点。 */
private val SmallInfoSecondaryFontSize = 13.sp

/**
 * 详情页顶部的小屏播放区。
 *
 * - 播放器以 `previewMode` 挂载：控件是紧凑底栏（播放/暂停 + 时间 + 进度条）。
 * - 点播放区只切播放器控件显隐（`toggleControls`），下方海报/简介/选集完全不动。
 * - 右下角全屏按钮**常驻**，不受控件显隐影响；点它进统一播放页（自动横屏）。
 */
@Composable
internal fun DetailSmallPlayer(
    activity: DetailActivity,
) {
    val container = activity.playContainer
    // 外层整体铺黑再内缩状态栏：只加 `windowInsetsPadding` 会留下一条**透明**带，
    // 透出下面的海报底图，看起来像「视频被凭空切掉一截」。
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .aspectRatio(SmallPlayerAspect),
        ) {
            if (container != null) {
                AndroidView(
                    factory = { container },
                    modifier = Modifier.fillMaxWidth().aspectRatio(SmallPlayerAspect),
                )
                // ⚠️ 这里**不能**再叠一层 `clickable` 覆盖层：它会把触摸事件全吃掉，
                // 表现为「点一下能切出控件，但进度条拖不动、按钮点不动」。
                // 单击切控件由播放器自己的手势层负责（`PlayerOverlay` 的 `onSingleTap` → `toggleControls`）。
            }
        }
        FullscreenButton(
            onClick = { activity.openPlaybackPage() },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                // 父容器已含状态栏偏移，这里只补视频区内的边距，
                // 与播放器底栏同一水平基线（底栏 previewMode 下内边距约 2dp）。
                .padding(end = 16.dp, bottom = 2.dp),
        )
    }
}

/**
 * 全屏按钮。
 *
 * 用半透明**白色**图标直接压在画面上（不加底色块）：视频画面本身已经够暗，
 * 再加一层黑底会显得脏；图标本身放大到一眼能看见。
 */
@Composable
private fun FullscreenButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_player_fullscreen),
            contentDescription = stringResource(R.string.player_fullscreen),
            colorFilter = ColorFilter.tint(Color.White),
            modifier = Modifier.size(28.dp),
        )
    }
}

/**
 * 小屏播放区下方的信息块：海报缩为左侧 2:3 小图，右侧是标题/元信息/简介与操作按钮。
 *
 * 复用 Hero 的视觉语言（同样的胶囊与圆钮），只是不再有大背景图。
 */
@Composable
internal fun DetailInfoBlockBelowPlayer(
    activity: DetailActivity,
    vm: DetailViewModel,
    info: VodInfo,
    description: String,
    onFollow: () -> Unit,
) {
    val collected by vm.collected.collectAsState()
    val followRecord by vm.follow.collectAsState()
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.Top) {
            VodPoster(
                name = info.name,
                pic = info.pic,
                size = PosterSize.THUMB,
                year = info.year,
                altName = info.en,
                modifier = Modifier
                    .height(SmallInfoPosterHeight)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(10.dp)),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = info.name ?: "",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(
                    info.note?.takeIf { it.isNotBlank() },
                    info.year.takeIf { it > 0 }?.toString(),
                    info.area?.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = SmallInfoSecondaryFontSize),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                val types = info.type.orEmpty()
                    .split('/', '，', ',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(" · ")
                if (types.isNotEmpty()) {
                    Text(
                        text = types,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = SmallInfoSecondaryFontSize),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                // 简介放在封面右侧（标题下方），随内容自然撑开。
                // 不再挂 clickable：这里只是信息展示，点击展开的交互去掉。
                if (description.isNotEmpty()) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = SmallInfoSecondaryFontSize,
                            lineHeight = SmallInfoDescriptionLineHeight,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = SmallInfoDescriptionAlpha),
                        maxLines = SmallInfoDescriptionLines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
        Box(
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            DetailActionRow(
                followed = followRecord != null,
                collected = collected,
                onMusic = { activity.openMusicPlayer() },
                onCast = { activity.openCast() },
                onDownload = { vm.openOfflineSheet() },
                onCollect = { vm.toggleCollect() },
                onFollow = onFollow,
            )
        }
    }
}
