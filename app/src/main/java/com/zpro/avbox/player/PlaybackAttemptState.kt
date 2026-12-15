package com.zpro.avbox.player

data class PlaybackAttemptState(
    val allowSwitchPlayer: Boolean = true,
    val hasAutoSwitchedPlayer: Boolean = false,
    val autoSwitchedPlayerType: Int = -1,
    val hasAutoSwitchedDecode: Boolean = false,
    val hasAutoSwitchedAudioTrack: Boolean = false,
    val autoSwitchedDecodeOld: String? = null,
    val autoSwitchedDecodeKey: String = "exo",
    val hasRetriedAfterStart: Boolean = false,
    val usedPreloadedResult: Boolean = false,
    val hasRetriedSameUrlOnBoot: Boolean = false,
    val hasRefreshedOnFormatError: Boolean = false,
    /** 本地代理源是否已在本会话里重新解析过（见 [shouldReResolveForLocalProxy]）。 */
    val hasReResolvedLocalProxy: Boolean = false,
    val refreshKeepsProgress: Boolean = false,
    val playbackStarted: Boolean = false,
    val playTimeoutBasePosition: Long = 0,
    val triedLineFlags: Set<String> = emptySet(),
    val lastRetryTime: Long = 0,
    val userPickedLine: Boolean = false,
    val allowAutoSwitchLine: Boolean = true,
    val switchIntent: SwitchIntent = SwitchIntent.NONE,
    val switchStopPending: Boolean = false,
    val pendingInheritKey: String? = null,
    val pendingInheritProgress: Long = 0,
    val switchingPlayback: Boolean = false,
    val castPrepareOnly: Boolean = false,
    val isoSession: Boolean = false,
    val hasRefreshedOnIsoHttpError: Boolean = false,
    val isoBandwidthSwitchTried: Boolean = false,
    val localProxySession: Boolean = false,
    val slowOpenExtended: Boolean = false,
    val lastHttpStatus: Int = 0,
    val castAborted: Boolean = false,
    val skipEndPending: Boolean = true,
) {

    enum class SwitchIntent { NONE, REUSE, REBUILD }

    data class Transition<T>(val state: PlaybackAttemptState, val value: T)

    fun beginSession(): PlaybackAttemptState = copy(
        playbackStarted = false,
        switchStopPending = false,
        autoSwitchedDecodeOld = null,
        castAborted = false,
        hasRefreshedOnFormatError = false,
        refreshKeepsProgress = false,
        isoBandwidthSwitchTried = false,
        localProxySession = false,
        hasReResolvedLocalProxy = false,
        slowOpenExtended = false,
        lastHttpStatus = 0,
    )

    fun beginNewPlay(): PlaybackAttemptState = copy(
        playbackStarted = false,
        playTimeoutBasePosition = 0,
        allowSwitchPlayer = true,
        hasAutoSwitchedPlayer = false,
        hasAutoSwitchedDecode = false,
        hasAutoSwitchedAudioTrack = false,
        hasRetriedAfterStart = false,
        hasRetriedSameUrlOnBoot = false,
        usedPreloadedResult = false,
        isoSession = false,
        hasRefreshedOnIsoHttpError = false,
        localProxySession = false,
        slowOpenExtended = false,
        lastHttpStatus = 0,
    )

    fun userSelfRescue(): PlaybackAttemptState = copy(
        hasAutoSwitchedPlayer = false,
        hasRetriedAfterStart = false,
        hasRetriedSameUrlOnBoot = false,
        hasRefreshedOnFormatError = false,
        hasRefreshedOnIsoHttpError = false,
        // 用户手动重试要允许再走一次「本地代理重新解析」
        hasReResolvedLocalProxy = false,
        isoBandwidthSwitchTried = false,
    )

    fun stoppedForSourceSwitch(): PlaybackAttemptState = copy(
        playbackStarted = false,
        playTimeoutBasePosition = 0,
        switchIntent = SwitchIntent.NONE,
        switchStopPending = true,
    )

    fun resetAutoRetryLadder(): PlaybackAttemptState = copy(
        allowSwitchPlayer = true,
        hasAutoSwitchedPlayer = false,
        hasAutoSwitchedAudioTrack = false,
        hasRetriedSameUrlOnBoot = false,
        hasRefreshedOnFormatError = false,
        hasRefreshedOnIsoHttpError = false,
        triedLineFlags = emptySet(),
    )

    fun onLineSwitched(): PlaybackAttemptState = copy(
        allowSwitchPlayer = true,
        hasAutoSwitchedPlayer = false,
        hasRefreshedOnFormatError = false,
        hasRefreshedOnIsoHttpError = false,
        slowOpenExtended = false,
        switchIntent = if (switchIntent == SwitchIntent.REBUILD) SwitchIntent.REBUILD else SwitchIntent.REUSE,
    )

    fun consumeRefreshKeepsProgress(): Transition<Boolean> =
        Transition(copy(refreshKeepsProgress = false), refreshKeepsProgress)

    fun linesExhausted(): PlaybackAttemptState = copy(triedLineFlags = emptySet())

    fun consumeSkipEnd(): PlaybackAttemptState = copy(skipEndPending = false)

    /**
     * 本地代理源出错后是否应「重新解析」而不是「重放同一 URL」。
     *
     * 本地代理（爬虫 jar 在进程内起的 HTTP 服务）的 URL 不参与内容选择，
     * 它只有一份「当前资源」游标；重放旧 URL 可能拿到别的集的字节（真机实测串集）。
     * 所以这类源必须重新解析，且**同一会话只做一次**，避免
     * 「报错 → 重新解析 → 再报错」的循环。
     */
    fun shouldReResolveForLocalProxy(): Boolean = localProxySession && !hasReResolvedLocalProxy

    fun withTriedLine(flag: String): PlaybackAttemptState = copy(triedLineFlags = triedLineFlags + flag)

    fun setReuseIntent(reuse: Boolean): PlaybackAttemptState {
        if (reuse) {
            return if (switchIntent == SwitchIntent.NONE) copy(switchIntent = SwitchIntent.REUSE) else this
        }
        return if (switchIntent == SwitchIntent.REUSE) copy(switchIntent = SwitchIntent.NONE) else this
    }

    fun setReleaseIntent(release: Boolean): PlaybackAttemptState {
        if (release) return copy(switchIntent = SwitchIntent.REBUILD)
        return if (switchIntent == SwitchIntent.REBUILD) copy(switchIntent = SwitchIntent.NONE) else this
    }

    fun consumeReuseIntent(): Transition<Boolean> =
        Transition(copy(switchIntent = SwitchIntent.NONE), switchIntent == SwitchIntent.REUSE)

    fun clearSessionFlags(): PlaybackAttemptState = copy(switchingPlayback = false)

    fun abortCastSession(): PlaybackAttemptState = copy(castPrepareOnly = false, castAborted = true)

    fun clearCastAbort(): Transition<Boolean> {
        if (!castAborted) return Transition(this, false)
        return Transition(copy(castAborted = false), true)
    }
}
