package com.zpro.avbox.data

import com.zpro.avbox.bean.VodInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class HistoryWriterTest {

    @Test
    fun resolveWriteKey_prefersSessionKeyOverVodSource() {
        val info = VodInfo(sourceKey = "剧圈99")
        assertEquals("当前源", HistoryWriter.resolveWriteKey("当前源", info))
    }

    @Test
    fun historyKey_differsByOrigin() {
        // 同一部剧的在线 / 离线记录必须得到不同的列表键，否则 LazyColumn 复用同一槽位，
        // 点击会串到另一条（症状：点离线记录却进了在线详情页）。
        val online = VodInfo(id = "42", sourceKey = "src", name = "剧")
        val offline = online.copy(offlineRecord = true)
        assertNotEquals(HistoryKey.of(online), HistoryKey.of(offline))
    }

    @Test
    fun originOf_separatesOnlineAndOffline() {
        assertEquals(VodRecord.ORIGIN_ONLINE, HistoryWriter.originOf(VodInfo(name = "在线")))
        assertEquals(
            VodRecord.ORIGIN_OFFLINE,
            HistoryWriter.originOf(VodInfo(name = "离线", offlineRecord = true)),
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
    fun of(item: VodInfo): String =
        item.sourceKey + "|" + item.id + "|" + if (item.offlineRecord) "offline" else "online"
}
