package com.zpro.avbox.sourcedata

/**
 * 详情接口返回体的短期缓存。
 *
 * ## 为什么需要
 *
 * 详情页的等待几乎全花在站点接口上：真机日志 202 次打开的中位数是 1.93s、最慢 11.03s，
 * 而「拿到 body → 渲染完成」只要 0.2s 左右。同一部片被反复打开（日志里同 id 短时间内
 * 出现多次）时每次都重新请求，纯浪费。
 *
 * ## 缓存什么
 *
 * 缓存**原始响应体**（XML/JSON 字符串）而不是解析后的对象：
 * - 解析逻辑（`SourceResultParser`）会随版本变化，缓存对象会带着旧结构；
 * - 原始字符串可以原样走既有解析链路，命中与未命中的后续路径完全一致。
 *
 * ## 只缓存「看起来正常」的响应
 *
 * 空响应/极短响应不缓存：那是站点故障或下架，缓存下来会让用户在一段时间内
 * 一直看到失败态，重试也没用（`detailFromSpider` 的 `emptyStreak` 自愈逻辑也会被打乱）。
 *
 * ## ⚠️ 持久层只用「两个基本类型」表达，不要存自定义类
 *
 * 曾直接 `KV.get<Entry>(key)` 取回缓存对象，结果 `KVCodec` 在没有类型提示时把值
 * 反序列化成 `JsonObject`，强转 `Entry` 当场 `ClassCastException` 崩在详情页入口。
 * 现在拆成 `body` 字符串 + `at` 长整型两条键，全程不做自定义类型反序列化。
 */
internal object DetailResponseCache {

    /** 缓存有效期：详情会随站点更新（新集上线），太久会看到过期剧集列表。 */
    const val TTL_MS = 10 * 60 * 1000L
    const val MAX_STALE_MS = 24 * 60 * 60 * 1000L

    /** 低于这个长度的响应体不缓存（空响应 / 错误页）。 */
    const val MIN_CACHEABLE_LENGTH = 64

    private const val KEY_PREFIX = "detail_body_cache_"
    private const val AT_SUFFIX = "_at"

    /** 内存层：同一进程内反复打开时不必读 KV。 */
    private val memory = java.util.concurrent.ConcurrentHashMap<String, Entry>()

    internal class Entry(val body: String, val at: Long)

    /** 缓存键 = 源 key + 站点片 id。不同源的同一个 id 是不同内容，必须分开。 */
    fun key(sourceKey: String?, id: String): String =
        KEY_PREFIX + (sourceKey.orEmpty()) + "|" + id

    /** 这条响应是否值得缓存。 */
    fun isCacheable(body: String?): Boolean {
        val text = body.orEmpty()
        return text.length >= MIN_CACHEABLE_LENGTH
    }

    /**
     * 取缓存。过期或不存在都返回 null；命中时刷新内存层。
     *
     * [now] 与 [store] 可注入，便于单测不依赖真实时间与 KV。
     */
    fun read(
        cacheKey: String,
        now: Long,
        store: (String) -> Entry?,
    ): String? {
        val entry = memory[cacheKey] ?: store(cacheKey)?.also { memory[cacheKey] = it }
            ?: return null
        if (now - entry.at > TTL_MS || now < entry.at) {
            // 过期（或时间被往回拨）⇒ 丢弃，避免拿到过期剧集或永久命中
            memory.remove(cacheKey)
            return null
        }
        return entry.body
    }

    /**
     * 过期但仍在最大陈旧窗口内的缓存（stale-while-revalidate 用）。
     */
    fun readStale(
        cacheKey: String,
        now: Long,
        store: (String) -> Entry?,
    ): String? {
        val entry = memory[cacheKey] ?: store(cacheKey)?.also { memory[cacheKey] = it } ?: return null
        if (now < entry.at || now - entry.at > MAX_STALE_MS) {
            memory.remove(cacheKey)
            return null
        }
        return entry.body
    }

    /**
     * 只读内存热层：有没有、且没过期。
     *
     * 刻意不读持久层——这个函数会在主线程被调用（详情页决定要不要先显示 Loading），
     * KV 读取即便很快也不该占主线程。持久层命中只是「少一次网络」，照样可以走 Loading。
     */
    fun peekMemory(cacheKey: String, now: Long): Boolean {
        val entry = memory[cacheKey] ?: return false
        if (now - entry.at > TTL_MS || now < entry.at) {
            memory.remove(cacheKey)
            return false
        }
        return true
    }

    /** 写入缓存；[isCacheable] 为 false 时直接忽略。 */
    fun write(cacheKey: String, body: String?, now: Long, store: (String, Entry) -> Unit) {
        if (!isCacheable(body)) return
        val entry = Entry(body.orEmpty(), now)
        memory[cacheKey] = entry
        store(cacheKey, entry)
    }

    /** 清空内存层（配置切换 / 换源时调用）。 */
    fun clearMemory() {
        memory.clear()
    }

    /**
     * 清空持久层。
     *
     * [listKeys] 注入 KV 的按前缀列举能力，避免本对象直接依赖 `KV`（便于单测）。
     * 顺带清内存层——两者必须一起清，否则内存层还能命中已删除的条目。
     */
    fun clearPersisted(
        listKeys: (String) -> List<String>,
        delete: (String) -> Unit = {},
    ) {
        memory.clear()
        try {
            for (key in listKeys(KEY_PREFIX)) delete(key)
        } catch (ignored: Throwable) {
        }
    }

    /** 持久层的 `at` 时间戳键（与 body 键成对写入 / 删除）。 */
    fun atKey(cacheKey: String): String = cacheKey + AT_SUFFIX
}
