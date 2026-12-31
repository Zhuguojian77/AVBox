package com.github.avbox.osc.sourcedata

import com.github.avbox.osc.bean.AbsSortXml
import com.github.avbox.osc.bean.AbsXml
import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.MD5
import com.google.gson.Gson
import java.io.File
import java.util.concurrent.Executors

internal class HomeSnapshot {
    var version: Int = 0
    var savedAt: Long = 0L
    var sourceKey: String? = null
    var sort: AbsSortXml? = null
    var pages: HashMap<String, AbsXml> = HashMap()
}

internal object HomeSnapshotStore {

    private const val VERSION = 1
    private const val DIR_NAME = "home_snapshot"
    private const val MAX_FILES = 8
    private const val FILE_PREFIX = "home-"

    private val gson = Gson()

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "home-snapshot").apply { isDaemon = true }
    }

    fun save(key: String, sourceKey: String?, sort: AbsSortXml, pages: Map<String, AbsXml>) {
        val name = fileName(key) ?: return
        val snapshot = HomeSnapshot().apply {
            version = VERSION
            savedAt = System.currentTimeMillis()
            this.sourceKey = sourceKey
            this.sort = sort
            this.pages = HashMap(pages)
        }
        writer.execute {
            try {
                val dir = directory() ?: return@execute
                val temp = File(dir, name + ".tmp")
                temp.writeText(encode(snapshot))
                val target = File(dir, name)
                if (!temp.renameTo(target)) {
                    target.delete()
                    if (!temp.renameTo(target)) throw IllegalStateException("home snapshot rename failed")
                }
                prune(dir)
            } catch (th: Throwable) {
                AppLog.e("HomeSnapshotStore", th)
            }
        }
    }

    fun remove(key: String) {
        val name = fileName(key) ?: return
        writer.execute {
            try {
                val dir = directory() ?: return@execute
                File(dir, name).delete()
            } catch (th: Throwable) {
                AppLog.e("HomeSnapshotStore", th)
            }
        }
    }

    fun load(key: String): HomeSnapshot? {
        val name = fileName(key) ?: return null
        val dir = directory() ?: return null
        val file = File(dir, name)
        if (!file.exists()) return null
        return try {
            val snapshot = decode(file.readText())
            if (snapshot == null || snapshot.version != VERSION || snapshot.sort == null) {
                file.delete()
                null
            } else {
                snapshot
            }
        } catch (th: Throwable) {
            AppLog.e("HomeSnapshotStore", th)
            file.delete()
            null
        }
    }

    internal fun encode(snapshot: HomeSnapshot): String = gson.toJson(snapshot)

    internal fun decode(text: String): HomeSnapshot? = gson.fromJson(text, HomeSnapshot::class.java)

    private fun directory(): File? {
        val filesDir = AppContextHolder.context()?.filesDir ?: return null
        val dir = File(filesDir, DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) return null
        return dir
    }

    private fun fileName(key: String): String? {
        val hash = MD5.encode(key) ?: return null
        return FILE_PREFIX + hash + ".json"
    }

    private fun prune(dir: File) {
        val files = dir.listFiles { file ->
            file.isFile && file.name.startsWith(FILE_PREFIX) && file.name.endsWith(".json")
        } ?: return
        if (files.size <= MAX_FILES) return
        files.sortBy { it.lastModified() }
        for (i in 0 until files.size - MAX_FILES) files[i].delete()
    }
}
