package com.zpro.avbox.sourcedata

import com.zpro.avbox.bean.AbsSortXml
import com.zpro.avbox.util.KV
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

object SourceRuntimeState {

    @JvmField
    val sortCache: MutableMap<String, AbsSortXml?> =
        object : LinkedHashMap<String, AbsSortXml?>(5, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AbsSortXml?>): Boolean {
                return size > 5
            }
        }

    @JvmField
    val extendCache: ConcurrentHashMap<String, String> = ConcurrentHashMap()

    @JvmStatic
    fun clearRuntimeCache() {
        synchronized(sortCache) {
            sortCache.clear()
        }
        extendCache.clear()
        // 换源/重载配置时详情体缓存也必须失效：键里带了源 key 不会串用，
        // 但同一源重载后（换线路、源站改版）旧 body 会挡住新数据。
        DetailResponseCache.clearMemory()
        DetailResponseCache.clearPersisted(
            listKeys = { prefix -> KV.keys(prefix) },
            delete = { key -> KV.delete(key) },
        )
    }
}
