package com.zpro.avbox.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.KVKeys

/**
 * 弹窗磨砂配置：只作用于全局弹窗 / 底部面板（`frostedSurface`）。
 *
 * 播放页面板（`opaque = true` 或侧滑面板）走实色分支，天然不受这里影响 —— 视频是
 * 独立合成层，Compose 采样层抓不到像素，磨砂会退化成半透明盖板。
 */
data class DialogGlassConfig(
    val blurDp: Float,
    val transparency: Float,
) {
    /** 透明度越高底色越透；保留一点底色，避免弹窗文字被背后内容盖住。 */
    val containerAlpha: Float get() = (1f - transparency).coerceAtLeast(MIN_CONTAINER_ALPHA)

    companion object {
        const val MIN_CONTAINER_ALPHA = 0.1f
    }
}

object DialogGlassState {

    /** 默认值：模糊 40dp、透明度 30%（底色 alpha 0.70）。 */
    const val DEFAULT_BLUR_DP = 40f
    const val DEFAULT_TRANSPARENCY = 0.30f
    val BLUR_RANGE: ClosedFloatingPointRange<Float> = 0f..60f
    val TRANSPARENCY_RANGE: ClosedFloatingPointRange<Float> = 0f..0.9f

    private var current by mutableStateOf(load())

    val config: DialogGlassConfig get() = current

    private fun load(): DialogGlassConfig = DialogGlassConfig(
        blurDp = KV.get(KVKeys.DIALOG_GLASS_BLUR, DEFAULT_BLUR_DP),
        transparency = KV.get(KVKeys.DIALOG_GLASS_TRANSPARENCY, DEFAULT_TRANSPARENCY),
    )

    var blurDp: Float
        get() = current.blurDp
        set(value) {
            KV.put(KVKeys.DIALOG_GLASS_BLUR, value)
            current = current.copy(blurDp = value)
        }

    var transparency: Float
        get() = current.transparency
        set(value) {
            KV.put(KVKeys.DIALOG_GLASS_TRANSPARENCY, value)
            current = current.copy(transparency = value)
        }
}
