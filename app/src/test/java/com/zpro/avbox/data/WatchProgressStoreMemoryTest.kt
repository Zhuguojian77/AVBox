package com.zpro.avbox.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchProgressStoreMemoryTest {

    @Test
    fun rememberReadThenMemoryProgressHits() {
        val key = "memory-test-" + System.nanoTime()
        assertNull(WatchProgressStore.memoryProgress(key))
        WatchProgressStore.rememberRead(key, 12_345L)
        assertEquals(12_345L, WatchProgressStore.memoryProgress(key))
    }

    @Test
    fun rememberReadDoesNotOverwriteExistingMirror() {
        val key = "memory-test-dup-" + System.nanoTime()
        WatchProgressStore.rememberRead(key, 1_000L)
        WatchProgressStore.rememberRead(key, 9_999L)
        assertEquals(1_000L, WatchProgressStore.memoryProgress(key))
    }

    @Test
    fun rememberReadIgnoresEmptyKeyAndNonPositiveValue() {
        WatchProgressStore.rememberRead("", 100L)
        assertNull(WatchProgressStore.memoryProgress(""))
        val key = "memory-test-zero-" + System.nanoTime()
        WatchProgressStore.rememberRead(key, 0L)
        assertNull(WatchProgressStore.memoryProgress(key))
    }
}
