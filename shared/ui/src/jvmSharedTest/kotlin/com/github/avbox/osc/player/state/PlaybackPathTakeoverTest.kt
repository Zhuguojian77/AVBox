package com.github.avbox.osc.player.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 接管路径（`onSessionTakenOver`）也必须触发路径提示。
 *
 * 真机缺陷：历史页进小窗时内核里已经是这一集，`PlayContainer.setData` 走的是
 * **takeover 分支**（不再经过 `startVideoPlayback`），而提示只挂在
 * `startVideoPlayback` 里 —— 于是「首次必然提示」永远不出现。
 *
 * 这条用例本身校验提示策略，真正的接线在 `PlaybackController.onSessionTakenOver`
 * 里补了 `notifyPlaybackPathIfNeeded()`。
 */
class PlaybackPathTakeoverTest {

    @Test
    fun takeoverFirstPlay_historyEntryPrompts() {
        // 历史入口 + 首次 + 播的是缓存 → 必须提示。
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(
                current = PlaybackPath.Local,
                lastEvaluated = null,
                firstPlay = true,
                entry = PlaybackEntryKind.History,
            ),
        )
    }

    @Test
    fun takeoverFirstPlay_onlineEntryPromptsOnlyForCache() {
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(PlaybackPath.Local, null, true, PlaybackEntryKind.Online),
        )
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Online, null, true, PlaybackEntryKind.Online),
        )
    }

    @Test
    fun takeoverRepeated_samePathSilent() {
        // 接管是「接着放」，重复接管同一路径不该反复提示。
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Local, PlaybackPath.Local, false, PlaybackEntryKind.History),
        )
    }
}
