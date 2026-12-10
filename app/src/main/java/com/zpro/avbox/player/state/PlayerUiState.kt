package com.zpro.avbox.player.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.zpro.avbox.bean.CastVideo
import com.zpro.avbox.bean.EpisodePlaylist
import com.zpro.avbox.bean.SourceSubtitle
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.player.core.PlayState
import com.zpro.avbox.player.effect.PictureEffectUnavailableReason
import com.zpro.avbox.player.effect.PicturePreset
import com.zpro.avbox.player.effect.PictureProfile

class PlayerUiState {

    var playState: PlayState by mutableStateOf(PlayState.IDLE)
        private set
    var playerState: Int by mutableStateOf(ScreenMode.PLAYER_NORMAL)
        private set
    var duration: Int by mutableStateOf(0)
        private set
    var position: Int by mutableStateOf(0)
        private set
    var bufferedPercent: Int by mutableStateOf(0)
        private set
    var locked: Boolean by mutableStateOf(false)
        private set

    var controlsVisible: Boolean by mutableStateOf(false)
        private set
    var dragging: Boolean by mutableStateOf(false)
        private set
    var seekPreviewPositionMs: Long by mutableStateOf(0L)
        private set

    var seekHintVisible: Boolean by mutableStateOf(false)
        private set
    var seekHintForward: Boolean by mutableStateOf(true)
        private set
    var seekHintText: String by mutableStateOf("")
        private set

    var slideHintVisible: Boolean by mutableStateOf(false)
        private set
    var slideHintText: String by mutableStateOf("")
        private set
    var slideHintBrightness: Boolean by mutableStateOf(true)
        private set

    var speedBoostVisible: Boolean by mutableStateOf(false)
        private set
    var speedBoostValue: Float by mutableStateOf(3.0f)
        private set

    var title: String by mutableStateOf("")
        private set
    var videoSize: String by mutableStateOf(VideoSizeGate.UNKNOWN)
        private set
    var videoRect: VideoRect by mutableStateOf(VideoRect(0, 0, 0, 0))
        private set
    var videoQuality: String by mutableStateOf("")
        private set
    var sysTime: String by mutableStateOf("")
        private set
    var batteryPercent: Int by mutableStateOf(-1)
        private set
    var batteryCharging: Boolean by mutableStateOf(false)
        private set
    var netSpeedTopRight: String by mutableStateOf("")
        private set
    var netSpeedCenter: String by mutableStateOf("")
        private set

    /**
     * 当前播放的是本地文件（缓存视频 / 本地视频）。
     *
     * 本地播放没有网络流量，网速必然显示 0 B/s —— 那是噪音，直接不显示。
     * 在线页复用已缓存视频时同样置位。
     */
    var localPlayback: Boolean by mutableStateOf(false)
        private set

    var topLeftVisible: Boolean by mutableStateOf(false)
        private set
    var topRightVisible: Boolean by mutableStateOf(false)
        private set
    var sysTimeVisible: Boolean by mutableStateOf(false)
        private set
    var netSpeedTopRightVisible: Boolean by mutableStateOf(false)
        private set

    var backVisible: Boolean by mutableStateOf(false)
        private set
    var lockState: LockVisibility by mutableStateOf(LockVisibility.GONE)
        private set

    var infoOsdVisible: Boolean by mutableStateOf(false)
        private set
    var infoOsdLeft: List<Pair<String, String>> by mutableStateOf(emptyList())
        private set
    var infoOsdRight: List<Pair<String, String>> by mutableStateOf(emptyList())
        private set
    var infoOsdFooter: Pair<String, String>? by mutableStateOf(null)
        private set
    var showParseRow: Boolean by mutableStateOf(false)
        private set
    var isPortrait: Boolean by mutableStateOf(true)
        private set
    var playerType: Int by mutableStateOf(2)
        private set
    var liveButtonsVisible: Boolean by mutableStateOf(true)
        private set
    var danmuOpen: Boolean by mutableStateOf(false)
        private set
    var danmuSearchAvailable: Boolean by mutableStateOf(false)
        private set
    var sessionVod: VodInfo? by mutableStateOf(null)
        private set
    var previewMode: Boolean by mutableStateOf(false)
        private set
    var timeStartText: String by mutableStateOf("")
        private set
    var timeEndText: String by mutableStateOf("")
        private set
    var parseListVersion: Int by mutableStateOf(0)
        private set

    var selectDialog: SelectDialogState? by mutableStateOf(null)
        private set

    var paramsSheet: ParamsSheetState? by mutableStateOf(null)
        private set

    var paramsTab: ParamsTab by mutableStateOf(ParamsTab.Playback)
        private set

    fun openSelectDialog(dialog: SelectDialogState) {
        selectDialog = dialog
    }

    fun dismissSelectDialog() {
        selectDialog = null
    }

    fun openParamsSheet(sheet: ParamsSheetState?) {
        paramsSheet = sheet
    }

    fun dismissParamsSheet() {
        paramsSheet = null
    }

    fun selectParamsTab(tab: ParamsTab) {
        paramsTab = tab
    }

    var tipMsg: String by mutableStateOf("")
        private set
    var tipLoading: Boolean by mutableStateOf(false)
        private set
    var tipErr: Boolean by mutableStateOf(false)
        private set

    /**
     * 投屏准备中：点了投屏按钮到拿到可投地址之间要解析（最长 5s），
     * 这段时间没有任何反馈，用户会以为按钮没响应。用它驱动一个小 loading。
     */
    var castPreparing: Boolean by mutableStateOf(false)
        private set

    fun updateCastPreparing(value: Boolean) {
        castPreparing = value
    }

    val tipVisible: Boolean get() = tipLoading || tipErr

    /**
     * 「正在播放缓存 / 正在在线播放」的轻提示。
     *
     * **不能**复用 [tipMsg] / [tipLoading]：`PlayerTipLayer` 是全屏黑底 + loading 遮罩，
     * 用来显示路径提示会把画面整个盖住。这里单独存一份，由独立药丸层渲染。
     */
    var pathHint: PlaybackPath? by mutableStateOf(null)
        private set

    /** 提示的自增序号：同一路径连续提示时驱动 UI 重新计时（否则第二次会立刻消失）。 */
    var pathHintSeq: Int by mutableStateOf(0)
        private set

    fun showPathHint(path: PlaybackPath) {
        pathHint = path
        pathHintSeq++
    }

    fun hidePathHint() {
        pathHint = null
    }

    fun applyTip(msg: String, loading: Boolean, err: Boolean) {
        tipMsg = msg
        tipLoading = loading
        tipErr = err
    }

    var danmuSettingSheet: DanmuSettingSheetState? by mutableStateOf(null)
        private set
    var danmuSearchSheet: DanmuSearchSheetState? by mutableStateOf(null)
        private set
    var subtitleSheet: SubtitleSheetState? by mutableStateOf(null)
        private set
    var subtitleSearchSheet: SubtitleSearchSheetState? by mutableStateOf(null)
        private set
    var castSheet: CastSheetState? by mutableStateOf(null)
        private set
    var episodeSheetOpen: Boolean by mutableStateOf(false)

    /** 选集面板的数据与回调；`episodeSheetOpen` 只是开关。 */
    var episodeSheet: EpisodeSheetState? by mutableStateOf(null)
        private set

    fun openEpisodeSheet(sheet: EpisodeSheetState) {
        episodeSheet = sheet
        episodeSheetOpen = true
    }

    fun dismissEpisodeSheet() {
        episodeSheetOpen = false
        episodeSheet = null
    }

    fun openDanmuSettingSheet(sheet: DanmuSettingSheetState) {
        danmuSettingSheet = sheet
    }

    fun dismissDanmuSettingSheet() {
        danmuSettingSheet = null
    }

    fun openDanmuSearchSheet(sheet: DanmuSearchSheetState) {
        danmuSearchSheet = sheet
    }

    fun dismissDanmuSearchSheet() {
        danmuSearchSheet = null
    }

    fun openSubtitleSheet(sheet: SubtitleSheetState) {
        subtitleSheet = sheet
    }

    fun dismissSubtitleSheet() {
        subtitleSheet = null
    }

    fun openSubtitleSearchSheet(sheet: SubtitleSearchSheetState) {
        subtitleSearchSheet = sheet
    }

    fun dismissSubtitleSearchSheet() {
        subtitleSearchSheet = null
    }

    fun openCastSheet(sheet: CastSheetState) {
        castSheet = sheet
    }

    fun dismissCastSheet() {
        castSheet = null
    }

    fun clearOverlays() {
        selectDialog = null
        paramsSheet = null
        danmuSettingSheet = null
        danmuSearchSheet = null
        subtitleSheet = null
        subtitleSearchSheet = null
        castSheet = null
        episodeSheetOpen = false
        episodeSheet = null
        // ⚠️ 不要清 pathHint：它是「播放路径」的瞬时提示（自带 2s 后自动消失），
        // 不是浮层面板。清掉它会让提示在起播前后被生命周期事件抹掉，表现为「提示从没出现过」。
    }

    val overlayPanelOpen: Boolean
        get() = selectDialog != null || paramsSheet != null || danmuSettingSheet != null ||
                danmuSearchSheet != null || subtitleSheet != null || subtitleSearchSheet != null ||
                castSheet != null || episodeSheetOpen

    val danmuBtnVisible: Boolean get() = danmuOpen

    val episodeBtnVisible: Boolean
        get() {
            val vod = sessionVod ?: return false
            val flag = vod.playFlag ?: return false
            return (vod.seriesMap?.get(flag)?.size ?: 0) > 1
        }

    var lifecyclePaused: Boolean by mutableStateOf(false)
        private set

    var canChangePosition: Boolean by mutableStateOf(true)
        private set

    var enableInNormal: Boolean by mutableStateOf(false)
        private set

    var gestureSwitch: Boolean by mutableStateOf(true)
        private set

    var speedOld: Float by mutableStateOf(1.0f)
        private set

    var isClickBackBtn: Boolean by mutableStateOf(false)
        private set

    var exitPaused: Boolean by mutableStateOf(false)
        private set

    val playbackActive: Boolean
        get() = lifecyclePaused ||
                playState == PlayState.PLAYING ||
                playState == PlayState.BUFFERING ||
                playState == PlayState.BUFFERED

    val pauseOverlayVisible: Boolean
        get() = playState == PlayState.PAUSED && !controlsVisible && !lifecyclePaused && !exitPaused

    val seekPreviewOrPosition: Int
        get() = if (dragging && duration > 0) seekPreviewPositionMs.toInt().coerceIn(0, duration) else position

    val loadingVisible: Boolean
        get() = playState == PlayState.PREPARING || playState == PlayState.BUFFERING

    val centerControlsVisible: Boolean
        get() = controlsVisible && !loadingVisible && !tipVisible && !locked

    val netSpeedCenterVisible: Boolean
        get() = playState == PlayState.IDLE && !previewMode

    fun updateDragging(value: Boolean) {
        dragging = value
    }

    fun updateLockState(value: LockVisibility) {
        lockState = value
    }

    fun updateLocked(value: Boolean) {
        locked = value
    }

    fun updatePosition(value: Int) {
        position = value
    }

    fun updateSysTimeVisible(value: Boolean) {
        sysTimeVisible = value
    }

    fun updateVideoSize(value: String) {
        videoSize = value
    }

    fun updateExitPaused(value: Boolean) {
        exitPaused = value
    }

    fun updateSeekPreviewPositionMs(value: Long) {
        seekPreviewPositionMs = value
    }

    fun updateBackVisible(value: Boolean) {
        backVisible = value
    }

    fun updateSpeedBoostVisible(value: Boolean) {
        speedBoostVisible = value
    }

    fun updateTopLeftVisible(value: Boolean) {
        topLeftVisible = value
    }

    fun updateControlsVisible(value: Boolean) {
        controlsVisible = value
    }

    fun updateSpeedOld(value: Float) {
        speedOld = value
    }

    fun updateNetSpeedTopRightVisible(value: Boolean) {
        netSpeedTopRightVisible = value
    }

    fun updateLocalPlayback(value: Boolean) {
        localPlayback = value
    }

    fun updateDuration(value: Int) {
        duration = value
    }

    fun updateSlideHintVisible(value: Boolean) {
        slideHintVisible = value
    }

    fun updateTopRightVisible(value: Boolean) {
        topRightVisible = value
    }

    fun updateIsPortrait(value: Boolean) {
        isPortrait = value
    }

    fun updateIsClickBackBtn(value: Boolean) {
        isClickBackBtn = value
    }

    fun updateSeekHintVisible(value: Boolean) {
        seekHintVisible = value
    }

    fun updateNetSpeedCenter(value: String) {
        netSpeedCenter = value
    }

    fun updateInfoOsdVisible(value: Boolean) {
        infoOsdVisible = value
    }

    fun updateSlideHintText(value: String) {
        slideHintText = value
    }

    fun updateSeekHintForward(value: Boolean) {
        seekHintForward = value
    }

    fun updateDanmuOpen(value: Boolean) {
        danmuOpen = value
    }

    fun updateBatteryCharging(value: Boolean) {
        batteryCharging = value
    }

    fun updatePlayState(value: PlayState) {
        playState = value
    }

    fun updateNetSpeedTopRight(value: String) {
        netSpeedTopRight = value
    }

    fun updateSlideHintBrightness(value: Boolean) {
        slideHintBrightness = value
    }

    fun updateTitle(value: String) {
        title = value
    }

    fun updateSysTime(value: String) {
        sysTime = value
    }

    fun updateSessionVod(value: VodInfo?) {
        sessionVod = value
    }

    fun updateLiveButtonsVisible(value: Boolean) {
        liveButtonsVisible = value
    }

    fun updatePlayerState(value: Int) {
        playerState = value
    }

    fun updateInfoOsdLeft(value: List<Pair<String, String>>) {
        infoOsdLeft = value
    }

    fun updateCanChangePosition(value: Boolean) {
        canChangePosition = value
    }

    fun updateGestureSwitch(value: Boolean) {
        gestureSwitch = value
    }

    fun updateLifecyclePaused(value: Boolean) {
        lifecyclePaused = value
    }

    fun updatePlayerType(value: Int) {
        playerType = value
    }

    fun updateShowParseRow(value: Boolean) {
        showParseRow = value
    }

    fun updateBatteryPercent(value: Int) {
        batteryPercent = value
    }

    fun updateEnableInNormal(value: Boolean) {
        enableInNormal = value
    }

    fun updateInfoOsdFooter(value: Pair<String, String>?) {
        infoOsdFooter = value
    }

    fun updatePreviewMode(value: Boolean) {
        previewMode = value
    }

    fun updateDanmuSearchAvailable(value: Boolean) {
        danmuSearchAvailable = value
    }

    fun updateTimeStartText(value: String) {
        timeStartText = value
    }

    fun updateVideoQuality(value: String) {
        videoQuality = value
    }

    fun updateSeekHintText(value: String) {
        seekHintText = value
    }

    fun updateInfoOsdRight(value: List<Pair<String, String>>) {
        infoOsdRight = value
    }

    fun updateTimeEndText(value: String) {
        timeEndText = value
    }

    fun updateBufferedPercent(value: Int) {
        bufferedPercent = value
    }

    fun updateVideoRect(value: VideoRect) {
        videoRect = value
    }

    fun updateSpeedBoostValue(value: Float) {
        speedBoostValue = value
    }

    fun updateParseListVersion(value: Int) {
        parseListVersion = value
    }
}

enum class LockVisibility { GONE, HIDDEN, SHOWN }

data class VideoRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
) {
    val empty: Boolean get() = width <= 0 || height <= 0
}

enum class ParamsTab { Playback, Picture }

class SelectDialogState(
    val tip: String,
    val items: List<String>,
    val defaultIndex: Int,
    val onSelected: (Int) -> Unit,
)

class ParamsChoice(
    val options: List<String>,
    val selected: Int,
    val onSelect: (Int) -> Unit,
)

class ParamsSheetState(
    val speed: ParamsChoice,
    val player: ParamsChoice,
    val scale: ParamsChoice,
    val picture: PictureParamsState,
    val timeStartText: String,
    val timeEndText: String,
    val onSetTimeStart: () -> Unit,
    val onSetTimeEnd: () -> Unit,
    val onResetTime: () -> Unit,
    val onSearchDanmu: (() -> Unit)?,
)

class PictureParamsState(
    val preset: PicturePreset,
    val tuning: PictureProfile,
    val unavailableReason: PictureEffectUnavailableReason,
    val anime4kTierText: String,
    val anime4kEnabled: Boolean,
    val anime4kUnavailable: Boolean,
    val anime4kSharpen: Float,
    val anime4kDeblur: Boolean,
    val onAnime4kToggled: (Boolean) -> Unit,
    val onAnime4kSharpenChanged: (Float) -> Unit,
    val onAnime4kDeblurToggled: (Boolean) -> Unit,
    val onPresetSelected: (PicturePreset) -> Unit,
    val onTuningChanged: (PictureProfile) -> Unit,
    val onReset: () -> Unit,
    val onCompareChanged: (Boolean) -> Unit,
)

class DanmuSettingSheetState(
    val onOpenSearch: () -> Unit,
    val onReset: () -> Unit = {},
    val onSettingsApplied: (Boolean) -> Unit = {},
)

class DanmuSearchSheetState(
    val episode: String,
    val searchWord: String,
    val onLoad: (String) -> Unit,
)

class SubtitleSheetState(
    val exoInternal: Boolean,
    val hasInternal: Boolean,
    val onSelectInternal: () -> Unit,
    val onSelectLocal: () -> Unit,
    val onSelectRemote: () -> Unit,
    val onSelectStyle: (Int) -> Unit = {},
    val onTextSizeChange: () -> Unit = {},
    val onReset: () -> Unit = {},
)

class SubtitleSearchSheetState(
    val searchWord: String,
    val onLoadSubtitle: (SourceSubtitle, String) -> Unit,
)

class CastSheetState(
    val video: CastVideo,
    val onCastSuccess: () -> Unit,
)

/**
 * 选集面板状态。
 *
 * 面板由 `PlayerOverlay` 统一渲染（详情页小屏 / 统一播放页 / 音乐页共用），
 * 所以数据与回调都随状态一起传，渲染点不需要认识任何 ViewModel。
 *
 * @param onSelect 选中的**源站集号**
 */
class EpisodeSheetState(
    val playlist: EpisodePlaylist,
    val title: String,
    val canSwitchToCache: Boolean,
    val qualityOptions: List<String> = emptyList(),
    val qualitySelected: Int = 0,
    val onSelectQuality: ((Int) -> Unit)? = null,
    val onToggleCacheMode: (() -> Unit)? = null,
    /** 「全部剧集」正在联网拉取：缓存入口首次切全部有几秒空窗，必须有反馈。 */
    val loading: Boolean = false,
    /** true = 不透明（叠在视频上）；false = 磨砂（叠在页面内容上）。 */
    val opaque: Boolean = true,
    val onSelect: (Int) -> Unit,
)

interface PlayerActions {
    fun toggleControls()
    fun keepControlsAlive()

    fun onNextClicked()
    fun onPreClicked()
    fun onPlayPauseClicked()
    fun onScaleClicked()
    fun onScaleLongClicked()
    fun onSpeedClicked()
    fun onSpeedLongClicked()
    fun onPlayerClicked()
    fun onPlayerLongClicked()
    fun onTimeStartClicked()
    fun onTimeStartLongClicked()
    fun onTimeEndClicked()
    fun onTimeEndLongClicked()
    fun onTimeResetClicked()
    fun onEpisodeClicked()
    fun onCastClicked()
    fun onSubtitleClicked()
    fun onSubtitleLongClicked()
    fun onAudioTrackClicked()
    fun onVideoTrackClicked()
    fun onDanmuSettingClicked()
    fun onDanmuSettingLongClicked()
    fun onDanmuSearchClicked()
    fun onDanmuSearchLongClicked()
    fun onRotateClicked()
    fun onParamsClicked()
    fun onInfoOsdClicked()
    fun onBackClicked()
    fun onLockClicked()

    fun onParseSelected(position: Int)

    fun onSeekStarted()
    fun onSeekPreview(progress: Int)
    fun onSeekFinished(progress: Int)
    fun onSeekCancelled()
    fun onSeekStep(dir: Int)

    fun onSeekRelative(deltaMs: Long)

    fun refreshSystemInfo()

    fun hideSeekHint()
    fun hideSlideHint()
}
