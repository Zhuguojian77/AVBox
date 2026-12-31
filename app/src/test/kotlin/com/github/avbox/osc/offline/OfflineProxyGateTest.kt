package com.github.avbox.osc.offline

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OfflineProxyGateTest {

    @Before
    fun setUp() {
        // 单例状态跨用例共享，确保每个用例从空闸开始
        OfflineProxyGate.release()
    }

    @After
    fun tearDown() {
        OfflineProxyGate.release()
    }

    @Test
    fun tryAcquire_onlyOneHolderAtATime() {
        assertTrue(OfflineProxyGate.tryAcquire(1))
        assertFalse(OfflineProxyGate.tryAcquire(2))
        OfflineProxyGate.release()
        assertTrue(OfflineProxyGate.tryAcquire(2))
    }

    @Test
    fun release_isIdempotent() {
        assertTrue(OfflineProxyGate.tryAcquire(1))
        OfflineProxyGate.release()
        OfflineProxyGate.release()
        OfflineProxyGate.release()
        // 多还几次不能把许可放大成多个
        assertTrue(OfflineProxyGate.tryAcquire(1))
        assertFalse(OfflineProxyGate.tryAcquire(2))
    }

    @Test
    fun isBusy_reflectsHolder() {
        assertFalse(OfflineProxyGate.isBusy())
        assertTrue(OfflineProxyGate.tryAcquire(7))
        assertTrue(OfflineProxyGate.isBusy())
        assertEquals("offline:7", OfflineProxyGate.currentHolder())
        OfflineProxyGate.release()
        assertFalse(OfflineProxyGate.isBusy())
        assertEquals("", OfflineProxyGate.currentHolder())
    }

    @Test
    fun busyMillis_isZeroWhenFree() {
        assertEquals(0L, OfflineProxyGate.busyMillis())
    }

    @Test
    fun busyMillis_growsWhileHeld() {
        assertTrue(OfflineProxyGate.tryAcquire(3))
        val now = System.currentTimeMillis()
        assertTrue(OfflineProxyGate.busyMillis(now + 5_000L) >= 5_000L)
        OfflineProxyGate.release()
        assertEquals(0L, OfflineProxyGate.busyMillis())
    }

    @Test
    fun releaseTagged_onlyReleasesOwnHolder() {
        assertTrue(OfflineProxyGate.tryAcquire(5))
        assertFalse(OfflineProxyGate.releaseTagged(6))
        assertTrue(OfflineProxyGate.isBusy())
        assertTrue(OfflineProxyGate.releaseTagged(5))
        assertFalse(OfflineProxyGate.isBusy())
        assertTrue(OfflineProxyGate.tryAcquire(6))
    }

    @Test
    fun releaseWithoutAcquire_doesNotInflatePermits() {
        // deleteAll 等路径可能在没持有时调用 release：不能因此多出一个许可
        OfflineProxyGate.release()
        assertTrue(OfflineProxyGate.tryAcquire(1))
        assertFalse(OfflineProxyGate.tryAcquire(2))
    }
}
