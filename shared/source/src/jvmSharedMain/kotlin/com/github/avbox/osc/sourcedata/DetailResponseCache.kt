package com.github.avbox.osc.sourcedata

import java.util.concurrent.ConcurrentHashMap

internal object DetailResponseCache {

    const val TTL_MS = 10 * 60 * 1000L
    const val MAX_STALE_MS = 24 * 60 * 60 * 1000L
    const val MIN_CACHEABLE_LENGTH = 64

    private const val KEY_PREFIX = "detail_body_cache_"
    private const val AT_SUFFIX = "_at"

    private val memory = ConcurrentHashMap<String, Entry>()

    internal class Entry(val body: String, val at: Long)

    fun key(sourceKey: String?, id: String): String =
        KEY_PREFIX + (sourceKey.orEmpty()) + "|" + id

    fun isCacheable(body: String?): Boolean {
        val text = body.orEmpty()
        return text.length >= MIN_CACHEABLE_LENGTH
    }

    fun read(cacheKey: String, now: Long, store: (String) -> Entry?): String? {
        val entry = memory[cacheKey] ?: store(cacheKey)?.also { memory[cacheKey] = it } ?: return null
        if (now - entry.at > TTL_MS || now < entry.at) {
            memory.remove(cacheKey)
            return null
        }
        return entry.body
    }

    fun readStale(cacheKey: String, now: Long, store: (String) -> Entry?): String? {
        val entry = memory[cacheKey] ?: store(cacheKey)?.also { memory[cacheKey] = it } ?: return null
        if (now < entry.at || now - entry.at > MAX_STALE_MS) {
            memory.remove(cacheKey)
            return null
        }
        return entry.body
    }

    fun peekMemory(cacheKey: String, now: Long): Boolean {
        val entry = memory[cacheKey] ?: return false
        if (now - entry.at > TTL_MS || now < entry.at) {
            memory.remove(cacheKey)
            return false
        }
        return true
    }

    fun write(cacheKey: String, body: String?, now: Long, store: (String, Entry) -> Unit) {
        if (!isCacheable(body)) return
        val entry = Entry(body.orEmpty(), now)
        memory[cacheKey] = entry
        store(cacheKey, entry)
    }

    fun clearMemory() {
        memory.clear()
    }

    fun remove(cacheKey: String, delete: (String) -> Unit = {}) {
        memory.remove(cacheKey)
        try {
            delete(cacheKey)
            delete(atKey(cacheKey))
        } catch (ignored: Throwable) {
        }
    }

    fun clearPersisted(listKeys: (String) -> List<String>, delete: (String) -> Unit = {}) {
        memory.clear()
        try {
            for (key in listKeys(KEY_PREFIX)) delete(key)
        } catch (ignored: Throwable) {
        }
    }

    fun atKey(cacheKey: String): String = cacheKey + AT_SUFFIX
}
