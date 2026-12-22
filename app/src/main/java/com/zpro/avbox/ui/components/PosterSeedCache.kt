package com.zpro.avbox.ui.components

import com.zpro.avbox.util.KV

/**
 * 海报取色缓存：内存 LRU + KV 持久化。
 *
 * ## 为什么要持久化
 *
 * 取色要从海报位图里采样，必须等图片解码完成，天然滞后于首帧。之前只有内存缓存
 * （重启就空、容量 32），冷启动后第一次进详情页必然「先白一帧、再变色」——
 * 真机日志表现为 `scheme=null ... page=Ready`。
 *
 * 颜色只取决于海报 URL，是**完全稳定**的派生值，没有理由每次冷启动都重算。
 * 写进 KV 后，只要是看过的片，第二次起首帧就能算对背景色。
 *
 * ## 存储形态
 *
 * KV 的编解码对自定义类型有坑（无类型提示时反序列化成 JsonObject），
 * 所以这里只存 `Int`，键带前缀、值为 ARGB，`0` 表示「这张图取不出色」。
 */
internal class PosterSeedCache(private val capacity: Int = 32) {

    private val seeds = object : LinkedHashMap<String, Int?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int?>?): Boolean = size > capacity
    }

    fun put(key: String, seed: Int?) {
        seeds[key] = seed
        if (seed != null) {
            try {
                KV.put(persistKey(key), seed)
            } catch (ignored: Throwable) {
            }
        }
    }

    fun get(key: String): Int? {
        if (seeds.containsKey(key)) return seeds[key]
        // 内存未命中再查持久层；命中后回填内存，后续读走热层
        val persisted: Int = try {
            KV.get(persistKey(key), 0)
        } catch (ignored: Throwable) {
            0
        }
        if (persisted != 0) {
            seeds[key] = persisted
            return persisted
        }
        return null
    }

    /**
     * 是否**知道**这个键的取色结果（包括「取不出色」这种已知为 null 的情况）。
     *
     * 与 [get] 的区别是有意的：`HeroSpotlight` 用它做「已经算过就跳过」的门禁，
     * 如果实现成 `get(key) != null`，那么「已知取不出色」的图会被反复重算。
     */
    fun has(key: String): Boolean {
        if (seeds.containsKey(key)) return true
        return get(key) != null
    }

    private fun persistKey(key: String): String = POSTER_SEED_KEY_PREFIX + key
}

/** 持久化键前缀。清理时按它整批扫。 */
internal const val POSTER_SEED_KEY_PREFIX = "poster_seed_"
