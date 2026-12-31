package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineHlsPlaylistTest {

    @Test
    fun isValid_rejectsEmptyAndNonPlaylist() {
        assertFalse(OfflineHlsPlaylist.isValid(null))
        assertFalse(OfflineHlsPlaylist.isValid(""))
        assertFalse(OfflineHlsPlaylist.isValid("<html></html>"))
        assertTrue(OfflineHlsPlaylist.isValid("#EXTM3U\n#EXT-X-ENDLIST\n"))
        // BOM 前缀也要放行
        assertTrue(OfflineHlsPlaylist.isValid("\uFEFF#EXTM3U\n#EXT-X-ENDLIST\n"))
    }

    @Test
    fun isMasterPlaylist_detectsStreamInf() {
        assertTrue(OfflineHlsPlaylist.isMasterPlaylist("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow.m3u8\n"))
        assertFalse(OfflineHlsPlaylist.isMasterPlaylist("#EXTM3U\n#EXT-X-ENDLIST\n"))
    }

    @Test
    fun pickBestVariant_choosesHighestBandwidthThenResolution() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            mid/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1920x1080
            high/index.m3u8
        """.trimIndent()
        val best = OfflineHlsPlaylist.pickBestVariant(master, "https://cdn.example.com/a/master.m3u8")
        assertEquals("https://cdn.example.com/a/high/index.m3u8", best)
    }

    @Test
    fun pickBestVariant_returnsNullWhenNoVariant() {
        assertNull(OfflineHlsPlaylist.pickBestVariant("#EXTM3U\n#EXT-X-ENDLIST\n", "https://a/b.m3u8"))
    }

    @Test
    fun pickBest_isStableForEqualVariants() {
        val variants = listOf(
            OfflineHlsPlaylist.Variant("first.m3u8", 1000, 0),
            OfflineHlsPlaylist.Variant("second.m3u8", 1000, 0),
        )
        assertEquals("first.m3u8", OfflineHlsPlaylist.pickBest(variants)?.url)
    }

    @Test
    fun resolveUrl_handlesAbsoluteProtocolRelativeAndRootRelative() {
        val base = "https://cdn.example.com/a/b/"
        assertEquals("https://other/x.ts", OfflineHlsPlaylist.resolveUrl(base, "https://other/x.ts"))
        assertEquals("https://cdn.example.com/root.ts", OfflineHlsPlaylist.resolveUrl(base, "/root.ts"))
        assertEquals("https://cdn.example.com/a/b/seg.ts", OfflineHlsPlaylist.resolveUrl(base, "seg.ts"))
        assertEquals("https://cdn.example.com/x.ts", OfflineHlsPlaylist.resolveUrl(base, "//cdn.example.com/x.ts"))
    }

    @Test
    fun baseOf_stripsQueryAndFileName() {
        assertEquals(
            "https://cdn.example.com/a/",
            OfflineHlsPlaylist.baseOf("https://cdn.example.com/a/index.m3u8?token=1"),
        )
        assertEquals(
            "https://cdn.example.com/a/",
            OfflineHlsPlaylist.baseOf("https://cdn.example.com/a/index.m3u8#frag"),
        )
    }

    @Test
    fun parseMedia_rejectsLivePlaylist() {
        val live = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nseg0.ts\n"
        val outcome = OfflineHlsPlaylist.parseMedia(live, "https://cdn/a/live.m3u8")
        assertTrue(outcome is OfflineHlsPlaylist.Outcome.Fail)
        assertEquals(
            OfflineFailure.PLAYLIST_LIVE_UNSUPPORTED,
            (outcome as OfflineHlsPlaylist.Outcome.Fail).failure,
        )
    }

    @Test
    fun parseMedia_rejectsByteRange() {
        val byterange = """
            #EXTM3U
            #EXT-X-ENDLIST
            #EXTINF:4,
            #EXT-X-BYTERANGE:1000@0
            all.ts
        """.trimIndent()
        val outcome = OfflineHlsPlaylist.parseMedia(byterange, "https://cdn/a/x.m3u8")
        assertTrue(outcome is OfflineHlsPlaylist.Outcome.Fail)
        assertEquals(
            OfflineFailure.PLAYLIST_BYTERANGE_UNSUPPORTED,
            (outcome as OfflineHlsPlaylist.Outcome.Fail).failure,
        )
    }

    @Test
    fun parseMedia_rejectsSampleAes() {
        val sampleAes = """
            #EXTM3U
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="https://cdn/k.key"
            #EXTINF:4,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val outcome = OfflineHlsPlaylist.parseMedia(sampleAes, "https://cdn/a/x.m3u8")
        assertTrue(outcome is OfflineHlsPlaylist.Outcome.Fail)
        assertEquals(
            OfflineFailure.PLAYLIST_SAMPLE_AES_UNSUPPORTED,
            (outcome as OfflineHlsPlaylist.Outcome.Fail).failure,
        )
    }

    @Test
    fun parseMedia_rejectsEmptySegmentList() {
        val empty = "#EXTM3U\n#EXT-X-ENDLIST\n"
        val outcome = OfflineHlsPlaylist.parseMedia(empty, "https://cdn/a/x.m3u8")
        assertTrue(outcome is OfflineHlsPlaylist.Outcome.Fail)
        assertEquals(
            OfflineFailure.PLAYLIST_NO_SEGMENTS,
            (outcome as OfflineHlsPlaylist.Outcome.Fail).failure,
        )
    }

    @Test
    fun parseMedia_rewritesSegmentsToRelativePartsPath() {
        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4,
            seg0.ts
            #EXTINF:4,
            https://other.example/seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val outcome = OfflineHlsPlaylist.parseMedia(media, "https://cdn.example.com/a/index.m3u8")
        assertTrue(outcome is OfflineHlsPlaylist.Outcome.Ok)
        val parsed = (outcome as OfflineHlsPlaylist.Outcome.Ok).result
        assertEquals(2, parsed.segments.size)
        assertEquals("https://cdn.example.com/a/seg0.ts", parsed.segments[0].remoteUrl)
        assertEquals("seg_0.ts", parsed.segments[0].localName)
        assertEquals("https://other.example/seg1.ts", parsed.segments[1].remoteUrl)
        assertTrue(parsed.rewritten.contains("parts/seg_0.ts"))
        assertTrue(parsed.rewritten.contains("parts/seg_1.ts"))
        assertFalse(parsed.rewritten.contains("https://other.example/seg1.ts"))
    }

    @Test
    fun parseMedia_rewritesAesKeyAndKeepsIv() {
        val media = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.com/k/key.bin",IV=0x1a2b
            #EXTINF:4,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val outcome = OfflineHlsPlaylist.parseMedia(media, "https://cdn.example.com/a/index.m3u8")
        assertTrue(outcome is OfflineHlsPlaylist.Outcome.Ok)
        val parsed = (outcome as OfflineHlsPlaylist.Outcome.Ok).result
        assertEquals(1, parsed.keys.size)
        assertEquals("https://cdn.example.com/k/key.bin", parsed.keys[0].remoteUrl)
        assertTrue(parsed.keys[0].localName.startsWith("keys/"))
        assertEquals(parsed.keys[0].localName, parsed.segments[0].keyLocalName)
        assertEquals("1a2b", parsed.segments[0].iv)
        // 密钥同样落在 parts/ 下，相对路径必须带前缀
        assertTrue(parsed.rewritten.contains("URI=\"parts/keys/"))
    }

    @Test
    fun parseMedia_handlesKeyNoneWithoutFetching() {
        val media = """
            #EXTM3U
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:4,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val outcome = OfflineHlsPlaylist.parseMedia(media, "https://cdn.example.com/a/index.m3u8")
        assertTrue(outcome is OfflineHlsPlaylist.Outcome.Ok)
        val parsed = (outcome as OfflineHlsPlaylist.Outcome.Ok).result
        assertTrue(parsed.keys.isEmpty())
        assertNull(parsed.segments[0].keyLocalName)
    }

    @Test
    fun parseMedia_handlesInitSegmentForFmp4() {
        val media = """
            #EXTM3U
            #EXT-X-MAP:URI="https://cdn.example.com/a/init.mp4"
            #EXTINF:4,
            seg0.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val outcome = OfflineHlsPlaylist.parseMedia(media, "https://cdn.example.com/a/index.m3u8")
        assertTrue(outcome is OfflineHlsPlaylist.Outcome.Ok)
        val parsed = (outcome as OfflineHlsPlaylist.Outcome.Ok).result
        assertEquals(1, parsed.inits.size)
        assertTrue(parsed.inits[0].localName.startsWith("init_"))
        assertEquals(parsed.inits[0].localName, parsed.segments[0].initLocalName)
        // init 落在 parts/ 下，本地播放列表里的相对路径必须带前缀，否则本地取不到 init 段
        assertTrue(parsed.rewritten.contains("URI=\"parts/init_"))
    }

    @Test
    fun parseMedia_advancesSequenceFromMediaSequence() {
        val media = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:7
            #EXTINF:4,
            seg0.ts
            #EXTINF:4,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val outcome = OfflineHlsPlaylist.parseMedia(media, "https://cdn/a/index.m3u8")
        val parsed = (outcome as OfflineHlsPlaylist.Outcome.Ok).result
        assertEquals(7L, parsed.segments[0].sequence)
        assertEquals(8L, parsed.segments[1].sequence)
    }

    @Test
    fun ivBytes_prefersExplicitIvPaddedTo16() {
        val iv = OfflineHlsPlaylist.ivBytes("1a2b", 0)
        assertEquals(16, iv.size)
        assertEquals(0, iv[0].toInt())
        assertEquals(0x1a, iv[14].toInt())
        assertEquals(0x2b, iv[15].toInt())
    }

    @Test
    fun ivBytes_fallsBackToSegmentSequence() {
        val iv = OfflineHlsPlaylist.ivBytes(null, 258L)
        assertEquals(16, iv.size)
        assertEquals(0x01, iv[14].toInt())
        assertEquals(0x02, iv[15].toInt())
    }

    @Test
    fun hexToBytes_toleratesOddLengthAndInvalidChars() {
        assertEquals(2, OfflineHlsPlaylist.hexToBytes("abc").size)
        assertEquals(0, OfflineHlsPlaylist.hexToBytes("zz").size)
        assertNotNull(OfflineHlsPlaylist.hexToBytes("00ff"))
    }

    @Test
    fun parseMedia_sumsExtInfDurations() {
        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.000,
            seg0.ts
            #EXTINF:6.5,
            seg1.ts
            #EXTINF:0.5,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = (OfflineHlsPlaylist.parseMedia(media, "https://cdn/a/index.m3u8")
            as OfflineHlsPlaylist.Outcome.Ok).result
        assertEquals(11.0, parsed.durationSeconds, 0.0001)
    }

    @Test
    fun extInfDuration_ignoresMalformedValues() {
        assertEquals(4.0, OfflineHlsPlaylist.extInfDuration("#EXTINF:4.000,title"), 0.0001)
        assertEquals(0.0, OfflineHlsPlaylist.extInfDuration("#EXTINF:,"), 0.0001)
        assertEquals(0.0, OfflineHlsPlaylist.extInfDuration("#EXTINF:abc,"), 0.0001)
        // 负数/非有限值一律当 0，避免算总时长时被污染
        assertEquals(0.0, OfflineHlsPlaylist.extInfDuration("#EXTINF:-3,"), 0.0001)
    }
}
