package com.zpro.avbox.data

import com.zpro.avbox.bean.VodInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryWriterTest {

    @Test
    fun resolveWriteKey_prefersSessionKeyOverVodSource() {
        val info = VodInfo(sourceKey = "剧圈99")
        assertEquals("当前源", HistoryWriter.resolveWriteKey("当前源", info))
    }

    @Test
    fun historyKey_sameForSameContent() {
        // 「一部剧一条历史」：同一部剧无论从在线入口还是缓存入口播，列表键都必须相同，
        // 否则 LazyColumn 会把它当成两条，用户又会看到两张卡片。
        val online = VodInfo(id = "42", sourceKey = "src", name = "剧")
        val offline = online.copy(offlineRecord = true)
        assertEquals(HistoryKey.of(online), HistoryKey.of(offline))
    }

    @Test
    fun entryOf_separatesOnlineAndCacheEntry() {
        // origin 已不是唯一键的一部分，只表达「最近一次从哪个入口播的」。
        assertEquals(VodRecord.ORIGIN_ONLINE, HistoryWriter.originOf(VodInfo(name = "在线入口")))
        assertEquals(
            VodRecord.ORIGIN_OFFLINE,
            HistoryWriter.originOf(VodInfo(name = "缓存入口", offlineRecord = true)),
        )
    }

    @Test
    fun resolveWriteKey_fallsBackToVodSourceWhenSessionKeyBlank() {
        val info = VodInfo(sourceKey = "剧圈99")
        assertEquals("剧圈99", HistoryWriter.resolveWriteKey("", info))
        assertEquals("剧圈99", HistoryWriter.resolveWriteKey(null, info))
        assertEquals("", HistoryWriter.resolveWriteKey(null, VodInfo()))
    }
}

/** 历史列表键的口径（与 `HistoryViewModel.key` 一致，独立一份便于单测）。 */
private object HistoryKey {
    fun of(item: VodInfo): String = item.sourceKey.orEmpty() + "|" + item.id.orEmpty()
}
