package com.github.avbox.osc.ui

import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.util.AppContextHolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DetailSnapshotDiskTest {

    @Before
    fun setUp() {
        AppContextHolder.install(RuntimeEnvironment.getApplication())
        DetailSnapshotCache.clearMemoryOnlyForTest()
    }

    private fun sample(): VodInfo {
        val flags = ArrayList<VodInfo.VodSeriesFlag>()
        flags.add(VodInfo.VodSeriesFlag("线路1"))
        val map = LinkedHashMap<String?, MutableList<VodInfo.VodSeries>>()
        map["线路1"] = mutableListOf(VodInfo.VodSeries("第1集", "url1"))
        return VodInfo(
            id = "disk-1",
            name = "磁盘快照",
            playFlag = "线路1",
            playIndex = 0,
            seriesFlags = flags,
            seriesMap = map,
            sourceKey = "源A",
        )
    }

    @Test
    fun persistNowThenLoadFromDiskRestoresEntry() {
        val now = 10_000L
        val key = DetailSnapshotCache.key("源A", "disk-1")
        DetailSnapshotCache.persistNow(key, DetailSnapshotCache.Entry(sample(), now, seedArgb = 1234))
        DetailSnapshotCache.clearMemoryOnlyForTest()
        val entry = DetailSnapshotCache.getEntryFromDisk("源A", "disk-1", now = now + 1000L)
        assertNotNull(entry)
        assertEquals("磁盘快照", entry?.info?.name)
        assertEquals(1234, entry?.seedArgb)
        assertEquals("线路1", entry?.info?.playFlag)
        assertEquals("url1", entry?.info?.seriesMap?.get("线路1")?.firstOrNull()?.url)
    }

    @Test
    fun expiredDiskEntryIsRejected() {
        val now = 10_000L
        val key = DetailSnapshotCache.key("源A", "disk-2")
        DetailSnapshotCache.persistNow(key, DetailSnapshotCache.Entry(sample(), now, seedArgb = null))
        DetailSnapshotCache.clearMemoryOnlyForTest()
        assertNull(DetailSnapshotCache.getEntryFromDisk("源A", "disk-2", now = now + 31 * 60 * 1000L))
    }
}
