package com.zpro.avbox.util

/**
 * 片头 / 片尾时间点的跨端共享存储。
 *
 * 在线播放把播放参数挂在在线历史行、离线缓存播放挂在离线历史行，同一部剧的两行互不可见；
 * 而片头片尾是「这部剧」的属性，与在线/本地无关。因此单独按 `sourceKey|vodId` 落到 KV：
 * 进入播放时以这里为准（后写覆盖），在线与本地播放共用同一份。
 */
object PlaybackTimeMarks {

    private const val KEY = "playback_time_marks"

    private const val LIMIT = 500

    private const val SEP = '|'

    data class Marks(val startSec: Int, val endSec: Int)

    fun key(sourceKey: String?, vodId: String?): String =
        sourceKey.orEmpty() + "|" + vodId.orEmpty()

    fun read(sourceKey: String?, vodId: String?): Marks? {
        val id = validKey(sourceKey, vodId) ?: return null
        return decode(readAll()[id])
    }

    /** 值没变就不落库，避免每次改倍速/解码都重写一遍 KV。 */
    fun writeIfChanged(sourceKey: String?, vodId: String?, startSec: Int, endSec: Int): Boolean {
        val id = validKey(sourceKey, vodId) ?: return false
        val all = readAll()
        val current = decode(all[id])
        if (current != null && current.startSec == startSec && current.endSec == endSec) return false
        val next = LinkedHashMap(all)
        next[id] = System.currentTimeMillis().toString() + SEP + startSec + SEP + endSec
        pickEvictions(next).forEach { next.remove(it) }
        return KV.put(KEY, next)
    }

    private fun validKey(sourceKey: String?, vodId: String?): String? {
        if (sourceKey.isNullOrEmpty() || vodId.isNullOrEmpty()) return null
        return key(sourceKey, vodId)
    }

    private fun readAll(): Map<String, String> = KV.get(KEY, HashMap<String, String>())

    private fun decode(raw: String?): Marks? {
        if (raw.isNullOrEmpty()) return null
        val parts = raw.split(SEP)
        if (parts.size != 3) return null
        val start = parts[1].toIntOrNull() ?: return null
        val end = parts[2].toIntOrNull() ?: return null
        return Marks(start, end)
    }

    private fun pickEvictions(entries: Map<String, String>): List<String> {
        if (entries.size <= LIMIT) return emptyList()
        return entries.entries
            .sortedBy { (it.value.substringBefore(SEP)).toLongOrNull() ?: 0L }
            .take(entries.size - LIMIT)
            .map { it.key }
    }
}
