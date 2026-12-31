package com.github.avbox.osc.player.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 「正在播放缓存 / 正向在线播放」的提示矩阵（需求 4 / 5 / 6 / 7）。
 *
 * - 在线入口：首次**仅当真的播了缓存**才提示；
 * - 缓存入口：首次不提示（天然是缓存）；
 * - 历史入口：首次必然提示一次路径；
 * - 后续切集：只在路径变化时提示，连续同路径只提示一次。
 */
class PlaybackPathPromptTest {

    @Test
    fun onlineEntry_firstPlayOnline_silent() {
        assertNull(
            PlaybackPathPrompt.next(
                current = PlaybackPath.Online,
                lastEvaluated = null,
                firstPlay = true,
                entry = PlaybackEntryKind.Online,
            ),
        )
    }

    @Test
    fun onlineEntry_firstPlayFromCache_promptsCache() {
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(
                current = PlaybackPath.Local,
                lastEvaluated = null,
                firstPlay = true,
                entry = PlaybackEntryKind.Online,
            ),
        )
    }

    @Test
    fun cacheEntry_firstPlay_silent() {
        // 缓存入口首次天然是缓存，再提示一遍是噪音（需求 5）。
        assertNull(
            PlaybackPathPrompt.next(
                current = PlaybackPath.Local,
                lastEvaluated = null,
                firstPlay = true,
                entry = PlaybackEntryKind.Cache,
            ),
        )
    }

    @Test
    fun historyEntry_firstPlayAlwaysPrompts() {
        // 需求 6：历史入口首次必然提示一次播放路径，两种路径都要提示。
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(
                current = PlaybackPath.Local,
                lastEvaluated = null,
                firstPlay = true,
                entry = PlaybackEntryKind.History,
            ),
        )
        assertEquals(
            PlaybackPath.Online,
            PlaybackPathPrompt.next(
                current = PlaybackPath.Online,
                lastEvaluated = null,
                firstPlay = true,
                entry = PlaybackEntryKind.History,
            ),
        )
    }

    @Test
    fun subsequentEpisode_samePath_silent() {
        // 需求 7：连续的路径只提示一次。
        assertNull(
            PlaybackPathPrompt.next(
                current = PlaybackPath.Local,
                lastEvaluated = PlaybackPath.Local,
                firstPlay = false,
                entry = PlaybackEntryKind.Cache,
            ),
        )
        assertNull(
            PlaybackPathPrompt.next(
                current = PlaybackPath.Online,
                lastEvaluated = PlaybackPath.Online,
                firstPlay = false,
                entry = PlaybackEntryKind.Online,
            ),
        )
    }

    @Test
    fun subsequentEpisode_pathChanged_promptsOnce() {
        // 需求 7：只有路径切换时提示一次。
        assertEquals(
            PlaybackPath.Online,
            PlaybackPathPrompt.next(
                current = PlaybackPath.Online,
                lastEvaluated = PlaybackPath.Local,
                firstPlay = false,
                entry = PlaybackEntryKind.Cache,
            ),
        )
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(
                current = PlaybackPath.Local,
                lastEvaluated = PlaybackPath.Online,
                firstPlay = false,
                entry = PlaybackEntryKind.Online,
            ),
        )
    }

    @Test
    fun subsequentEpisode_withoutPriorNotification_prompts() {
        // 首次因入口策略静默（如缓存入口），第二次切到另一条路径仍要提示。
        assertEquals(
            PlaybackPath.Online,
            PlaybackPathPrompt.next(
                current = PlaybackPath.Online,
                lastEvaluated = null,
                firstPlay = false,
                entry = PlaybackEntryKind.Cache,
            ),
        )
    }

    /**
     * 回归：三条入口路线必须彼此独立，每次重新启播都从「首次」重新判断。
     *
     * 真机缺陷：缓存入口播过一次缓存后，控制器里残留「当前是离线播放」的标记，
     * 之后从任何入口播缓存都不再提示（在线入口本应提示「正在播放缓存」）。
     * 修复要点：每次进入播放页都会重置，且首次被静默时也要记下当时的路径。
     */
    @Test
    fun entriesAreIndependent_perSessionReset() {
        // 第 1 次：缓存入口首次 → 静默（入口规则），但归属路线应当各自独立。
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Local, null, firstPlay = true, PlaybackEntryKind.Cache),
        )
        // 第 2 次（重新启播，状态已重置）：在线入口首次且命中缓存 → 必须提示。
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(PlaybackPath.Local, null, firstPlay = true, PlaybackEntryKind.Online),
        )
        // 第 3 次（再次重置）：历史入口首次 → 必然提示。
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(PlaybackPath.Local, null, firstPlay = true, PlaybackEntryKind.History),
        )
    }

    /**
     * 首次被入口规则静默后，同路径的「后续切集」不能被当成路径变化而误提示。
     *
     * 这要求调用方把**评估过的路径**（而非仅提示过的路径）回填给下一次判断。
     */
    @Test
    fun silentFirstPlay_thenSamePathSubsequent_silent() {
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Local, lastEvaluated = PlaybackPath.Local, firstPlay = false, PlaybackEntryKind.Cache),
        )
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Online, lastEvaluated = PlaybackPath.Online, firstPlay = false, PlaybackEntryKind.Online),
        )
    }
}
