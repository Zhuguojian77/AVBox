package com.zpro.avbox.ui

import com.zpro.avbox.bean.VodInfo

/**
 * 详情页「上一次渲染完成」的快照缓存（进程级内存，不落盘）。
 *
 * ## 解决什么
 *
 * 详情页是独立 Activity + 独立 ViewModel：每次进入都是全新的 Compose 树，
 * 天然拿不到上一轮的数据。即使详情响应缓存命中（省掉了网络），首帧依然要经历
 * `Loading → 解析 → 渲染`，海报也会因为新的 AsyncImage 重新走一次加载，
 * 视觉上就是「闪一下」。
 *
 * 有了快照，重复进入时首帧就能直接 `Ready` + 发布完整 `VodInfo`，
 * 网络请求退化成后台静默刷新。这是「像静态页面一样」的关键。
 *
 * ## 边界
 *
 * - **只在进程内有效**：冷启动后必然走正常加载（此时本来也没有可复用的渲染结果）。
 * - **只存渲染成品**：`VodInfo` 已经是 UI 直接消费的形态，不需要再解析。
 * - 换源 / 配置重载时清空：源表变了，旧 `VodInfo` 里的 `sourceKey` 可能已失效。
 */
internal object DetailSnapshotCache {

    /**
     * 快照有效期。
     *
     * 比详情响应缓存长：响应缓存是为了少发请求，快照是为了首帧不闪。
     * 太短会让「隔一会儿再进」又退化成闪一下；太长则可能拿到明显过期的剧集列表，
     * 所以取 30 分钟，且只在内存里，进程一死就没了。
     */
    private const val TTL_MS = 30 * 60 * 1000L

    internal class Entry(val info: VodInfo, val at: Long, val seedArgb: Int? = null)

    private val memory = java.util.concurrent.ConcurrentHashMap<String, Entry>()

    fun key(sourceKey: String?, vodId: String?): String =
        (sourceKey.orEmpty()) + "|" + (vodId.orEmpty())

    /** 取快照；过期或没有都返回 null。 */
    fun get(sourceKey: String?, vodId: String?, now: Long = System.currentTimeMillis()): VodInfo? =
        getEntry(sourceKey, vodId, now)?.info

    /** 取整份快照（含取色），供详情页首帧同时恢复内容与背景色。 */
    fun getEntry(
        sourceKey: String?,
        vodId: String?,
        now: Long = System.currentTimeMillis(),
    ): Entry? {
        val k = key(sourceKey, vodId)
        val entry = memory[k] ?: return null
        if (now - entry.at > TTL_MS || now < entry.at) {
            memory.remove(k)
            return null
        }
        return entry
    }

    /**
     * 记一份渲染完成的快照。
     *
     * [seedArgb] 是海报取色结果，一并存下来：详情页的背景层用它着色，
     * 若首帧拿不到就会先用系统 surface 色、等取色完成再切换 —— 视觉上就是
     * 「信息背景层闪白一下」。存了它，首帧背景色直接正确。
     */
    fun put(
        sourceKey: String?,
        vodId: String?,
        info: VodInfo?,
        seedArgb: Int? = null,
        now: Long = System.currentTimeMillis(),
    ) {
        if (info == null) return
        // 没有可播线路的空壳没有复用价值，存进去反而会让下次进来先闪一个空态
        if (info.seriesMap.isNullOrEmpty()) return
        val k = key(sourceKey, vodId)
        // seed 缺省时沿用已有快照的色，避免后续「只更新内容」的调用把颜色抹掉
        val seed = seedArgb ?: memory[k]?.seedArgb
        memory[k] = Entry(info, now, seed)
    }

    /** 清空（换源 / 配置重载）。 */
    fun clear() {
        memory.clear()
    }
}
