package com.github.avbox.osc.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 投屏文件服务的 Range 解析。
 *
 * 为什么值得单独锁：投屏设备（DLNA / 电视）靠 Range 做起播探测与 seek，
 * 解析错了会直接表现为「点击投屏没反应」或「能播但拖不动」。
 */
class CastFileServerRangeTest {

    private val total = 1000L

    @Test
    fun parseRange_handlesOpenEnded() {
        // 起播探测最常见：bytes=0-
        assertEquals(0L to 999L, CastFileServer.parseRange("bytes=0-", total))
        assertEquals(500L to 999L, CastFileServer.parseRange("bytes=500-", total))
    }

    @Test
    fun parseRange_handlesClosedRange() {
        assertEquals(0L to 0L, CastFileServer.parseRange("bytes=0-0", total))
        assertEquals(100L to 199L, CastFileServer.parseRange("bytes=100-199", total))
    }

    @Test
    fun parseRange_handlesSuffixRange() {
        // bytes=-N：最后 N 字节（部分设备拿这个校验文件长度）
        assertEquals(900L to 999L, CastFileServer.parseRange("bytes=-100", total))
        // N 超过总长时从头开始
        assertEquals(0L to 999L, CastFileServer.parseRange("bytes=-2000", total))
    }

    @Test
    fun parseRange_clampsOvershootEnd() {
        assertEquals(900L to 999L, CastFileServer.parseRange("bytes=900-99999", total))
    }

    @Test
    fun parseRange_rejectsInvalid() {
        assertNull(CastFileServer.parseRange(null, total))
        assertNull(CastFileServer.parseRange("", total))
        assertNull(CastFileServer.parseRange("bytes=", total))
        assertNull(CastFileServer.parseRange("bytes=1000-", total)) // 起点越界
        assertNull(CastFileServer.parseRange("bytes=200-100", total)) // 结束早于开始
        assertNull(CastFileServer.parseRange("items=0-1", total))
        assertNull(CastFileServer.parseRange("bytes=0-", 0)) // 空文件
    }
}
