package com.zpro.avbox.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.Image
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.zpro.avbox.util.AppLog

private const val BackdropScale = 1.3f

private val BackdropBlurRadius = 40.dp

private val BackdropScrimAlphas = listOf(0.22f, 0.48f, 0.80f)

/**
 * 图片就绪前露出的底色。
 *
 * 固定深色而非主题色：主题色在首帧可能是浅色（见使用处的说明），
 * 解不出图时会让整层发白。深色在亮/暗主题下都只是「暗一下」，不刺眼。
 */
private val BackdropPlaceholderColor = Color(0xFF1A1A1A)

/**
 * `Modifier.blur` 只在 API 31+ 真正生效，低版本是 no-op（会露出没模糊的放大图）。
 * 与 `HomeHeroBackdrop.homeHeroBackdropSupported` 同口径。
 */
private val backdropBlurSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

@Composable
internal fun PosterBackdrop(
    pic: String?,
    modifier: Modifier = Modifier,
    onImage: ((Image) -> Unit)? = null,
) {
    // 背景图清晰度排查：确认喂给 40dp 高斯模糊的是站点图还是 TMDB 高分辨率图。
    LaunchedEffect(pic) {
        AppLog.i(
            "echo-detail-hero: kind=backdrop pic=" + pic.orEmpty() +
                " blur=" + BackdropBlurRadius.value + " scale=" + BackdropScale,
        )
    }
    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        // ⚠️ 底衬刻意用**固定深色**，不要用 `MaterialTheme.colorScheme.surface`。
        //
        // `surface` 是详情页按海报取色生成的：首帧 seed 还没算出来时它就是系统默认值，
        // 浅色主题下接近纯白。而这张图在 `AsyncImage` 解码完成前是空的，
        // 于是「白底衬 + 空图」= 整层白 —— 这就是遮罩层闪白的直接来源
        // （与背景图本身无关，图确实是正常加载的）。
        //
        // 固定深色在任何主题下都不会刺眼：图来了它就完全被盖住，
        // 图没来时用户看到的是「暗色过渡」，而不是白闪。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(BackdropPlaceholderColor),
        )
        // ⚠️ 这里用「单实例 AsyncImage + Coil 自带 crossfade」，**不要**用 Compose 的 Crossfade。
        //
        // 差异是实打实的（真机上背景会闪、海报不闪，就是因为两者用了不同机制）：
        // - Compose `Crossfade` 会为每个 target 建**新的 AsyncImage**：新图解码完成前是空白的，
        //   而旧图已经开始淡出 ⇒ 中间态没有像素 ⇒ 闪。
        // - Coil 的 `crossfade(true)` 是**同一张图自身**从上一帧淡入到新帧，全程都有像素。
        //
        // 海报（`VodPoster`）用的就是后者，所以它不闪。
        // 另外保持「单实例」还有内存上的原因：详情页换图很密（实测 1 秒内换 3~4 次），
        // 每次新建全屏 blur(40dp) 图层会堆离屏缓冲，真机曾因此 SIGSEGV
        // （`exit-info`：reason=2 SIGNALED status=11，pss 265~527MB）。
        val context = LocalPlatformContext.current
        val request = remember(context, pic) {
            ImageRequest.Builder(context)
                .data(pic)
                .crossfade(true)
                .build()
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onState = { state ->
                if (state is AsyncImagePainter.State.Success) onImage?.invoke(state.result.image)
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = BackdropScale
                    scaleY = BackdropScale
                }
                .then(
                    if (backdropBlurSupported) {
                        Modifier.blur(BackdropBlurRadius)
                    } else {
                        Modifier
                    },
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = BackdropScrimAlphas.map {
                            MaterialTheme.colorScheme.surface.copy(alpha = it)
                        },
                    ),
                ),
        )
    }
}
