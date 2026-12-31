package com.github.avbox.osc.ui

import com.github.avbox.osc.bean.VodInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class DetailSnapshotCacheTest {

    @Before
    fun setUp() {
        DetailSnapshotCache.clear()
    }

    private fun info(
        name: String = "斗破苍穹年番",
        flag: String? = "线路1",
        episodes: List<String> = listOf("第1集", "第2集"),
    ): VodInfo {
        val map = LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>()
        if (flag != null) {
            map[flag] = episodes.map { VodInfo.VodSeries(it, "url_$it") }.toMutableList()
        }
        val flags = if (flag != null) {
            arrayListOf(VodInfo.VodSeriesFlag(flag))
        } else {
            null
        }
        return VodInfo(
            id = "76617",
            name = name,
            seriesFlags = flags,
            seriesMap = map,
            playFlag = flag,
            sourceKey = "玩偶",
        )
    }

    @Test
    fun putThenGetReturnsSameInfo() {
        val data = info()
        DetailSnapshotCache.put("玩偶", "76617", data, now = 1_000L)
        val got = DetailSnapshotCache.get("玩偶", "76617", now = 2_000L)
        assertNotNull(got)
        assertEquals("斗破苍穹年番", got?.name)
        assertEquals("线路1", got?.playFlag)
    }

    @Test
    fun expiredSnapshotIsMiss() {
        DetailSnapshotCache.put("玩偶", "1", info(), now = 0L)
        // 30 分钟内有效
        assertNotNull(DetailSnapshotCache.get("玩偶", "1", now = 29 * 60 * 1000L))
        // 超过 TTL 就必须失效
        assertNull(DetailSnapshotCache.get("玩偶", "1", now = 31 * 60 * 1000L))
    }

    @Test
    fun clockGoingBackwardsIsMiss() {
        DetailSnapshotCache.put("玩偶", "2", info(), now = 10_000L)
        assertNull(DetailSnapshotCache.get("玩偶", "2", now = 5_000L))
    }

    @Test
    fun emptySeriesMapIsNotStored() {
        // 没有可播线路的空壳存进去只会让下次进来先闪一个空态
        DetailSnapshotCache.put("玩偶", "3", info(flag = null), now = 1_000L)
        assertNull(DetailSnapshotCache.get("玩偶", "3", now = 2_000L))
    }

    @Test
    fun nullInfoIsIgnored() {
        DetailSnapshotCache.put("玩偶", "4", null, now = 1_000L)
        assertNull(DetailSnapshotCache.get("玩偶", "4", now = 2_000L))
    }

    @Test
    fun differentSourcesDoNotShareSnapshot() {
        DetailSnapshotCache.put("玩偶", "123", info(name = "A"), now = 1_000L)
        assertNull(DetailSnapshotCache.get("花卷", "123", now = 1_100L))
        assertEquals("A", DetailSnapshotCache.get("玩偶", "123", now = 1_100L)?.name)
    }

    @Test
    fun clearDropsEverything() {
        DetailSnapshotCache.put("玩偶", "5", info(), now = 1_000L)
        DetailSnapshotCache.clear()
        assertNull(DetailSnapshotCache.get("玩偶", "5", now = 1_100L))
    }

    @Test
    fun seedSurvivesLaterWritesWithoutSeed() {
        // 取色是在内容之后才补进来的；后面若再写一次「只更新内容」的快照，
        // 不能把已经存下的 seed 抹掉，否则下次进来背景又会闪白。
        DetailSnapshotCache.put("玩偶", "6", info(), seedArgb = 0xFF336699.toInt(), now = 1_000L)
        DetailSnapshotCache.put("玩偶", "6", info(name = "改名"), now = 2_000L)
        assertEquals(0xFF336699.toInt(), DetailSnapshotCache.getEntry("玩偶", "6", now = 3_000L)?.seedArgb)
    }

    @Test
    fun seedIsReadableFromEntry() {
        DetailSnapshotCache.put("玩偶", "7", info(), seedArgb = 0xFF112233.toInt(), now = 1_000L)
        val entry = DetailSnapshotCache.getEntry("玩偶", "7", now = 1_100L)
        assertNotNull(entry)
        assertEquals(0xFF112233.toInt(), entry?.seedArgb)
        assertEquals("斗破苍穹年番", entry?.info?.name)
    }
}
