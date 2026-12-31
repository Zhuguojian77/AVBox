package com.github.avbox.osc.ui

import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.MD5
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

internal object DetailSnapshotCache {

    private const val TTL_MS = 30 * 60 * 1000L
    private const val DIR_NAME = "detail_snapshot"
    private const val MAX_FILES = 16
    private const val FILE_PREFIX = "snap-"
    private const val FILE_SUFFIX = ".bin"

    internal class Entry(val info: VodInfo, val at: Long, val seedArgb: Int? = null) : Serializable

    private val memory = ConcurrentHashMap<String, Entry>()

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "detail-snapshot").apply { isDaemon = true }
    }

    fun key(sourceKey: String?, vodId: String?): String =
        (sourceKey.orEmpty()) + "|" + (vodId.orEmpty())

    fun get(sourceKey: String?, vodId: String?, now: Long = System.currentTimeMillis()): VodInfo? =
        getEntry(sourceKey, vodId, now)?.info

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

    fun getEntryFromDisk(
        sourceKey: String?,
        vodId: String?,
        now: Long = System.currentTimeMillis(),
    ): Entry? {
        val k = key(sourceKey, vodId)
        memory[k]?.let { entry ->
            if (now - entry.at <= TTL_MS && now >= entry.at) return entry
            memory.remove(k)
        }
        val dir = directory() ?: return null
        val file = fileFor(dir, k) ?: return null
        if (!file.exists()) return null
        val entry = try {
            ObjectInputStream(FileInputStream(file).buffered()).use { input ->
                input.readObject() as? Entry
            }
        } catch (th: Throwable) {
            AppLog.e("DetailSnapshotCache", th)
            file.delete()
            return null
        }
        if (entry == null || now - entry.at > TTL_MS || now < entry.at) {
            file.delete()
            return null
        }
        memory[k] = entry
        return entry
    }

    fun put(
        sourceKey: String?,
        vodId: String?,
        info: VodInfo?,
        seedArgb: Int? = null,
        now: Long = System.currentTimeMillis(),
    ) {
        if (info == null) return
        if (info.seriesMap.isNullOrEmpty()) return
        val k = key(sourceKey, vodId)
        val seed = seedArgb ?: memory[k]?.seedArgb
        val entry = Entry(info, now, seed)
        memory[k] = entry
        persist(k, entry)
    }

    internal fun clearMemoryOnlyForTest() {
        memory.clear()
    }

    fun clear() {
        memory.clear()
        writer.execute {
            try {
                val dir = directory() ?: return@execute
                dir.listFiles { file ->
                    file.isFile && file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX)
                }?.forEach { it.delete() }
            } catch (th: Throwable) {
                AppLog.e("DetailSnapshotCache", th)
            }
        }
    }

    private fun persist(key: String, entry: Entry) {
        writer.execute {
            try {
                persistNow(key, entry)
            } catch (th: Throwable) {
                AppLog.e("DetailSnapshotCache", th)
            }
        }
    }

    internal fun persistNow(key: String, entry: Entry) {
        val dir = directory() ?: return
        val name = fileName(key) ?: return
        val temp = File(dir, name + ".tmp")
        ObjectOutputStream(FileOutputStream(temp).buffered()).use { output ->
            output.writeObject(entry)
        }
        val target = File(dir, name)
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) throw IllegalStateException("detail snapshot rename failed")
        }
        prune(dir)
    }

    private fun directory(): File? {
        val filesDir = AppContextHolder.context()?.filesDir ?: return null
        val dir = File(filesDir, DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) return null
        return dir
    }

    private fun fileFor(dir: File, key: String): File? {
        val name = fileName(key) ?: return null
        return File(dir, name)
    }

    private fun fileName(key: String): String? {
        val hash = MD5.encode(key) ?: return null
        return FILE_PREFIX + hash + FILE_SUFFIX
    }

    private fun prune(dir: File) {
        val files = dir.listFiles { file ->
            file.isFile && file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX)
        } ?: return
        if (files.size <= MAX_FILES) return
        files.sortBy { it.lastModified() }
        for (i in 0 until files.size - MAX_FILES) files[i].delete()
    }
}
