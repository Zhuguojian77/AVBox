package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 续传的 `Content-Range` 解析。
 *
 * 为什么值得单独锁：续传时服务器返回的起点必须与请求的偏移一致，否则按偏移追加
 * 会把错位数据拼进文件 —— 产物有体积、不报错，但缺头/花屏，播放器一律「读不了」。
 */
class OfflineProgressiveRangeTest {

    @Test
    fun totalFromRangeStart_readsStartOffset() {
        assertEquals(100L, OfflineProgressiveDownloader.totalFromRangeStart("bytes 100-199/1000"))
        assertEquals(0L, OfflineProgressiveDownloader.totalFromRangeStart("bytes 0-0/346447612"))
        assertEquals(346447611L, OfflineProgressiveDownloader.totalFromRangeStart("bytes 346447611-346447611/346447612"))
        // 带多余空格的写法
        assertEquals(8L, OfflineProgressiveDownloader.totalFromRangeStart("bytes  8-99/100"))
    }

    @Test
    fun totalFromRangeStart_returnsMinusOneWhenUnparsable() {
        assertEquals(-1L, OfflineProgressiveDownloader.totalFromRangeStart(null))
        assertEquals(-1L, OfflineProgressiveDownloader.totalFromRangeStart(""))
        assertEquals(-1L, OfflineProgressiveDownloader.totalFromRangeStart("bytes */1000"))
        assertEquals(-1L, OfflineProgressiveDownloader.totalFromRangeStart("garbage"))
    }

    @Test
    fun totalFromRangeStart_handlesFullResponseHeader() {
        // 200 + Content-Range 的真实样本（网盘本地代理对 Range: bytes=0- 的响应）：
        // 总长必须取 164072515，起点 0
        val header = "bytes 0-164072514/164072515"
        assertEquals(0L, OfflineProgressiveDownloader.totalFromRangeStart(header))
    }

    @Test
    fun totalFromContentRange_readsTotalEvenWhenStatusIs200() {
        // 真机日志：`resp code=200 reqFrom=0 range=bytes 0-164072514/164072515 ... total=-1`
        // 200 也必须用 Content-Range 的总长，否则进度条全程没有百分比
        assertEquals(164072515L, OfflineProgressiveDownloader.totalFromContentRange("bytes 0-164072514/164072515"))
        assertEquals(346447612L, OfflineProgressiveDownloader.totalFromContentRange("bytes 102803456-346447611/346447612"))
    }

    @Test
    fun totalFromContentRange_returnsMinusOneWhenUnparsable() {
        assertEquals(-1L, OfflineProgressiveDownloader.totalFromContentRange(null))
        assertEquals(-1L, OfflineProgressiveDownloader.totalFromContentRange("bytes 0-100/*"))
        assertEquals(-1L, OfflineProgressiveDownloader.totalFromContentRange("bytes 0-100/"))
        assertEquals(-1L, OfflineProgressiveDownloader.totalFromContentRange("garbage"))
    }

    @Test
    fun alignedStart_toleratesSmallDriftOnResume() {
        // 真机夸父盘：请求 bytes=19361792- 回 Content-Range: bytes 19361800-…
        // 严格相等会让每次「暂停→继续」都 restart ⇒ 进度回到 0
        assertEquals(19361800L, OfflineProgressiveDownloader.alignedStart(19361792L, "bytes 19361800-700000000/736113131"))
        assertEquals(35489800L, OfflineProgressiveDownloader.alignedStart(35489792L, "bytes 35489800-700000000/736113131"))
    }

    @Test
    fun alignedStart_acceptsExactMatch() {
        assertEquals(1024L, OfflineProgressiveDownloader.alignedStart(1024L, "bytes 1024-2047/4096"))
    }

    @Test
    fun alignedStart_rejectsLargeMismatch() {
        // 目标源串流：拿到的其实是另一集的内容，偏差是 MB 级 —— 必须照旧判错位
        assertEquals(-1L, OfflineProgressiveDownloader.alignedStart(0L, "bytes 5000000-6000000/9000000"))
        assertEquals(-1L, OfflineProgressiveDownloader.alignedStart(10000000L, "bytes 20000000-30000000/40000000"))
    }

    @Test
    fun alignedStart_neverToleratesDriftOnFirstRequest() {
        // 首次请求（wanted == 0）必须严格从 0 开始：从 8 之类的位置发意味着丢了文件头
        assertEquals(-1L, OfflineProgressiveDownloader.alignedStart(0L, "bytes 8-99/100"))
        assertEquals(0L, OfflineProgressiveDownloader.alignedStart(0L, "bytes 0-99/100"))
    }

    @Test
    fun alignedStart_fallsBackToWantedWhenHeaderMissing() {
        assertEquals(4096L, OfflineProgressiveDownloader.alignedStart(4096L, null))
        assertEquals(4096L, OfflineProgressiveDownloader.alignedStart(4096L, "garbage"))
    }
}
