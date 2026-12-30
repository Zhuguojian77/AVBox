package com.zpro.avbox.ui.player

import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.basicMarquee
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.zpro.avbox.ui.theme.rememberReducedMotion

/**
 * 播放器顶部「剧名」行：超长时自动滚动。
 *
 * 为什么不用 `Text(maxLines = 1, overflow = Ellipsis)`：
 * 播放页的剧名经常带副标题（`云初令 第01集 臻彩版`），省略号会把后半截吃掉，
 * 用户看不到正在播的是哪一集。跑马灯让整串内容都能被看到。
 *
 * ## 只在该看见的时候滚
 *
 * `basicMarquee` 只要组合进树就会不停推进动画帧。播放器控件是「点一下才出现」的，
 * 若控件隐藏时仍在滚动，会白白唤醒每一帧、持续耗电（播放场景本来就吃电）。
 * 因此由调用方传 `animate`：仅在控件可见、且处于前台时置 true。
 *
 * 另外 `initialDelayMillis` 留了一段静止时间：控件刚滑入时立刻开始跑会显得很吵，
 * 先让用户看清开头，再开始滚。
 */
/**
 * 剧名行此刻是否应该滚动。
 *
 * ⚠️ 必须与**控件实际可见性**一致，不能图省事写成 `topLeftVisible || previewMode`：
 * 小窗下 `previewMode` 恒为 true，会让跑马灯从进入页面起就在滚（用户还没点出控件），
 * 并且 `PlayerSlideVisibility` 隐藏时只是 alpha/位移、内容仍留在组合树里，
 * 所以隐藏后**不会复位**（再次点开直接接着滚，而不是重新等初始延迟从头开始）。
 *
 * - 小窗：控件可见性就是 `controlsVisible`；
 * - 全屏：标题所在左侧块的显示条件是 `topLeftVisible`。
 */
internal fun shouldMarqueeTitle(
    previewMode: Boolean,
    controlsVisible: Boolean,
    topLeftVisible: Boolean,
): Boolean = if (previewMode) controlsVisible else topLeftVisible

@Composable
internal fun MarqueeTitle(
    text: String,
    animate: Boolean,
    color: Color,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotion()
    Text(
        text = text,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        maxLines = 1,
        // ⚠️ `overflow` 必须给 Clip：配 `basicMarquee` 时用 Ellipsis 会在滚动前
        // 就把尾巴替换成省略号，看起来像「滚到一半突然截断」。
        overflow = TextOverflow.Clip,
        modifier = modifier.then(
            if (animate && !reducedMotion) {
                Modifier.basicMarquee(
                    animationMode = MarqueeAnimationMode.Immediately,
                    // 开头与结尾都停留，避免文字一直高速往返很晃眼。
                    initialDelayMillis = MARQUEE_INITIAL_DELAY_MS,
                    repeatDelayMillis = MARQUEE_REPEAT_DELAY_MS,
                    // 默认 30.dp/s 偏慢，长标题要滚很久才看完，这里略提速。
                    velocity = MARQUEE_VELOCITY,
                    iterations = Int.MAX_VALUE,
                )
            } else {
                Modifier
            },
        ),
    )
}

/** 控件出现后先静止一会儿，让用户看清开头。 */
private const val MARQUEE_INITIAL_DELAY_MS = 1300

/** 滚到结尾后停一会儿再回卷。 */
private const val MARQUEE_REPEAT_DELAY_MS = 1200

/** 滚动速度（默认 30.dp/s 偏慢，长标题要滚很久才看完）。 */
private val MARQUEE_VELOCITY = 50.dp
