package com.github.avbox.osc.data

import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.data.settings.UiSettingsStore
import com.github.avbox.osc.util.EpisodeMatcher
import com.github.avbox.osc.util.KV
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 「每一集」的观看百分比（缓存二级页逐集显示「已观看 10%」）。
 *
 * 与 [PlaybackProgress] 的区别：后者按**一部剧**只留最近一集的百分比（历史/追更卡片用），
 * 这里按**一集**分别记账。两者共用同一份写入时机（见 [PlaybackProgress.onProgress]），
 * 但存储分开，互不覆盖。
 *
 * 身份口径 = `源|片id` + 集标识。集标识**优先用集号**，拿不到集号才退回集名：
 * 缓存条目的 `episodeName` 是下载当时的快照（可能已被净化成 `S04E02`），与源站原始集名
 * 不逐字相同，只有集号在「在线选集」与「缓存列表」两侧都稳定。
 */
object EpisodeProgress {

    private const val KEY = "episode_progress"

    /** 防御性总量上限：正常情况下远到不了，超了按最旧写入淘汰。 */
    private const val LIMIT = 3000

    /** 扁平原子的分隔符（集名里不可能出现控制字符）。 */
    private const val SEP = '\u0001'

    /** 值内「百分比 | 写入时间」的分隔符。 */
    private const val VALUE_SEP = '|'

    private val writer: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "episode-progress-writer") }
    }

    /** 最近落库的百分比：采样每 5 秒一次，百分比没变就不再写 KV。 */
    private val lastWritten = ConcurrentHashMap<String, Int>()

    private val percentsFlow: MutableStateFlow<Map<String, Int>> by lazy {
        MutableStateFlow(snapshot())
    }

    /** `owner\u0001集标识` → 百分比。页面收集它来刷新，不必自己读库。 */
    val percents: StateFlow<Map<String, Int>> get() = percentsFlow

    fun owner(sourceKey: String?, vodId: String?): String =
        sourceKey.orEmpty() + "|" + vodId.orEmpty()

    /** 集标识：`#12` 表示第 12 集，`n:xxx` 表示没有集号时按集名对齐，空串表示无法识别。 */
    fun token(episodeName: String?): String {
        val number = EpisodeMatcher.extractEpisodeNumber(episodeName)
        if (number > 0) return "#" + number
        val name = episodeName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (name.isEmpty()) "" else "n:" + name
    }

    fun key(owner: String, token: String): String = owner + SEP + token

    /** 快照：`owner\u0001集标识` → 百分比（只含 > 0 的条目）。 */
    fun snapshot(): Map<String, Int> = parse(read())

    /**
     * 记录当前播放集的百分比。
     *
     * @param vod 播放中的内容（取 `源`/`片id`/线路/当前集名）
     */
    fun save(vod: VodInfo?, percent: Int) {
        val id = idOf(vod) ?: return
        if (percent <= 0) return
        if (UiSettingsStore.current.incognito) return
        val clamped = percent.coerceIn(0, 100)
        // 先比内存里的上次值：百分比没变时连 KV 都不读
        if (lastWritten.put(id, clamped) == clamped) return
        writer.execute {
            try {
                writeNow(id, clamped)
            } catch (th: Throwable) {
                AppLog.e("EpisodeProgress", "write failed: " + th, th)
            }
        }
    }

    /** 某部剧的进度全部作废（删历史 / 清空历史 / 容量淘汰时级联）。 */
    fun remove(owner: String) {
        if (owner.isEmpty()) return
        writer.execute {
            try {
                val prefix = owner + SEP
                lastWritten.keys.filter { it.startsWith(prefix) }.forEach { lastWritten.remove(it) }
                val map = read()
                val keys = map.keys.filter { it.startsWith(prefix) }
                if (keys.isEmpty()) return@execute
                keys.forEach { map.remove(it) }
                KV.put(KEY, map)
                percentsFlow.value = parse(map)
            } catch (th: Throwable) {
                AppLog.e("EpisodeProgress", "remove failed: " + th, th)
            }
        }
    }

    /** 只保留这些 owner 的条目（与 [PlaybackProgress.retain] 同一时机、同一 owner 口径）。 */
    fun retain(owners: Set<String>) {
        writer.execute {
            try {
                val map = read()
                if (map.isEmpty()) return@execute
                val kept = HashMap<String, String>(map.size)
                for ((key, value) in map) {
                    if (owners.contains(key.substringBefore(SEP))) kept[key] = value
                }
                if (kept.size == map.size) return@execute
                val dropped = map.keys.filter { !kept.containsKey(it) }
                dropped.forEach { lastWritten.remove(it) }
                KV.put(KEY, kept)
                percentsFlow.value = parse(kept)
            } catch (th: Throwable) {
                AppLog.e("EpisodeProgress", "retain failed: " + th, th)
            }
        }
    }

    fun clearAll() {
        writer.execute {
            try {
                lastWritten.clear()
                KV.delete(KEY)
                percentsFlow.value = emptyMap()
            } catch (th: Throwable) {
                AppLog.e("EpisodeProgress", "clear failed: " + th, th)
            }
        }
    }

    private fun idOf(vod: VodInfo?): String? {
        if (vod == null) return null
        if (vod.sourceKey.isNullOrEmpty() || vod.id.isNullOrEmpty()) return null
        val series = vod.seriesMap?.get(vod.playFlag)?.getOrNull(vod.playIndex)
        val episode = token(series?.name ?: vod.playNote)
        if (episode.isEmpty()) return null
        return key(owner(vod.sourceKey, vod.id), episode)
    }

    @Synchronized
    private fun writeNow(id: String, percent: Int) {
        if (UiSettingsStore.current.incognito) return
        val map = read()
        map[id] = percent.toString() + VALUE_SEP + System.currentTimeMillis()
        if (map.size > LIMIT) {
            map.entries
                .sortedBy { decodeAt(it.value) }
                .take(map.size - LIMIT)
                .forEach { map.remove(it.key) }
        }
        KV.put(KEY, map)
        percentsFlow.value = parse(map)
    }

    private fun parse(raw: Map<String, String>): Map<String, Int> {
        if (raw.isEmpty()) return emptyMap()
        val out = HashMap<String, Int>(raw.size)
        for ((key, value) in raw) {
            val percent = decodePercent(value) ?: continue
            if (percent > 0) out[key] = percent
        }
        return out
    }

    private fun decodePercent(raw: String?): Int? =
        raw?.substringBefore(VALUE_SEP)?.toIntOrNull()?.coerceIn(0, 100)

    private fun decodeAt(raw: String?): Long =
        raw?.substringAfter(VALUE_SEP, "")?.toLongOrNull() ?: 0L

    @Synchronized
    private fun read(): HashMap<String, String> = KV.get(KEY, HashMap<String, String>())
}
