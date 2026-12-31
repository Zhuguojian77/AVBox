package com.github.avbox.osc.sourcedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DetailResponseCacheTest {

    private val stored = HashMap<String, DetailResponseCache.Entry>()

    @Before
    fun setUp() {
        DetailResponseCache.clearMemory()
        stored.clear()
    }

    private fun store(key: String): DetailResponseCache.Entry? = stored[key]

    private val save: (String, DetailResponseCache.Entry) -> Unit = { k, e -> stored[k] = e }

    private val longBody = """{"list":[{"vod_name":"斗破苍穹年番","vod_play_url":"第1集#url1#第2集#url2#第3集#url3"}]}"""

    @Test
    fun writeThenReadReturnsBody() {
        val key = DetailResponseCache.key("玩偶", "76617")
        DetailResponseCache.write(key, longBody, now = 1_000L, store = save)
        assertEquals(longBody, DetailResponseCache.read(key, now = 2_000L, store = ::store))
    }

    @Test
    fun expiredEntryIsMiss() {
        val key = DetailResponseCache.key("玩偶", "1")
        DetailResponseCache.write(key, longBody, now = 0L, store = save)
        // 刚好过期边界之外
        assertNull(
            DetailResponseCache.read(key, now = DetailResponseCache.TTL_MS + 1, store = ::store),
        )
        // 边界之内仍然命中
        assertEquals(
            longBody,
            DetailResponseCache.read(key, now = DetailResponseCache.TTL_MS, store = ::store),
        )
    }

    @Test
    fun clockGoingBackwardsIsMiss() {
        // 系统时间被往回拨时不能让缓存永久命中
        val key = DetailResponseCache.key("玩偶", "2")
        DetailResponseCache.write(key, longBody, now = 10_000L, store = save)
        assertNull(DetailResponseCache.read(key, now = 5_000L, store = ::store))
    }

    @Test
    fun shortBodyIsNotCached() {
        // 空响应 / 下架 / 错误页不能缓存，否则失败态会持续整个 TTL
        assertFalse(DetailResponseCache.isCacheable(""))
        assertFalse(DetailResponseCache.isCacheable(null))
        assertFalse(DetailResponseCache.isCacheable("{}"))
        assertTrue(DetailResponseCache.isCacheable(longBody))
    }

    @Test
    fun shortBodyWriteIsIgnored() {
        val key = DetailResponseCache.key("玩偶", "3")
        DetailResponseCache.write(key, "", now = 1_000L, store = save)
        assertNull(DetailResponseCache.read(key, now = 1_100L, store = ::store))
        assertTrue(stored.isEmpty())
    }

    @Test
    fun differentSourcesDoNotShareCache() {
        // 同一部片在不同源里 id 可能相同，但内容是两份，键必须分开
        assertNotEquals(
            DetailResponseCache.key("玩偶", "123"),
            DetailResponseCache.key("花卷", "123"),
        )
        val a = DetailResponseCache.key("玩偶", "123")
        val b = DetailResponseCache.key("花卷", "123")
        DetailResponseCache.write(a, longBody, now = 1_000L, store = save)
        assertNull(DetailResponseCache.read(b, now = 1_100L, store = ::store))
    }

    @Test
    fun nullSourceKeyIsStable() {
        assertEquals(DetailResponseCache.key(null, "9"), DetailResponseCache.key("", "9"))
    }

    @Test
    fun memoryLayerAvoidsStoreAfterFirstRead() {
        val key = DetailResponseCache.key("玩偶", "4")
        DetailResponseCache.write(key, longBody, now = 1_000L, store = save)
        stored.clear()
        // 内存层还在，即使持久层被清空也应命中
        assertEquals(longBody, DetailResponseCache.read(key, now = 2_000L, store = ::store))
    }

    @Test
    fun clearMemoryDropsHotLayer() {
        val key = DetailResponseCache.key("玩偶", "5")
        DetailResponseCache.write(key, longBody, now = 1_000L, store = save)
        DetailResponseCache.clearMemory()
        stored.clear()
        assertNull(DetailResponseCache.read(key, now = 2_000L, store = ::store))
    }

    @Test
    fun clearPersistedDeletesEveryKeyWithPrefix() {
        val a = DetailResponseCache.key("玩偶", "6")
        DetailResponseCache.write(a, longBody, now = 1_000L, store = save)
        val removed = ArrayList<String>()
        DetailResponseCache.clearPersisted(
            listKeys = { prefix -> stored.keys.filter { it.startsWith(prefix) } },
            delete = { key -> removed.add(key); stored.remove(key) },
        )
        assertEquals(listOf(a), removed)
        assertNull(DetailResponseCache.read(a, now = 1_100L, store = ::store))
    }

    @Test
    fun clearPersistedSurvivesStoreFailure() {
        // KV 抛异常时不能让换源流程崩掉
        DetailResponseCache.clearPersisted(
            listKeys = { throw IllegalStateException("kv broken") },
        )
        // 走到这里没抛异常即通过
        assertTrue(true)
    }

    @Test
    fun peekMemoryOnlySeesHotLayer() {
        val key = DetailResponseCache.key("玩偶", "7")
        // 未写入前不应命中
        assertFalse(DetailResponseCache.peekMemory(key, now = 1_000L))
        DetailResponseCache.write(key, longBody, now = 1_000L, store = save)
        assertTrue(DetailResponseCache.peekMemory(key, now = 1_100L))
    }

    @Test
    fun peekMemoryRespectsTtl() {
        val key = DetailResponseCache.key("玩偶", "8")
        DetailResponseCache.write(key, longBody, now = 0L, store = save)
        assertFalse(DetailResponseCache.peekMemory(key, now = DetailResponseCache.TTL_MS + 1))
    }

    @Test
    fun peekMemoryDoesNotReadPersistentLayer() {
        // 只读内存：持久层有、内存层无 ⇒ false（详情页据此决定要不要先显示 Loading）
        val key = DetailResponseCache.key("玩偶", "9")
        stored[key] = DetailResponseCache.Entry(longBody, 1_000L)
        DetailResponseCache.clearMemory()
        assertFalse(DetailResponseCache.peekMemory(key, now = 1_100L))
    }

    @Test
    fun atKeyIsDistinctAndPrefixCovered() {
        // 持久层拆成 body + at 两条键；清理按 KEY_PREFIX 前缀扫，所以 at 键必须同前缀，
        // 否则换源时会残留时间戳，让下次读到的 body 配上一个陈旧的 at。
        val key = DetailResponseCache.key("玩偶", "10")
        val atKey = DetailResponseCache.atKey(key)
        assertNotEquals(key, atKey)
        assertTrue(atKey.contains("detail_body_cache_"))
    }

    @Test
    fun persistRoundTripUsesPrimitivesOnly() {
        // 回归：之前把 Entry 对象直接塞进 KV，KVCodec 无类型提示时反序列化成 JsonObject，
        // 取回强转 Entry 就 ClassCastException（真机崩在详情页入口）。
        // 现在持久层只写 String + Long，读回来也只会是这两种类型。
        val key = DetailResponseCache.key("玩偶", "11")
        val saved = HashMap<String, Any>()
        DetailResponseCache.write(
            cacheKey = key,
            body = longBody,
            now = 5_000L,
            store = { k, entry ->
                saved[k] = entry.body
                saved[DetailResponseCache.atKey(k)] = entry.at
            },
        )
        assertEquals(longBody, saved[key])
        assertEquals(5_000L, saved[DetailResponseCache.atKey(key)])
        assertTrue(saved.values.all { it is String || it is Long })

        DetailResponseCache.clearMemory()
        val restored = DetailResponseCache.read(
            cacheKey = key,
            now = 6_000L,
            store = { k ->
                val body = saved[k] as? String ?: return@read null
                val at = saved[DetailResponseCache.atKey(k)] as? Long ?: 0L
                DetailResponseCache.Entry(body, at)
            },
        )
        assertEquals(longBody, restored)
    }

    @Test
    fun readStale_returnsExpiredBodyWithinMaxWindow() {
        val key = DetailResponseCache.key("玩偶", "stale1")
        DetailResponseCache.write(key, longBody, now = 1_000L, store = save)
        assertEquals(longBody, DetailResponseCache.readStale(key, now = 2_000L, store = ::store))
        val justExpired = DetailResponseCache.TTL_MS + 5_000L
        assertNull(DetailResponseCache.read(key, now = justExpired, store = ::store))
        assertEquals(longBody, DetailResponseCache.readStale(key, now = justExpired, store = ::store))
        assertNull(
            DetailResponseCache.readStale(
                key,
                now = 1_000L + DetailResponseCache.MAX_STALE_MS + 1,
                store = ::store,
            ),
        )
    }

    @Test
    fun readStale_rejectsFutureTimestamp() {
        val key = DetailResponseCache.key("玩偶", "stale2")
        DetailResponseCache.write(key, longBody, now = 10_000L, store = save)
        assertNull(DetailResponseCache.readStale(key, now = 5_000L, store = ::store))
    }
}
