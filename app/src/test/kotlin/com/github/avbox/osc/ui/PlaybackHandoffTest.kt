package com.github.avbox.osc.ui

import com.github.avbox.osc.bean.VodInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PlaybackHandoffTest {

    private fun tempDir(): File = Files.createTempDirectory("playback-handoff-test").toFile()

    private fun sampleVod(lineCount: Int = 5, episodesPerLine: Int = 120): VodInfo {
        val flags = ArrayList<VodInfo.VodSeriesFlag>()
        val map = LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>()
        for (line in 0 until lineCount) {
            val flag = "线路" + line
            flags.add(VodInfo.VodSeriesFlag(flag))
            val episodes = ArrayList<VodInfo.VodSeries>(episodesPerLine)
            for (ep in 0 until episodesPerLine) {
                episodes.add(
                    VodInfo.VodSeries(
                        "第" + (ep + 1) + "集",
                        "https://example.invalid/play/" + line + "/" + ep + ".m3u8?token=" + "x".repeat(200),
                    ),
                )
            }
            map[flag] = episodes
        }
        return VodInfo(
            id = "/index.php/vod/detail/id/1.html",
            name = "测试剧集",
            pic = "https://example.invalid/poster.jpg",
            seriesFlags = flags,
            seriesMap = map,
            des = "简介".repeat(500),
            playFlag = "线路2",
            playIndex = 7,
            playNote = "第8集",
            playNoteRaw = "第08集[1080p]",
            sourceKey = "玩偶",
            playerCfg = "{\"et\":90}",
        )
    }

    @Test
    fun offerThenResolveReturnsSameVodFromMemory() {
        val vod = sampleVod()
        val token = PlaybackHandoff.offer(vod)
        assertNotNull(token)
        val restored = PlaybackHandoff.resolve(token)
        assertTrue(vod === restored)
    }

    @Test
    fun offerNullReturnsNull() {
        assertNull(PlaybackHandoff.offer(null))
    }

    @Test
    fun writeThenReadPreservesPlaybackFields() {
        val dir = tempDir()
        val token = "11111111-2222-3333-4444-555555555555"
        val vod = sampleVod()
        PlaybackHandoff.writeTo(dir, token, vod)
        val restored = PlaybackHandoff.readFrom(dir, token)
        assertNotNull(restored)
        assertEquals(vod.id, restored?.id)
        assertEquals(vod.name, restored?.name)
        assertEquals(vod.pic, restored?.pic)
        assertEquals(vod.sourceKey, restored?.sourceKey)
        assertEquals(vod.playFlag, restored?.playFlag)
        assertEquals(vod.playIndex, restored?.playIndex)
        assertEquals(vod.playNote, restored?.playNote)
        assertEquals(vod.playNoteRaw, restored?.playNoteRaw)
        assertEquals(vod.playerCfg, restored?.playerCfg)
        assertEquals(vod.des, restored?.des)
        assertEquals(vod.seriesFlags?.map { it.name }, restored?.seriesFlags?.map { it.name })
        assertEquals(vod.seriesMap?.keys?.toList(), restored?.seriesMap?.keys?.toList())
        for (flag in vod.seriesMap?.keys.orEmpty()) {
            val expected = vod.seriesMap?.get(flag).orEmpty()
            val actual = restored?.seriesMap?.get(flag).orEmpty()
            assertEquals(expected.size, actual.size)
            assertEquals(expected.first().name, actual.first().name)
            assertEquals(expected.first().url, actual.first().url)
            assertEquals(expected.last().name, actual.last().name)
            assertEquals(expected.last().url, actual.last().url)
        }
    }

    @Test
    fun corruptOrMissingFileReturnsNull() {
        val dir = tempDir()
        val token = "missing-token"
        assertNull(PlaybackHandoff.readFrom(dir, token))
        val bad = File(dir, "vod-" + token + ".bin")
        bad.writeText("not a serialized object")
        assertNull(PlaybackHandoff.readFrom(dir, token))
    }

    @Test
    fun resolveRejectsMalformedTokens() {
        assertNull(PlaybackHandoff.resolve(null))
        assertNull(PlaybackHandoff.resolve(""))
        assertNull(PlaybackHandoff.resolve("../evil"))
        assertNull(PlaybackHandoff.resolve("a".repeat(65)))
        assertNull(PlaybackHandoff.resolve("has space"))
    }

    @Test
    fun pruneKeepsOnlyNewestSlots() {
        val dir = tempDir()
        for (i in 0 until 6) {
            val file = File(dir, "vod-t" + i + ".bin")
            file.writeText("x")
            file.setLastModified(1_000L + i * 1_000L)
        }
        PlaybackHandoff.prune(dir, maxSlots = 4)
        assertTrue(!File(dir, "vod-t0.bin").exists())
        assertTrue(!File(dir, "vod-t1.bin").exists())
        assertTrue(File(dir, "vod-t2.bin").exists())
        assertTrue(File(dir, "vod-t5.bin").exists())
    }
}
