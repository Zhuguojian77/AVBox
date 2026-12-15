package com.zpro.avbox.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAttemptStateTest {

    private fun bootRetriedState(): PlaybackAttemptState =
        PlaybackAttemptState(hasRetriedSameUrlOnBoot = true)

    @Test
    fun sameUrlRetry_defaultsToFalse() {
        assertFalse(PlaybackAttemptState().hasRetriedSameUrlOnBoot)
    }

    @Test
    fun sameUrlRetry_clearedByBeginNewPlay() {
        assertFalse(bootRetriedState().beginNewPlay().hasRetriedSameUrlOnBoot)
    }

    @Test
    fun sameUrlRetry_clearedByUserSelfRescue() {
        assertFalse(bootRetriedState().userSelfRescue().hasRetriedSameUrlOnBoot)
    }

    @Test
    fun sameUrlRetry_clearedByLadderReset() {
        assertFalse(bootRetriedState().resetAutoRetryLadder().hasRetriedSameUrlOnBoot)
    }

    @Test
    fun sameUrlRetry_keptBySessionBoundary() {
        assertTrue(bootRetriedState().beginSession().hasRetriedSameUrlOnBoot)
    }

    @Test
    fun preloadedResultFlag_clearedByBeginNewPlay() {
        val st = PlaybackAttemptState(usedPreloadedResult = true).beginNewPlay()
        assertFalse(st.usedPreloadedResult)
    }

    @Test
    fun httpStatus_clearedByBeginNewPlay() {
        assertEquals(0, PlaybackAttemptState(lastHttpStatus = 403).beginNewPlay().lastHttpStatus)
    }

    @Test
    fun httpStatus_clearedBySessionBoundary() {
        assertEquals(0, PlaybackAttemptState(lastHttpStatus = 500).beginSession().lastHttpStatus)
    }

    @Test
    fun triedLines_clearedByLadderReset() {
        val st = PlaybackAttemptState(triedLineFlags = setOf("a", "b")).resetAutoRetryLadder()
        assertTrue(st.triedLineFlags.isEmpty())
    }

    @Test
    fun triedLine_addedWithoutMutatingSource() {
        val base = PlaybackAttemptState()
        val next = base.withTriedLine("line1")
        assertTrue(base.triedLineFlags.isEmpty())
        assertEquals(setOf("line1"), next.triedLineFlags)
    }

    @Test
    fun skipEndLatch_defaultsArmedAndConsumedOnce() {
        val base = PlaybackAttemptState()
        assertTrue(base.skipEndPending)
        val consumed = base.consumeSkipEnd()
        assertFalse(consumed.skipEndPending)
        assertTrue(base.skipEndPending)
    }

    @Test
    fun skipEndLatch_notRearmedByBeginNewPlay() {
        assertFalse(PlaybackAttemptState(skipEndPending = false).beginNewPlay().skipEndPending)
    }

    @Test
    fun localProxyReResolve_onlyForLocalProxySession() {
        assertFalse(PlaybackAttemptState().shouldReResolveForLocalProxy())
        assertTrue(PlaybackAttemptState(localProxySession = true).shouldReResolveForLocalProxy())
    }

    @Test
    fun localProxyReResolve_onlyOncePerSession() {
        val done = PlaybackAttemptState(localProxySession = true, hasReResolvedLocalProxy = true)
        assertFalse(done.shouldReResolveForLocalProxy())
    }

    @Test
    fun localProxyReResolve_survivesBeginNewPlay() {
        // 重新解析走的是 play(false) → beginNewPlay()，护栏必须存活，否则会无限重试
        val st = PlaybackAttemptState(localProxySession = true, hasReResolvedLocalProxy = true)
        assertFalse(st.beginNewPlay().shouldReResolveForLocalProxy())
    }

    @Test
    fun localProxyReResolve_clearedBySessionBoundary() {
        val st = PlaybackAttemptState(localProxySession = true, hasReResolvedLocalProxy = true)
        assertFalse(st.beginSession().hasReResolvedLocalProxy)
    }

    @Test
    fun localProxyReResolve_clearedByUserSelfRescue() {
        // 用户手动重试要允许再解析一次
        val st = PlaybackAttemptState(localProxySession = true, hasReResolvedLocalProxy = true)
        assertFalse(st.userSelfRescue().hasReResolvedLocalProxy)
    }
}
