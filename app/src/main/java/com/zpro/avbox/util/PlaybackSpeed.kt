package com.zpro.avbox.util

/**
 * 播放倍速的跨端共享存储。
 *
 * 播放参数整体挂在历史行上（在线行 / 离线行各一条），同一部剧的两行互不可见，
 * 所以在线设成 1.5x 后进离线播放会回到 1.0x。倍速是「这部剧」的观看偏好，
 * 与在线/本地无关，因此按 `sourceKey|vodId` 单独落到 KV：进入播放时以这里为准，
 * 在线与本地播放共用同一份（与 [PlaybackTimeMarks] 同一套做法）。
 */
object PlaybackSpeed {

    private const val KEY = "playback_speed"

    private const val LIMIT = 500

    private const val SEP = '|'

    fun key(sourceKey: String?, vodId: String?): String =
        sourceKey.orEmpty() + "|" + vodId.orEmpty()

    fun read(sourceKey: String?, vodId: String?): Float? {
        val id = validKey(sourceKey, vodId) ?: return null
        return decode(readAll()[id])
    }

    /** 值没变就不落库，避免每次改其它播放参数都重写一遍 KV。 */
    fun writeIfChanged(sourceKey: String?, vodId: String?, speed: Float): Boolean {
        val id = validKey(sourceKey, vodId) ?: return false
        val all = readAll()
        val current = decode(all[id])
        if (current != null && current == speed) return false
        val next = LinkedHashMap(all)
        next[id] = System.currentTimeMillis().toString() + SEP + speed
        pickEvictions(next).forEach { next.remove(it) }
        return KV.put(KEY, next)
    }

    private fun validKey(sourceKey: String?, vodId: String?): String? {
        if (sourceKey.isNullOrEmpty() || vodId.isNullOrEmpty()) return null
        return key(sourceKey, vodId)
    }

    private fun readAll(): Map<String, String> = KV.get(KEY, HashMap<String, String>())

    private fun decode(raw: String?): Float? {
        if (raw.isNullOrEmpty()) return null
        val parts = raw.split(SEP)
        if (parts.size != 2) return null
        val speed = parts[1].toFloatOrNull() ?: return null
        // 0 或负数不是合法倍速：当作没有记录，避免播放器被置成暂停/异常速率。
        return speed.takeIf { it > 0f }
    }

    private fun pickEvictions(entries: Map<String, String>): List<String> {
        if (entries.size <= LIMIT) return emptyList()
        return entries.entries
            .sortedBy { (it.value.substringBefore(SEP)).toLongOrNull() ?: 0L }
            .take(entries.size - LIMIT)
            .map { it.key }
    }
}
