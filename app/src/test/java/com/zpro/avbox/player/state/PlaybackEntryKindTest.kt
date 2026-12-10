package com.zpro.avbox.player.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 播放路径提示的统一口径：
 *
 * **只有一条判断** —— 切换后的路径与当前不一致就提示，一致就不提示。
 * 首次起播额外按入口：
 * - 在线入口：走缓存才提示一次；
 * - 缓存入口：首次不提示；
 * - 历史入口：首次必然提示一次。
 */
class PlaybackEntryKindTest {

    @Test
    fun historyEntry_firstPlayAlwaysPrompts() {
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(PlaybackPath.Local, null, firstPlay = true, PlaybackEntryKind.History),
        )
        assertEquals(
            PlaybackPath.Online,
            PlaybackPathPrompt.next(PlaybackPath.Online, null, firstPlay = true, PlaybackEntryKind.History),
        )
    }

    @Test
    fun onlineEntry_firstPlayOnlyPromptsForCache() {
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(PlaybackPath.Local, null, firstPlay = true, PlaybackEntryKind.Online),
        )
        // 在线入口首次走在线：不提示。
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Online, null, firstPlay = true, PlaybackEntryKind.Online),
        )
    }

    @Test
    fun cacheEntry_firstPlayNeverPrompts() {
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Local, null, firstPlay = true, PlaybackEntryKind.Cache),
        )
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Online, null, firstPlay = true, PlaybackEntryKind.Cache),
        )
    }

    @Test
    fun subsequent_promptOnlyWhenPathChanges() {
        // 缓存 → 在线：提示。
        assertEquals(
            PlaybackPath.Online,
            PlaybackPathPrompt.next(PlaybackPath.Online, PlaybackPath.Local, false, PlaybackEntryKind.Cache),
        )
        // 在线 → 缓存：提示。
        assertEquals(
            PlaybackPath.Local,
            PlaybackPathPrompt.next(PlaybackPath.Local, PlaybackPath.Online, false, PlaybackEntryKind.Online),
        )
        // 同路径：不提示（连续同路径只提示一次）。
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Local, PlaybackPath.Local, false, PlaybackEntryKind.Cache),
        )
        assertNull(
            PlaybackPathPrompt.next(PlaybackPath.Online, PlaybackPath.Online, false, PlaybackEntryKind.History),
        )
    }

    @Test
    fun subsequent_withoutPriorPrompt_promptsCurrent() {
        // 首次被入口规则静默（如缓存入口），切到另一条路径仍要提示。
        assertEquals(
            PlaybackPath.Online,
            PlaybackPathPrompt.next(PlaybackPath.Online, null, false, PlaybackEntryKind.Cache),
        )
    }
}
