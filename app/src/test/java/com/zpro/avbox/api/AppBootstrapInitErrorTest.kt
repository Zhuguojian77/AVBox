package com.zpro.avbox.api

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppBootstrapInitErrorTest {

    @Test
    fun staleErrorIsDroppedEvenForLatestGeneration() {
        // 切换订阅时旧请求被判 stale：不能弹「配置加载失败」，新一轮 init 会接手
        assertTrue(AppBootstrap.isInitErrorDropped("stale", true))
    }

    @Test
    fun staleErrorIsDroppedForOldGenerationToo() {
        assertTrue(AppBootstrap.isInitErrorDropped("stale", false))
    }

    @Test
    fun realFailureOnLatestGenerationIsShown() {
        // 断网 / 超时 / 解析失败必须让用户看到并重试，不能静默吞掉
        assertFalse(AppBootstrap.isInitErrorDropped("timeout", true))
        assertFalse(AppBootstrap.isInitErrorDropped("HTTP 502", true))
        assertFalse(AppBootstrap.isInitErrorDropped("配置解析失败", true))
        assertFalse(AppBootstrap.isInitErrorDropped("读取本地配置失败", true))
    }

    @Test
    fun realFailureOnOldGenerationIsDropped() {
        // 期间又发起了新一轮 init：旧那轮的错误不再有意义
        assertTrue(AppBootstrap.isInitErrorDropped("timeout", false))
        assertTrue(AppBootstrap.isInitErrorDropped("HTTP 502", false))
    }
}
