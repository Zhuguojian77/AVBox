package com.github.avbox.osc.data

import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.data.settings.InMemoryKeyValueStore
import com.github.avbox.osc.data.settings.UiSettingsStore
import com.github.avbox.osc.util.KV
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Before
import org.junit.Test

class HistoryWriterTest {

    @Before
    fun setUp() {
        KV.install(InMemoryKeyValueStore())
        UiSettingsStore.reloadForTest()
    }

    @Test
    fun resolveWriteKey_prefersSessionKeyOverVodSource() {
        val info = VodInfo(sourceKey = "剧圈99")
        assertEquals("当前源", HistoryWriter.resolveWriteKey("当前源", info))
    }

    @Test
    fun resolveWriteKey_fallsBackToVodSourceWhenSessionKeyBlank() {
        val info = VodInfo(sourceKey = "剧圈99")
        assertEquals("剧圈99", HistoryWriter.resolveWriteKey("", info))
        assertEquals("剧圈99", HistoryWriter.resolveWriteKey(null, info))
        assertEquals("", HistoryWriter.resolveWriteKey(null, VodInfo()))
    }

    @Test
    fun prepareRecord_alignsSourceKeyAndEpisodeNoteWithoutMutatingInput() {
        val original = VodInfo(
            id = "v1",
            sourceKey = "old-src",
            playFlag = "线路A",
            playIndex = 1,
            playNote = "旧名",
            seriesMap = linkedMapOf(
                "线路A" to mutableListOf(VodInfo.VodSeries("第1集"), VodInfo.VodSeries("第2集")),
            ),
        )
        val prepared = HistoryWriter.prepareRecord("cur-src", original)
        assertNotSame(original, prepared)
        assertEquals("cur-src", prepared.sourceKey)
        assertEquals("E02", prepared.playNote)
        assertEquals("第2集", prepared.playNoteRaw)
        assertEquals("old-src", original.sourceKey)
        assertEquals("旧名", original.playNote)
    }

    @Test
    fun prepareRecord_cleansEpisodeNameOnlyWhenToggleEnabled() {
        val original = VodInfo(
            id = "v1",
            sourceKey = "old-src",
            playFlag = "线路A",
            playIndex = 1,
            seriesMap = linkedMapOf(
                "线路A" to mutableListOf(VodInfo.VodSeries("第1集"), VodInfo.VodSeries("第2集")),
            ),
        )
        UiSettingsStore.setEpisodeNameClean(false)
        val rawPrepared = HistoryWriter.prepareRecord("cur-src", original)
        assertEquals("第2集", rawPrepared.playNote)
        assertEquals("第2集", rawPrepared.playNoteRaw)

        UiSettingsStore.setEpisodeNameClean(true)
        val cleaned = HistoryWriter.prepareRecord("cur-src", original)
        assertEquals("E02", cleaned.playNote)
        assertEquals("第2集", cleaned.playNoteRaw)
    }

    @Test
    fun prepareRecord_keepsExistingNoteWhenEpisodeListMissingOrIndexOutOfRange() {
        val noMap = VodInfo(id = "v1", playNote = "第9集", seriesMap = null)
        assertEquals("E09", HistoryWriter.prepareRecord("s", noMap).playNote)

        val outOfRange = VodInfo(
            id = "v1",
            playFlag = "线路A",
            playIndex = 5,
            playNote = "保留名",
            seriesMap = linkedMapOf("线路A" to mutableListOf(VodInfo.VodSeries("第1集"))),
        )
        assertEquals("保留名", HistoryWriter.prepareRecord("s", outOfRange).playNote)
    }

    @Test
    fun applyWatchResult_ignoresEmptyActionOrMissingVod() {
        HistoryWriter.applyWatchResult(WatchHistoryTracker.Result(action = null, vod = VodInfo(id = "x")))
        HistoryWriter.applyWatchResult(WatchHistoryTracker.Result(action = WatchHistoryTracker.Action.WRITE, vod = null))
    }
}
