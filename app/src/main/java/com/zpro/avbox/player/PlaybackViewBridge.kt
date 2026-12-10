package com.zpro.avbox.player

import android.content.Context
import android.webkit.WebView
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.player.core.KernelPlayer
import com.zpro.avbox.player.core.VideoCodecInfo
import com.zpro.avbox.player.core.PlayState
import com.zpro.avbox.player.state.PlaybackPath
import org.json.JSONObject
import java.util.HashMap

interface PlaybackViewBridge {

    fun isPageAlive(): Boolean

    fun runOnUi(action: Runnable)

    fun context(): Context

    fun playbackHost(): PlaybackHostApi

    fun toast(text: CharSequence)

    fun showTip(msg: String, loading: Boolean, error: Boolean)

    /**
     * 轻提示：顶部药丸，约 2 秒自动消失。
     *
     * 与 [showTip] 区分：后者是全屏黑底 + loading 遮罩，「正在播放缓存」这类
     * 不该盖住画面的信息必须走这条。
     */
    fun showPathHint(path: PlaybackPath) {}

    fun hideTipOnUiThread()

    fun showErrorWithRetry(err: String, finish: Boolean)

    fun requestNotificationPermission()

    fun playState(): PlayState

    fun currentPosition(): Long

    fun duration(): Long

    fun isPlaying(): Boolean

    fun mediaPlayer(): KernelPlayer?

    fun isKernelErrored(): Boolean

    /** 已下发给播放器的地址；与 webPlayUrl 不一致说明内容还在切换途中。 */
    fun currentUrl(): String?

    fun onSessionVodUpdated(vod: VodInfo)

    fun releasePlayer()

    fun setTitle(title: String)

    fun stopOtherPlayers()

    fun resetDanmu()

    fun startDanmuIfReady()

    fun clearLyric()

    fun clearArtwork()

    fun clearVideoFrame()

    fun setSubtitleViewVisible(visible: Boolean)

    fun onNewPlayStarted(sameContent: Boolean)

    fun applyPlayerConfigToView()

    fun useTextureRenderForAudio()

    fun switchRenderToTexture()

    fun ensureRenderViewMatchesConfig()

    fun playExternalPlayer(
        playerType: Int,
        url: String,
        title: String,
        subtitle: String?,
        headers: HashMap<String, String>?,
        progress: Long,
    ): Boolean

    fun playM3u8(url: String, headers: HashMap<String, String>)

    fun playM3u8(url: String, headers: HashMap<String, String>?, gen: Int)

    fun startVideoPlayback(url: String, headers: HashMap<String, String>?, forceExoPlayer: Boolean)

    fun switchPlayerKernel(): Boolean

    fun applyPlayerConfig(cfg: JSONObject)

    fun videoCodecInfo(): VideoCodecInfo

    fun firstUrlByArray(url: String): String

    fun setArtwork(url: String)

    fun showParse(show: Boolean)

    fun checkDanmu(danmaku: String, onFailed: Runnable?)

    fun encodeUrl(url: String): String

    fun evaluateScript(url: String, webView: WebView?)

    fun newSniffWebView(): WebView?

    fun attachSniffWebView(webView: WebView)

    fun buildPreloadSnapshot(): PreloadCoordinator.Snapshot?

    fun showPreloadReadyTip()

    fun hidePreloadReadyTip()

    fun onLinesExhausted(): Boolean
}
