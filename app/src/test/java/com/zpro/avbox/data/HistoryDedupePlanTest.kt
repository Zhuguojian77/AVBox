package com.zpro.avbox.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「一部剧一条历史」的存量清理判据。
 *
 * 升级前同一部剧会并存两行（origin = 在线 / 离线）。合并时**必须**用自增 `id` 而不是
 * `updateTime` 判胜负：离线页是「进页即写」，紧接着采样 touch 又刷时间戳，两条记录
 * 常常落在同一毫秒，按时间戳取最大会并列 ⇒ 一行都删不掉。
 */
class HistoryDedupePlanTest {

    private fun record(
        id: Int,
        vodId: String?,
        origin: Int,
        updateTime: Long = 0L,
        sourceKey: String? = "src",
        cid: String? = "cid",
    ): VodRecord = VodRecord().apply {
        this.id = id
        this.cid = cid
        this.sourceKey = sourceKey
        this.vodId = vodId
        this.origin = origin
        this.updateTime = updateTime
    }

    @Test
    fun sameContent_keepsLargerIdEvenWhenUpdateTimeTies() {
        // 两条同剧记录时间戳完全相同（同一毫秒内写入）：仍必须只留一条，且是后写的那条。
        val rows = listOf(
            record(id = 7, vodId = "42", origin = VodRecord.ORIGIN_ONLINE, updateTime = 1_000L),
            record(id = 8, vodId = "42", origin = VodRecord.ORIGIN_OFFLINE, updateTime = 1_000L),
        )
        assertEquals(setOf(8), HistoryDedupePlan.pickSurvivorIds(rows))
        assertEquals(listOf(7), HistoryDedupePlan.pickObsolete(rows).map { it.id })
    }

    @Test
    fun differentContent_eachKeepsOne() {
        val rows = listOf(
            record(id = 1, vodId = "A", origin = VodRecord.ORIGIN_ONLINE),
            record(id = 2, vodId = "A", origin = VodRecord.ORIGIN_OFFLINE),
            record(id = 3, vodId = "B", origin = VodRecord.ORIGIN_ONLINE),
        )
        assertEquals(setOf(2, 3), HistoryDedupePlan.pickSurvivorIds(rows))
    }

    @Test
    fun differentSourceKey_isNotMerged() {
        // 跨源同名片仍是两条（与订阅隔离口径一致），不能被合并掉。
        val rows = listOf(
            record(id = 1, vodId = "42", origin = VodRecord.ORIGIN_ONLINE, sourceKey = "srcA"),
            record(id = 2, vodId = "42", origin = VodRecord.ORIGIN_ONLINE, sourceKey = "srcB"),
        )
        assertEquals(setOf(1, 2), HistoryDedupePlan.pickSurvivorIds(rows))
        assertTrue(HistoryDedupePlan.pickObsolete(rows).isEmpty())
    }

    @Test
    fun differentSubscription_isNotMerged() {
        val rows = listOf(
            record(id = 1, vodId = "42", origin = VodRecord.ORIGIN_ONLINE, cid = "cidA"),
            record(id = 2, vodId = "42", origin = VodRecord.ORIGIN_OFFLINE, cid = "cidB"),
        )
        assertEquals(setOf(1, 2), HistoryDedupePlan.pickSurvivorIds(rows))
    }

    @Test
    fun blankVodId_isNeverDeleted() {
        // 没有 vodId 的记录无法确定归属，删了只会丢数据；让它留在列表里被条数上限自然裁剪。
        val rows = listOf(
            record(id = 1, vodId = null, origin = VodRecord.ORIGIN_ONLINE),
            record(id = 2, vodId = "", origin = VodRecord.ORIGIN_ONLINE),
        )
        assertTrue(HistoryDedupePlan.pickSurvivorIds(rows).isEmpty())
        assertTrue(HistoryDedupePlan.pickObsolete(rows).isEmpty())
    }

    @Test
    fun emptyTable_producesEmptyPlan() {
        assertTrue(HistoryDedupePlan.pickSurvivorIds(emptyList()).isEmpty())
        assertTrue(HistoryDedupePlan.pickObsolete(emptyList()).isEmpty())
    }
}
