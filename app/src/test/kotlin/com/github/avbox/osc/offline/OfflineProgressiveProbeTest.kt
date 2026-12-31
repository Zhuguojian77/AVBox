package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.PushbackInputStream

/**
 * 播放列表探测必须**不丢字节**。
 *
 * 真机缺陷(两次):产物每轮稳定少几个字节,MP4 丢掉开头 `ftyp` box,只剩 `isom` 起始,
 * 播放器把全部解封装器试一遍都读不了。
 * - 第一次:用 `mark/read/reset`,而 `ResponseBody.byteStream()` 不支持 mark/reset;
 * - 第二次:探测内部临时包了 `PushbackInputStream`,但 `write` 仍读原始流 ⇒ unread 白做。
 *
 * 所以这里锁两件事:①探测后剩余字节必须完整;②探测与写入必须共用同一个流。
 */
class OfflineProgressiveProbeTest {

    /** 模拟 `ResponseBody.byteStream()`:支持读、不支持 mark/reset、且 `read(b,off,len)` 偶发少读。 */
    private class ChoppyStream(private val data: ByteArray, private val chunk: Int = 8) : InputStream() {
        private var pos = 0

        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val count = minOf(len, chunk, data.size - pos)
            System.arraycopy(data, pos, b, off, count)
            pos += count
            return count
        }

        override fun markSupported(): Boolean = false
    }

    private fun payload(size: Int): ByteArray = ByteArray(size) { (it % 251).toByte() }

    @Test
    fun probeOnSameStream_keepsAllBytesForWrite() {
        val data = payload(4096)
        val stream = PushbackInputStream(ChoppyStream(data), 16)

        // 探测(非播放列表),读走几个字节后必须 unread 回来
        assertFalse(OfflineProgressiveDownloader.isPlaylistResponse(stream, 4096))

        // 之后从同一个流读,必须拿到完整原始内容
        val out = java.io.ByteArrayOutputStream()
        stream.copyTo(out)
        assertEquals(data.size, out.size())
        assertEquals(data.toList(), out.toByteArray().toList())
    }

    @Test
    fun probeDetectsPlaylistAndStillKeepsBytes() {
        val data = "#EXTM3U\n#EXT-X-ENDLIST\n".toByteArray() + ByteArray(64)
        val stream = PushbackInputStream(ChoppyStream(data), 16)
        assertTrue(OfflineProgressiveDownloader.isPlaylistResponse(stream, 16))
        val out = java.io.ByteArrayOutputStream()
        stream.copyTo(out)
        assertEquals(data.toList(), out.toByteArray().toList())
    }

    @Test
    fun probeOnSeparateWrapper_losesBytes() {
        // 反证:探测用临时包装流、写入读原始流 —— 这正是上一版真实 bug
        val data = payload(4096)
        val raw = ChoppyStream(data)
        val temp = PushbackInputStream(raw, 16)
        val probe = ByteArray(16)
        val read = temp.read(probe)
        temp.unread(probe, 0, read) // 还给了 temp,但 temp 之后被丢弃

        val out = java.io.ByteArrayOutputStream()
        raw.copyTo(out)
        // 原始流已少掉开头,产物缺头
        assertTrue(out.size() < data.size)
    }
}
