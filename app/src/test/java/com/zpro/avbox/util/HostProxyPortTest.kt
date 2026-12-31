package com.zpro.avbox.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostProxyPortTest {

    @Test
    fun matchesLoopbackHostAndPortOnly() {
        assertTrue(HostProxyPort.isHostProxyUrl("http://127.0.0.1:9978/proxy?do=m3u8&url=x", 9978))
        assertTrue(HostProxyPort.isHostProxyUrl("http://localhost:9978/proxy?do=m3u8&url=x", 9978))
        assertFalse(HostProxyPort.isHostProxyUrl("http://127.0.0.1:22791/kaiser?url=x", 9978))
        assertFalse(HostProxyPort.isHostProxyUrl("http://127.0.0.1:99780/proxy?do=m3u8", 9978))
        assertFalse(HostProxyPort.isHostProxyUrl("https://example.com:9978/x", 9978))
        assertFalse(HostProxyPort.isHostProxyUrl("http://127.0.0.1:9978/proxy?do=m3u8", 0))
        assertFalse(HostProxyPort.isHostProxyUrl(null, 9978))
    }
}
