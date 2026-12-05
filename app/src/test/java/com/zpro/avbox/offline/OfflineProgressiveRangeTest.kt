package com.zpro.avbox.offline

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
}
