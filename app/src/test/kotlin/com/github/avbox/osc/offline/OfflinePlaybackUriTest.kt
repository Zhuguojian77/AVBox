package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePlaybackUriTest {

    @Test
    fun isLocalPath_recognisesAbsoluteWindowsAndFileSchemes() {
        assertTrue(OfflinePlayback.isLocalPath("/storage/emulated/0/Android/data/x/offline/a.mp4"))
        assertTrue(OfflinePlayback.isLocalPath("file:///storage/emulated/0/a.mp4"))
        assertTrue(OfflinePlayback.isLocalPath("D:/tmp/a.mp4"))
        assertFalse(OfflinePlayback.isLocalPath("https://cdn/a.m3u8"))
        assertFalse(OfflinePlayback.isLocalPath("http://127.0.0.1:9978/proxy?do=xx"))
        assertFalse(OfflinePlayback.isLocalPath(null))
        assertFalse(OfflinePlayback.isLocalPath(""))
    }

    @Test
    fun toPlayableUri_escapesNonAsciiButKeepsSlashes() {
        val uri = OfflinePlayback.toPlayableUri("/data/offline/剧名/第1集.mp4")
        assertTrue(uri.startsWith("file:///data/offline/"))
        assertTrue(uri.endsWith(".mp4"))
        // 中文被百分号编码，不能原样出现在 URI 里
        assertFalse(uri.contains("剧"))
        // 只要是被转义过即可（大小写/字节序列由实现决定）
        assertTrue(uri.contains("%"))
    }

    @Test
    fun toPlayableUri_encodesEveryByteOfMultiByteChars() {
        // 「猫」= E7 8C AB。E7 单独 toChar() 是 'ç'，曾被 Char.isLetterOrDigit() 判成安全字符
        // 原样写进 URI，只剩 8C AB 被编码 ⇒ 播放器按 UTF-8 解码错位、报 ENOENT
        val uri = OfflinePlayback.toPlayableUri("/offline/猫和老鼠/index.m3u8")
        assertTrue("整段中文都必须被百分号编码: $uri", uri == "file:///offline/%E7%8C%AB%E5%92%8C%E8%80%81%E9%BC%A0/index.m3u8")
        // 不允许出现任何非 ASCII 字符
        assertTrue(uri.all { it.code < 0x80 })
        // 反向解码必须回到原路径
        assertEquals(
            "/offline/猫和老鼠/index.m3u8",
            java.net.URLDecoder.decode(uri.removePrefix("file://"), "UTF-8"),
        )
    }

    @Test
    fun toPlayableUri_encodesSpaceAndBracketsButKeepsSafeAscii() {
        val uri = OfflinePlayback.toPlayableUri("/offline/001_[330.40MB] 第01话-a_b.c.mp4")
        assertTrue(uri.contains("%20"))
        assertTrue(uri.contains("%5B"))
        assertTrue(uri.contains("%5D"))
        // unreserved 字符原样保留
        assertTrue(uri.contains("330.40MB"))
        assertTrue(uri.contains("-a_b.c"))
        assertEquals(
            "/offline/001_[330.40MB] 第01话-a_b.c.mp4",
            java.net.URLDecoder.decode(uri.removePrefix("file://"), "UTF-8"),
        )
    }

    @Test
    fun toPlayableUri_keepsHttpUntouched() {
        val url = "https://cdn/a.m3u8?x=1"
        assertEquals(url, OfflinePlayback.toPlayableUri(url))
    }
}
