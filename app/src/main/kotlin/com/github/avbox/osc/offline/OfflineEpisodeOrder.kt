package com.github.avbox.osc.offline

import com.github.avbox.osc.data.OfflineEpisode
import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.util.AppLog
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

/**
 * 用户自定义的集顺序（拖拽排序结果）。
 *
 * 顺序只影响**展示与播放先后**，不改 `episodeIndex`：后者同时是源站集号、
 * 缓存目录名和离线播放 key 的一部分，改了会找不到已下好的文件。
 *
 * 存储用独立 JSON 文件而不是 KV：`KV` 的编解码走 `KVKeySpec` 类型白名单
 * （只认已注册的 key），动态拼出来的 key 没有类型信息，`List<Int>` 会被解成
 * `JsonArray` 后丢掉 —— 表现为「拖完退出再进就复原」。
 */
object OfflineEpisodeOrder {

    private const val FILE_NAME = "offline_episode_order.json"

    private val gson = Gson()

    private val type = object : TypeToken<Map<String, List<Int>>>() {}.type

    private val lock = Any()

    /**
     * 按自定义顺序重排；顺序里缺失的集按集号补在后面。纯函数，便于单测。
     */
    fun apply(episodes: List<OfflineEpisode>, order: List<Int>?): List<OfflineEpisode> {
        if (order.isNullOrEmpty()) return episodes.sortedBy { it.episodeIndex }
        val byIndex = episodes.associateBy { it.episodeIndex }
        val result = ArrayList<OfflineEpisode>(episodes.size)
        for (index in order) byIndex[index]?.let { result.add(it) }
        val placed = result.map { it.episodeIndex }.toSet()
        result.addAll(episodes.filter { it.episodeIndex !in placed }.sortedBy { it.episodeIndex })
        return result
    }

    fun load(groupKey: String): List<Int>? {
        if (groupKey.isEmpty()) return null
        return synchronized(lock) {
            try {
                readAll()[groupKey]?.takeIf { it.isNotEmpty() }
            } catch (th: Throwable) {
                AppLog.e("echo-offline-order", "load failed: " + th, null)
                null
            }
        }
    }

    fun save(groupKey: String, order: List<Int>) {
        if (groupKey.isEmpty()) return
        synchronized(lock) {
            try {
                val all = readAll().toMutableMap()
                all[groupKey] = order
                writeAll(all)
            } catch (th: Throwable) {
                AppLog.e("echo-offline-order", "save failed: " + th, null)
            }
        }
    }

    fun clear(groupKey: String) {
        if (groupKey.isEmpty()) return
        synchronized(lock) {
            try {
                val all = readAll().toMutableMap()
                if (all.remove(groupKey) == null) return
                writeAll(all)
            } catch (th: Throwable) {
                AppLog.e("echo-offline-order", "clear failed: " + th, null)
            }
        }
    }

    private fun file(): File? {
        val context = AppContextHolder.context() ?: return null
        return File(context.filesDir, FILE_NAME)
    }

    private fun readAll(): Map<String, List<Int>> {
        val file = file() ?: return emptyMap()
        if (!file.exists()) return emptyMap()
        val text = file.readText()
        if (text.isBlank()) return emptyMap()
        return gson.fromJson<Map<String, List<Int>>>(text, type) ?: emptyMap()
    }

    private fun writeAll(all: Map<String, List<Int>>) {
        val file = file() ?: return
        file.parentFile?.mkdirs()
        file.writeText(gson.toJson(all, type))
    }
}
